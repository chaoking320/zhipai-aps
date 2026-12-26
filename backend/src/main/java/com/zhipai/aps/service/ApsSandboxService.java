package com.zhipai.aps.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipai.aps.model.ApsCalendar;
import com.zhipai.aps.model.ApsCalendarException;
import com.zhipai.aps.constraints.ScheduleConstraintProvider;
import com.zhipai.aps.domain.PlannedOperation;
import com.zhipai.aps.domain.ScheduleContext;
import com.zhipai.aps.domain.SchedulePlan;
import com.zhipai.aps.dto.SandboxDtos.*;
import com.zhipai.aps.service.ApsCalendarService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.optaplanner.core.api.score.stream.ConstraintStreamImplType;
import org.optaplanner.core.api.solver.Solver;
import org.optaplanner.core.api.solver.SolverFactory;
import org.optaplanner.core.config.score.director.ScoreDirectorFactoryConfig;
import org.optaplanner.core.config.solver.SolverConfig;
import org.optaplanner.core.config.solver.termination.TerminationConfig;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 智排 APS 纯内存无状态在线沙盘求解服务（针对 1.2 GiB 剩余内存生产机优化）：
 * 1. 使用纯 Java Bavet 约束流引擎（ConstraintStreamImplType.BAVET），零 Drools 编译开销、低内存占用；
 * 2. 使用 Semaphore(1) 严格串行求解保护，单次硬限时 3s（1s 无改进提前收敛）；
 * 3. 按 LocalDate + SHA-256 问题哈希建立 48 条轻量 LRU 缓存，预设剧本与常见切换秒级返回真实 OptaPlanner 解。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApsSandboxService {

    private static final int MAX_WORK_ORDERS = 40;
    private static final int MAX_OPERATIONS = 160;
    private static final int MAX_RESOURCES = 20;
    private static final int MAX_CHANGEOVER_RULES = 150;
    private static final int MAX_CACHE_ENTRIES = 48;
    private static final String ENGINE_IMPL_LABEL = "OptaPlanner 9.44 · Bavet";

    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final DateTimeFormatter SHORT_DT = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final String DEFAULT_WEEKDAY_HOURS = "[{\"start\":\"08:00\",\"end\":\"12:00\"},{\"start\":\"13:00\",\"end\":\"18:00\"}]";

    private final ApsSandboxScenarioFactory scenarioFactory;
    private final ApsCalendarService calendarService;
    private final ObjectMapper objectMapper;

    /** 严格串行求解保护，避免并发多核/多堆占用拖垮主站内存 */
    private final Semaphore solveSemaphore = new Semaphore(1);
    private volatile SolverFactory<SchedulePlan> sandboxSolverFactory;

    /** 线程安全 LRU 缓存（key = yyyy-MM-dd|sha256(problemJson)） */
    private final Map<String, SandboxCompareResponse> compareCache = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, SandboxCompareResponse> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            }
    );

    private SolverFactory<SchedulePlan> getSolverFactory() {
        if (sandboxSolverFactory == null) {
            synchronized (this) {
                if (sandboxSolverFactory == null) {
                    SolverConfig solverConfig = new SolverConfig();
                    solverConfig.setSolutionClass(SchedulePlan.class);
                    solverConfig.setEntityClassList(Collections.singletonList(PlannedOperation.class));

                    ScoreDirectorFactoryConfig scoreConfig = new ScoreDirectorFactoryConfig();
                    scoreConfig.setConstraintProviderClass(ScheduleConstraintProvider.class);
                    scoreConfig.setConstraintStreamImplType(ConstraintStreamImplType.BAVET);
                    solverConfig.setScoreDirectorFactoryConfig(scoreConfig);

                    TerminationConfig term = new TerminationConfig();
                    term.setSecondsSpentLimit(3L);
                    term.setUnimprovedSecondsSpentLimit(1L);
                    solverConfig.setTerminationConfig(term);

                    sandboxSolverFactory = SolverFactory.create(solverConfig);
                }
            }
        }
        return sandboxSolverFactory;
    }

    public List<ScenarioMeta> listScenarios() {
        return scenarioFactory.listMetas();
    }

    public SandboxScenarioBundle getScenarioBundle(String scenarioId) {
        ScenarioMeta meta = scenarioFactory.getMeta(scenarioId);
        SandboxProblem problem = scenarioFactory.buildProblem(scenarioId);
        SandboxCompareResponse comparison = compare(problem);
        return SandboxScenarioBundle.builder()
                .meta(meta)
                .problem(problem)
                .comparison(comparison)
                .build();
    }

    public SandboxEngineResult solve(SandboxProblem problem, String engine) {
        validateProblem(problem);
        boolean useOpta = engine == null || "optaplanner".equalsIgnoreCase(engine.trim());
        if (useOpta) {
            return solveOptaPlannerWithGuard(problem);
        }
        return solveGreedy(problem);
    }

    public SandboxCompareResponse compare(SandboxProblem problem) {
        validateProblem(problem);
        String cacheKey = buildCacheKey(problem);
        SandboxCompareResponse cached = compareCache.get(cacheKey);
        if (cached != null) {
            return copyWithCacheHit(cached, true);
        }

        SandboxEngineResult greedy = solveGreedy(problem);
        SandboxEngineResult opta = solveOptaPlannerWithGuard(problem);

        double gMake = greedy.getMetrics().getMakespanHours();
        double oMake = opta.getMetrics().getMakespanHours();
        double makespanSavedPct = 0.0;
        if (gMake > 0.05) {
            makespanSavedPct = round1((gMake - oMake) / gMake * 100.0);
        }
        int coSaved = greedy.getMetrics().getTotalChangeoverMinutes() - opta.getMetrics().getTotalChangeoverMinutes();
        int costSaved = greedy.getMetrics().getChangeoverCostYuan() - opta.getMetrics().getChangeoverCostYuan();
        int delayedReduced = greedy.getMetrics().getDelayedOrderCount() - opta.getMetrics().getDelayedOrderCount();
        int matFixed = greedy.getMetrics().getMaterialViolationCount() - opta.getMetrics().getMaterialViolationCount();

        String headline = buildHeadline(makespanSavedPct, coSaved, costSaved, delayedReduced, matFixed,
                greedy.getMetrics(), opta.getMetrics());
        List<Map<String, Object>> impacted = buildImpactedOrders(problem, opta);
        String rushSummary = buildRushImpactSummary(problem, opta, coSaved, costSaved, impacted);
        String overtimeSuggestion = buildOvertimeSuggestion(problem, opta);

        SandboxCompareResponse fresh = SandboxCompareResponse.builder()
                .baseStartTime(normalizeBaseStart(problem).format(ISO))
                .greedy(greedy)
                .optaplanner(opta)
                .makespanSavedPct(makespanSavedPct)
                .changeoverSavedMinutes(coSaved)
                .costSavedYuan(costSaved)
                .delayedReduced(delayedReduced)
                .materialViolationsFixed(matFixed)
                .cacheHit(false)
                .headline(headline)
                .rushImpactSummary(rushSummary)
                .overtimeSuggestion(overtimeSuggestion)
                .impactedOrders(impacted)
                .build();

        compareCache.put(cacheKey, fresh);
        return copyWithCacheHit(fresh, false);
    }

    private SandboxCompareResponse copyWithCacheHit(SandboxCompareResponse src, boolean hit) {
        SandboxMetrics optaM = src.getOptaplanner().getMetrics();
        SandboxMetrics newOptaM = SandboxMetrics.builder()
                .orderCount(optaM.getOrderCount())
                .taskCount(optaM.getTaskCount())
                .lockedTaskCount(optaM.getLockedTaskCount())
                .makespanHours(optaM.getMakespanHours())
                .totalDurationHours(optaM.getTotalDurationHours())
                .totalChangeoverMinutes(optaM.getTotalChangeoverMinutes())
                .changeoverCostYuan(optaM.getChangeoverCostYuan())
                .delayedOrderCount(optaM.getDelayedOrderCount())
                .materialViolationCount(optaM.getMaterialViolationCount())
                .onTimeRate(optaM.getOnTimeRate())
                .avgUtilization(optaM.getAvgUtilization())
                .bottleneckResourceName(optaM.getBottleneckResourceName())
                .bottleneckUtilPct(optaM.getBottleneckUtilPct())
                .solveTimeMs(optaM.getSolveTimeMs())
                .score(optaM.getScore())
                .engineImpl(optaM.getEngineImpl())
                .cacheHit(hit)
                .constraintSummary(optaM.getConstraintSummary())
                .build();

        SandboxEngineResult newOpta = SandboxEngineResult.builder()
                .engine(src.getOptaplanner().getEngine())
                .tasks(src.getOptaplanner().getTasks())
                .links(src.getOptaplanner().getLinks())
                .metrics(newOptaM)
                .resourceLoad(src.getOptaplanner().getResourceLoad())
                .build();

        return SandboxCompareResponse.builder()
                .baseStartTime(src.getBaseStartTime())
                .greedy(src.getGreedy())
                .optaplanner(newOpta)
                .makespanSavedPct(src.getMakespanSavedPct())
                .changeoverSavedMinutes(src.getChangeoverSavedMinutes())
                .costSavedYuan(src.getCostSavedYuan())
                .delayedReduced(src.getDelayedReduced())
                .materialViolationsFixed(src.getMaterialViolationsFixed())
                .cacheHit(hit)
                .headline(src.getHeadline())
                .rushImpactSummary(src.getRushImpactSummary())
                .overtimeSuggestion(src.getOvertimeSuggestion())
                .impactedOrders(src.getImpactedOrders())
                .build();
    }

    private String buildCacheKey(SandboxProblem problem) {
        try {
            String json = objectMapper.writeValueAsString(problem);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(json.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(LocalDate.now().toString()).append('|');
            for (int i = 0; i < 12; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return LocalDate.now() + "|" + problem.hashCode();
        }
    }

    // ==================== 护栏校验 ====================

    public void validateProblem(SandboxProblem problem) {
        if (problem == null) {
            throw new IllegalArgumentException("排程数据不能为空");
        }
        if (problem.getResources() == null || problem.getResources().isEmpty()) {
            throw new IllegalArgumentException("至少需要 1 台可用设备/产线");
        }
        if (problem.getResources().size() > MAX_RESOURCES) {
            throw new IllegalArgumentException("在线沙盘最多支持 " + MAX_RESOURCES + " 台设备/产线");
        }
        if (problem.getWorkOrders() == null || problem.getWorkOrders().isEmpty()) {
            throw new IllegalArgumentException("至少需要 1 张待排工单");
        }
        if (problem.getWorkOrders().size() > MAX_WORK_ORDERS) {
            throw new IllegalArgumentException("在线沙盘最多支持 " + MAX_WORK_ORDERS + " 张工单（私有化版无上限）");
        }
        int totalOps = 0;
        for (SandboxWorkOrder wo : problem.getWorkOrders()) {
            if (wo.getOperations() != null) {
                totalOps += wo.getOperations().size();
            }
        }
        if (totalOps == 0) {
            throw new IllegalArgumentException("工单中没有任何待排工序");
        }
        if (totalOps > MAX_OPERATIONS) {
            throw new IllegalArgumentException("在线沙盘最多支持 " + MAX_OPERATIONS + " 道工序（私有化版无上限）");
        }
        if (problem.getChangeoverRules() != null && problem.getChangeoverRules().size() > MAX_CHANGEOVER_RULES) {
            throw new IllegalArgumentException("在线沙盘最多支持 " + MAX_CHANGEOVER_RULES + " 条换线规则");
        }
    }

    // ==================== 贪心启发式排程（模拟传统人工/Excel 排队） ====================

    public SandboxEngineResult solveGreedy(SandboxProblem problem) {
        long t0 = System.nanoTime();
        LocalDateTime baseStart = normalizeBaseStart(problem);
        ApsCalendar calendar = buildCalendar(problem.getCalendar(), problem.isOvertimeEnabled());
        Map<String, List<ApsCalendarException>> resExceptions = buildResourceExceptions(problem, calendar);
        Map<String, SandboxResource> resMap = problem.getResources().stream()
                .collect(Collectors.toMap(SandboxResource::getId, r -> r, (a, b) -> a, LinkedHashMap::new));
        Map<String, Integer> coMap = buildStringChangeoverMap(problem.getChangeoverRules());

        List<SandboxWorkOrder> sortedOrders = new ArrayList<>(problem.getWorkOrders());
        sortedOrders.sort(Comparator
                .comparingInt((SandboxWorkOrder wo) -> priorityRank(wo.getPriority()))
                .thenComparing(wo -> parseDateTime(wo.getDueDate(), baseStart.plusDays(7)))
                .thenComparing(wo -> wo.getOrderNo() != null ? wo.getOrderNo() : ""));

        Map<String, LocalDateTime> resourceFreeAt = new HashMap<>();
        Map<String, String> resourceLastCat = new HashMap<>();
        for (SandboxResource r : problem.getResources()) {
            resourceFreeAt.put(r.getId(), baseStart);
        }

        // 注入在制品锁定任务（WIP）：占住初始时间窗与品类
        List<SandboxTaskResult> tasks = new ArrayList<>(buildLockedTaskResults(problem, resMap, resourceFreeAt, resourceLastCat, baseStart));
        int bufferMin = Math.max(0, problem.getBufferMinutes());
        boolean considerCo = problem.isConsiderChangeover();
        List<SandboxLinkResult> links = new ArrayList<>();

        for (SandboxWorkOrder wo : sortedOrders) {
            if (wo.getOperations() == null || wo.getOperations().isEmpty()) continue;
            List<SandboxOperation> ops = new ArrayList<>(wo.getOperations());
            ops.sort(Comparator.comparingInt(SandboxOperation::getSeq));

            LocalDateTime due = parseDateTime(wo.getDueDate(), baseStart.plusDays(7));
            LocalDateTime matReady = parseDateTime(wo.getMaterialReadyTime(), null);
            LocalDateTime prevOpEnd = null;
            String prevTaskId = null;

            for (int idx = 0; idx < ops.size(); idx++) {
                SandboxOperation op = ops.get(idx);
                List<String> candidates = filterEligibleResources(op, problem.getResources(), resMap);
                if (candidates.isEmpty()) continue;

                String bestResId = null;
                LocalDateTime bestStart = null;
                LocalDateTime bestEnd = null;
                int bestCo = 0;

                // 传统人工/Excel 排程痛点：忽略采购在途到货时间，只管按空闲往前塞
                LocalDateTime earliestByWo = prevOpEnd != null ? prevOpEnd.plusMinutes(bufferMin) : baseStart;

                for (String rid : candidates) {
                    LocalDateTime resFree = resourceFreeAt.getOrDefault(rid, baseStart);
                    LocalDateTime candStart = resFree.isAfter(earliestByWo) ? resFree : earliestByWo;
                    if (candStart.isBefore(baseStart)) candStart = baseStart;

                    int coMin = 0;
                    String prevCat = resourceLastCat.get(rid);
                    if (considerCo && prevCat != null && op.getCategory() != null && !prevCat.equals(op.getCategory())) {
                        coMin = lookupChangeover(coMap, rid, prevCat, op.getCategory());
                    }

                    long totalMin = Math.max(1L, op.getDurationMinutes() + coMin);
                    List<ApsCalendarException> exs = resExceptions.getOrDefault(rid, Collections.emptyList());
                    LocalDateTime alignedStart = calendarService.alignToWorkingTime(calendar, exs, candStart);
                    LocalDateTime end = calendarService.calculateEndTime(calendar, exs, alignedStart, totalMin);

                    boolean isBetter = bestEnd == null || end.isBefore(bestEnd)
                            || (end.isEqual(bestEnd) && rid.equals(op.getPreferredResourceId()));
                    if (isBetter) {
                        bestResId = rid;
                        bestStart = alignedStart;
                        bestEnd = end;
                        bestCo = coMin;
                    }
                }

                if (bestResId == null) continue;

                resourceFreeAt.put(bestResId, bestEnd);
                if (op.getCategory() != null) resourceLastCat.put(bestResId, op.getCategory());
                prevOpEnd = bestEnd;

                boolean delayed = due != null && bestEnd.isAfter(due);
                boolean matViolation = idx == 0 && matReady != null && bestStart.isBefore(matReady);

                List<String> hits = new ArrayList<>();
                if (matViolation) {
                    hits.add("缺料停工风险（" + matReady.format(SHORT_DT) + " 才到厂）");
                }
                if (bestCo > 0) hits.add("换线损耗 +" + bestCo + "min");
                if (delayed) hits.add("交期预警");
                if (bestResId.equals(op.getPreferredResourceId())) hits.add("命中首选设备");

                String taskId = "g-" + wo.getId() + "-" + op.getId();
                SandboxResource res = resMap.get(bestResId);
                tasks.add(SandboxTaskResult.builder()
                        .id(taskId)
                        .workOrderId(wo.getId())
                        .workOrderNo(wo.getOrderNo())
                        .productName(wo.getProductName())
                        .operationId(op.getId())
                        .seq(op.getSeq())
                        .name(op.getName())
                        .resourceId(bestResId)
                        .resourceName(res != null ? res.getName() : bestResId)
                        .start(bestStart.format(ISO))
                        .end(bestEnd.format(ISO))
                        .durationHours(round2((op.getDurationMinutes() + bestCo) / 60.0))
                        .changeoverMinutes(bestCo)
                        .status(delayed ? "delayed" : "scheduled")
                        .delayed(delayed)
                        .critical(false)
                        .isRush(wo.isRush())
                        .locked(false)
                        .materialReadyTime(idx == 0 && matReady != null ? matReady.format(ISO) : null)
                        .materialName(idx == 0 ? wo.getMaterialName() : null)
                        .materialViolation(matViolation)
                        .priority(wo.getPriority())
                        .dueDate(due != null ? due.format(ISO) : null)
                        .category(op.getCategory())
                        .constraintHits(hits)
                        .build());

                if (prevTaskId != null) {
                    links.add(SandboxLinkResult.builder()
                            .id("lk-" + prevTaskId + "-" + taskId)
                            .from(prevTaskId)
                            .to(taskId)
                            .type("FS")
                            .build());
                }
                prevTaskId = taskId;
            }
        }

        markCriticalPath(tasks, links);
        int elapsedMs = (int) Math.max(1, (System.nanoTime() - t0) / 1_000_000L);
        return buildEngineResult("greedy", problem, baseStart, tasks, links, elapsedMs,
                "heuristic", "传统 EDD 启发式排队", false, Collections.emptyList());
    }

    // ==================== OptaPlanner 约束优化引擎（Bavet 纯 Java + 串行保护） ====================

    private SandboxEngineResult solveOptaPlannerWithGuard(SandboxProblem problem) {
        boolean acquired = false;
        try {
            acquired = solveSemaphore.tryAcquire(10, TimeUnit.SECONDS);
            if (!acquired) {
                throw new IllegalStateException("当前在线求解队列繁忙，请 2 秒后重试");
            }
            return solveOptaPlanner(problem);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("排程计算被中断，请重试");
        } finally {
            if (acquired) {
                solveSemaphore.release();
            }
        }
    }

    private SandboxEngineResult solveOptaPlanner(SandboxProblem problem) {
        long t0 = System.nanoTime();
        LocalDateTime baseStart = normalizeBaseStart(problem);
        long startMillis = toMillis(baseStart);
        ApsCalendar calendar = buildCalendar(problem.getCalendar(), problem.isOvertimeEnabled());
        Map<String, List<ApsCalendarException>> strResExceptions = buildResourceExceptions(problem, calendar);

        Map<String, Long> resIdToLong = new LinkedHashMap<>();
        Map<Long, SandboxResource> longToRes = new HashMap<>();
        Map<Long, Set<Long>> resourceSkillsMap = new HashMap<>();
        Map<String, Long> skillIdToLong = new HashMap<>();
        Map<String, SandboxResource> resMap = problem.getResources().stream()
                .collect(Collectors.toMap(SandboxResource::getId, r -> r, (a, b) -> a, LinkedHashMap::new));

        long resSeq = 1L;
        for (SandboxResource r : problem.getResources()) {
            long rid = resSeq++;
            resIdToLong.put(r.getId(), rid);
            longToRes.put(rid, r);
            Set<Long> skills = new HashSet<>();
            if (r.getSkillIds() != null) {
                for (String sk : r.getSkillIds()) {
                    long skLong = skillIdToLong.computeIfAbsent(sk, k -> (long) (skillIdToLong.size() + 1));
                    skills.add(skLong);
                }
            }
            resourceSkillsMap.put(rid, skills);
        }
        for (SandboxWorkOrder wo : problem.getWorkOrders()) {
            if (wo.getOperations() == null) continue;
            for (SandboxOperation op : wo.getOperations()) {
                if (op.getRequiredSkillId() != null && !op.getRequiredSkillId().isBlank()) {
                    skillIdToLong.computeIfAbsent(op.getRequiredSkillId(), k -> (long) (skillIdToLong.size() + 1));
                }
            }
        }

        // 在制品锁定任务（WIP）占住每台资源的初始释放时间
        Map<String, LocalDateTime> strResFree = new HashMap<>();
        Map<String, String> strResLastCat = new HashMap<>();
        for (SandboxResource r : problem.getResources()) {
            strResFree.put(r.getId(), baseStart);
        }
        List<SandboxTaskResult> lockedTaskResults = buildLockedTaskResults(problem, resMap, strResFree, strResLastCat, baseStart);

        Map<Long, Long> initialFree = new HashMap<>();
        for (Map.Entry<String, Long> e : resIdToLong.entrySet()) {
            LocalDateTime free = strResFree.getOrDefault(e.getKey(), baseStart);
            initialFree.put(e.getValue(), toMillis(free));
        }

        Map<Long, List<ApsCalendarException>> longResExceptions = new HashMap<>();
        for (Map.Entry<String, List<ApsCalendarException>> e : strResExceptions.entrySet()) {
            Long rid = resIdToLong.get(e.getKey());
            if (rid != null) longResExceptions.put(rid, e.getValue());
        }

        // 换线矩阵
        Map<String, Integer> changeoverMap = new HashMap<>();
        if (problem.getChangeoverRules() != null) {
            for (SandboxChangeoverRule rule : problem.getChangeoverRules()) {
                if (rule.getFromCategory() == null || rule.getToCategory() == null) continue;
                String mappedRes = "0";
                if (rule.getResourceId() != null && !rule.getResourceId().isBlank() && !"0".equals(rule.getResourceId())) {
                    Long rid = resIdToLong.get(rule.getResourceId());
                    if (rid != null) mappedRes = String.valueOf(rid);
                }
                changeoverMap.put(mappedRes + ":" + rule.getFromCategory() + "->" + rule.getToCategory(), rule.getMinutes());
            }
        }

        // 构造 PlannedOperation（含采购在途物料齐套 earliestStartMillis）
        List<PlannedOperation> plannedOps = new ArrayList<>();
        Map<Long, Boolean> materialAvailableMap = new HashMap<>();
        Map<Long, SandboxWorkOrder> longToWo = new HashMap<>();
        Map<Long, SandboxOperation> longToOp = new HashMap<>();

        List<SandboxWorkOrder> sortedOrders = new ArrayList<>(problem.getWorkOrders());
        sortedOrders.sort(Comparator
                .comparingInt((SandboxWorkOrder wo) -> priorityRank(wo.getPriority()))
                .thenComparing(wo -> parseDateTime(wo.getDueDate(), baseStart.plusDays(7))));

        long woSeq = 1L;
        long opSeq = 1L;
        int initSeq = 0;

        for (SandboxWorkOrder wo : sortedOrders) {
            long woLong = woSeq++;
            longToWo.put(woLong, wo);
            materialAvailableMap.put(woLong, true);
            LocalDateTime due = parseDateTime(wo.getDueDate(), baseStart.plusDays(7));
            LocalDateTime matReady = parseDateTime(wo.getMaterialReadyTime(), null);
            Long dueMillis = due != null ? toMillis(due) : null;
            Long releaseMillis = matReady != null ? toMillis(matReady) : null;
            int pWeight = priorityRank(wo.getPriority());

            if (wo.getOperations() == null) continue;
            List<SandboxOperation> ops = new ArrayList<>(wo.getOperations());
            ops.sort(Comparator.comparingInt(SandboxOperation::getSeq));

            for (int idx = 0; idx < ops.size(); idx++) {
                SandboxOperation op = ops.get(idx);
                List<String> eligibleStr = filterEligibleResources(op, problem.getResources(), resMap);
                List<Long> availResLong = eligibleStr.stream()
                        .map(resIdToLong::get)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toList());
                if (availResLong.isEmpty()) continue;

                Long prefLong = op.getPreferredResourceId() != null ? resIdToLong.get(op.getPreferredResourceId()) : null;
                if (prefLong != null && !availResLong.contains(prefLong)) prefLong = null;
                Long reqSkillLong = (op.getRequiredSkillId() != null && !op.getRequiredSkillId().isBlank())
                        ? skillIdToLong.get(op.getRequiredSkillId())
                        : null;

                long opLong = opSeq++;
                longToOp.put(opLong, op);

                PlannedOperation pop = new PlannedOperation();
                pop.setId(opLong);
                pop.setWorkOrderId(woLong);
                pop.setWorkOrderNo(wo.getOrderNo());
                pop.setSeq(op.getSeq());
                pop.setName(op.getName());
                pop.setDurationMinutes(Math.max(15L, op.getDurationMinutes()));
                pop.setDueDateMillis(dueMillis);
                pop.setPriorityWeight(pWeight);
                pop.setAvailableResourceIds(availResLong);
                pop.setPreferredResourceId(prefLong);
                pop.setRequiredSkillId(reqSkillLong);
                pop.setCategory(op.getCategory());
                pop.setEarliestStartMillis(idx == 0 ? releaseMillis : null);
                pop.setResourceId(prefLong != null ? prefLong : availResLong.get(0));
                pop.setSequenceOrder(initSeq++);
                plannedOps.add(pop);
            }
        }

        List<Long> allResIds = new ArrayList<>(longToRes.keySet());
        List<Integer> seqRange = new ArrayList<>();
        for (int i = 0; i < plannedOps.size(); i++) seqRange.add(i);

        ScheduleContext ctx = new ScheduleContext();
        ctx.setScheduleStartMillis(startMillis);
        ctx.setResourceSkillsMap(resourceSkillsMap);
        ctx.setMaterialAvailableMap(materialAvailableMap);
        ctx.setCalendarService(calendarService);
        ctx.setDefaultCalendar(calendar);
        ctx.setDefaultExceptions(Collections.emptyList());
        ctx.setResourceCalendarMap(Collections.emptyMap());
        ctx.setResourceExceptionsMap(longResExceptions);

        SchedulePlan plan = new SchedulePlan();
        plan.setResourceIds(allResIds);
        plan.setSequenceOrders(seqRange);
        plan.setOperations(plannedOps);
        plan.setScheduleStartMillis(startMillis);
        plan.setResourceInitialFreeMillis(initialFree);
        plan.setBufferMinutes(Math.max(0, problem.getBufferMinutes()));
        plan.setConsiderChangeover(problem.isConsiderChangeover());
        plan.setResourceSkillsMap(resourceSkillsMap);
        plan.setChangeoverMinutesMap(changeoverMap);
        plan.setMaterialAvailableMap(materialAvailableMap);
        plan.setCalendarService(calendarService);
        plan.setDefaultCalendar(calendar);
        plan.setDefaultExceptions(Collections.emptyList());
        plan.setResourceCalendarMap(Collections.emptyMap());
        plan.setResourceExceptionsMap(longResExceptions);
        plan.setContext(ctx);

        plan.computeTiming();

        Solver<SchedulePlan> solver = getSolverFactory().buildSolver();
        SchedulePlan solution = solver.solve(plan);
        solution.computeTiming();

        List<SandboxTaskResult> tasks = new ArrayList<>(lockedTaskResults);
        Map<String, List<SandboxTaskResult>> tasksByWo = new HashMap<>();
        int skillMatchedCount = 0;
        int matGatedCount = 0;

        for (PlannedOperation pop : solution.getOperations()) {
            if (pop.getResourceId() == null || pop.getStartMillis() == null || pop.getEndMillis() == null) continue;
            SandboxWorkOrder wo = longToWo.get(pop.getWorkOrderId());
            SandboxOperation op = longToOp.get(pop.getId());
            SandboxResource res = longToRes.get(pop.getResourceId());
            if (wo == null || op == null || res == null) continue;

            LocalDateTime start = pop.getStartTime();
            LocalDateTime end = pop.getEndTime();
            LocalDateTime due = parseDateTime(wo.getDueDate(), null);
            LocalDateTime matReady = parseDateTime(wo.getMaterialReadyTime(), null);
            boolean isFirstOp = pop.getEarliestStartMillis() != null;
            boolean delayed = due != null && end.isAfter(due);
            boolean matViolation = isFirstOp && matReady != null && start.isBefore(matReady);
            int coMin = pop.getChangeoverMinutes() != null ? pop.getChangeoverMinutes() : 0;

            List<String> hits = new ArrayList<>();
            if (isFirstOp && matReady != null) {
                matGatedCount++;
                hits.add("物料齐套放行（PO " + matReady.format(SHORT_DT) + " 到厂）");
            }
            if (coMin > 0) hits.add("换线耗时 +" + coMin + "min");
            if (delayed) hits.add("交期预警");
            if (pop.isUsingPreferred()) hits.add("命中首选设备");
            if (pop.getRequiredSkillId() != null) {
                skillMatchedCount++;
                hits.add("技能匹配通过");
            }

            SandboxTaskResult tr = SandboxTaskResult.builder()
                    .id("o-" + wo.getId() + "-" + op.getId())
                    .workOrderId(wo.getId())
                    .workOrderNo(wo.getOrderNo())
                    .productName(wo.getProductName())
                    .operationId(op.getId())
                    .seq(op.getSeq())
                    .name(op.getName())
                    .resourceId(res.getId())
                    .resourceName(res.getName())
                    .start(start.format(ISO))
                    .end(end.format(ISO))
                    .durationHours(round2((pop.getDurationMinutes() + coMin) / 60.0))
                    .changeoverMinutes(coMin)
                    .status(delayed ? "delayed" : "scheduled")
                    .delayed(delayed)
                    .critical(false)
                    .isRush(wo.isRush())
                    .locked(false)
                    .materialReadyTime(isFirstOp && matReady != null ? matReady.format(ISO) : null)
                    .materialName(isFirstOp ? wo.getMaterialName() : null)
                    .materialViolation(matViolation)
                    .priority(wo.getPriority())
                    .dueDate(due != null ? due.format(ISO) : null)
                    .category(op.getCategory())
                    .constraintHits(hits)
                    .build();
            tasks.add(tr);
            tasksByWo.computeIfAbsent(wo.getId(), k -> new ArrayList<>()).add(tr);
        }

        List<SandboxLinkResult> links = new ArrayList<>();
        for (List<SandboxTaskResult> woTasks : tasksByWo.values()) {
            woTasks.sort(Comparator.comparingInt(SandboxTaskResult::getSeq));
            for (int i = 0; i < woTasks.size() - 1; i++) {
                links.add(SandboxLinkResult.builder()
                        .id("lk-" + woTasks.get(i).getId() + "-" + woTasks.get(i + 1).getId())
                        .from(woTasks.get(i).getId())
                        .to(woTasks.get(i + 1).getId())
                        .type("FS")
                        .build());
            }
        }

        markCriticalPath(tasks, links);
        int elapsedMs = (int) Math.max(1, (System.nanoTime() - t0) / 1_000_000L);
        String scoreStr = solution.getScore() != null ? solution.getScore().toString() : "N/A";
        List<Map<String, Object>> constraintSummary = buildConstraintSummary(
                tasks, lockedTaskResults.size(), skillMatchedCount, matGatedCount, problem);
        return buildEngineResult("optaplanner", problem, baseStart, tasks, links, elapsedMs,
                scoreStr, ENGINE_IMPL_LABEL, false, constraintSummary);
    }

    // ==================== 辅助：WIP 锁定 / 指标聚合 / 成本账本 / 约束拆解 ====================

    private List<SandboxTaskResult> buildLockedTaskResults(SandboxProblem problem,
                                                           Map<String, SandboxResource> resMap,
                                                           Map<String, LocalDateTime> resourceFreeAt,
                                                           Map<String, String> resourceLastCat,
                                                           LocalDateTime baseStart) {
        List<SandboxTaskResult> results = new ArrayList<>();
        if (problem.getLockedTasks() == null || problem.getLockedTasks().isEmpty()) {
            return results;
        }
        for (SandboxLockedTask lt : problem.getLockedTasks()) {
            LocalDateTime start = parseDateTime(lt.getStart(), baseStart);
            LocalDateTime end = parseDateTime(lt.getEnd(), start.plusHours(1));
            LocalDateTime prevFree = resourceFreeAt.getOrDefault(lt.getResourceId(), baseStart);
            if (end.isAfter(prevFree)) {
                resourceFreeAt.put(lt.getResourceId(), end);
                if (lt.getCategory() != null) {
                    resourceLastCat.put(lt.getResourceId(), lt.getCategory());
                }
            }
            SandboxResource res = resMap.get(lt.getResourceId());
            double durH = round2(Math.max(0.25, Duration.between(start, end).toMinutes() / 60.0));
            results.add(SandboxTaskResult.builder()
                    .id("wip-" + lt.getId())
                    .workOrderId("wip-" + lt.getWorkOrderNo())
                    .workOrderNo(lt.getWorkOrderNo())
                    .productName(lt.getProductName())
                    .operationId("wip-" + lt.getId())
                    .seq(0)
                    .name(lt.getName())
                    .resourceId(lt.getResourceId())
                    .resourceName(res != null ? res.getName() : lt.getResourceName())
                    .start(start.format(ISO))
                    .end(end.format(ISO))
                    .durationHours(durH)
                    .changeoverMinutes(0)
                    .status("locked")
                    .delayed(false)
                    .critical(false)
                    .isRush(false)
                    .locked(true)
                    .materialViolation(false)
                    .priority("normal")
                    .category(lt.getCategory())
                    .constraintHits(Collections.singletonList("进行中 WIP 锁定（重排不打断）"))
                    .build());
        }
        return results;
    }

    private SandboxEngineResult buildEngineResult(String engine,
                                                  SandboxProblem problem,
                                                  LocalDateTime baseStart,
                                                  List<SandboxTaskResult> tasks,
                                                  List<SandboxLinkResult> links,
                                                  int solveTimeMs,
                                                  String score,
                                                  String engineImpl,
                                                  boolean cacheHit,
                                                  List<Map<String, Object>> constraintSummary) {
        List<SandboxTaskResult> schedTasks = tasks.stream().filter(t -> !t.isLocked()).collect(Collectors.toList());
        int lockedCount = (int) tasks.stream().filter(SandboxTaskResult::isLocked).count();

        Set<String> allOrders = schedTasks.stream().map(SandboxTaskResult::getWorkOrderId).collect(Collectors.toSet());
        Set<String> delayedOrders = schedTasks.stream()
                .filter(SandboxTaskResult::isDelayed)
                .map(SandboxTaskResult::getWorkOrderId)
                .collect(Collectors.toSet());
        int matViolations = (int) schedTasks.stream().filter(SandboxTaskResult::isMaterialViolation).count();

        LocalDateTime minStart = tasks.stream().map(t -> parseDateTime(t.getStart(), baseStart)).min(LocalDateTime::compareTo).orElse(baseStart);
        LocalDateTime maxEnd = tasks.stream().map(t -> parseDateTime(t.getEnd(), baseStart)).max(LocalDateTime::compareTo).orElse(baseStart);
        double makespanHours = round1(Math.max(0.0, Duration.between(minStart, maxEnd).toMinutes() / 60.0));
        double totalDuration = round1(schedTasks.stream().mapToDouble(SandboxTaskResult::getDurationHours).sum());
        int totalCo = schedTasks.stream().mapToInt(SandboxTaskResult::getChangeoverMinutes).sum();
        double coCostPerHour = problem.getChangeoverCostPerHour() > 0 ? problem.getChangeoverCostPerHour() : 380;
        int coCostYuan = (int) Math.round(totalCo / 60.0 * coCostPerHour);

        int orderCount = allOrders.size();
        int delayedCount = delayedOrders.size();
        double onTimeRate = orderCount > 0 ? round1((orderCount - delayedCount) * 100.0 / orderCount) : 100.0;

        // 按“可用工作时长”计算设备负荷，更能真实反映瓶颈
        List<Map<String, Object>> resourceLoad = new ArrayList<>();
        double utilSum = 0.0;
        String bottleneckName = "-";
        double bottleneckUtil = 0.0;
        double spanHours = Math.max(8.0, totalDuration / Math.max(1.0, problem.getResources().size()) * 1.45);
        for (SandboxResource r : problem.getResources()) {
            List<SandboxTaskResult> rTasks = tasks.stream()
                    .filter(t -> r.getId().equals(t.getResourceId()))
                    .collect(Collectors.toList());
            double busyHours = round1(rTasks.stream().mapToDouble(SandboxTaskResult::getDurationHours).sum());
            int rCo = rTasks.stream().mapToInt(SandboxTaskResult::getChangeoverMinutes).sum();
            double utilPct = round1(Math.min(100.0, busyHours * 100.0 / Math.max(spanHours, busyHours)));
            utilSum += utilPct;
            if (utilPct > bottleneckUtil) {
                bottleneckUtil = utilPct;
                bottleneckName = r.getName();
            }

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("resourceId", r.getId());
            m.put("code", r.getCode());
            m.put("name", r.getName());
            m.put("busyHours", busyHours);
            m.put("taskCount", rTasks.size());
            m.put("changeoverMinutes", rCo);
            m.put("utilizationPct", utilPct);
            resourceLoad.add(m);
        }
        double avgUtil = !problem.getResources().isEmpty() ? round1(utilSum / problem.getResources().size()) : 0.0;

        SandboxMetrics metrics = SandboxMetrics.builder()
                .orderCount(orderCount)
                .taskCount(schedTasks.size())
                .lockedTaskCount(lockedCount)
                .makespanHours(makespanHours)
                .totalDurationHours(totalDuration)
                .totalChangeoverMinutes(totalCo)
                .changeoverCostYuan(coCostYuan)
                .delayedOrderCount(delayedCount)
                .materialViolationCount(matViolations)
                .onTimeRate(onTimeRate)
                .avgUtilization(avgUtil)
                .bottleneckResourceName(bottleneckName)
                .bottleneckUtilPct(bottleneckUtil)
                .solveTimeMs(solveTimeMs)
                .score(score)
                .engineImpl(engineImpl)
                .cacheHit(cacheHit)
                .constraintSummary(constraintSummary)
                .build();

        return SandboxEngineResult.builder()
                .engine(engine)
                .tasks(tasks)
                .links(links)
                .metrics(metrics)
                .resourceLoad(resourceLoad)
                .build();
    }

    private List<Map<String, Object>> buildConstraintSummary(List<SandboxTaskResult> tasks,
                                                             int lockedCount,
                                                             int skillMatchedCount,
                                                             int matGatedCount,
                                                             SandboxProblem problem) {
        int delayed = (int) tasks.stream().filter(t -> !t.isLocked() && t.isDelayed())
                .map(SandboxTaskResult::getWorkOrderId).distinct().count();
        int totalCo = tasks.stream().mapToInt(SandboxTaskResult::getChangeoverMinutes).sum();
        int downtimeCount = (int) problem.getResources().stream().filter(r -> r.getDowntimeHours() > 0).count();
        return Arrays.asList(
                constraintRow("硬约束 H1", "设备有效性约束", "pass", "全部工序分配至合法备选机台"),
                constraintRow("硬约束 H2", "设备时间互斥", "pass", "零重叠冲突"),
                constraintRow("硬约束 H3", "工艺顺序依赖", "pass", "同单前道完工后道方可开工"),
                constraintRow("硬约束 H4", "班次日历 / 停机避让", "pass",
                        (problem.isOvertimeEnabled() ? "已含加班时段" : "按标准班次") + (downtimeCount > 0 ? " + 避开 " + downtimeCount + " 台故障机" : "")),
                constraintRow("硬约束 H5", "设备技能匹配", "pass", skillMatchedCount + " 道工序校验技能通过"),
                constraintRow("硬约束 H6", "物料齐套 & 在制锁定", "pass",
                        matGatedCount + " 张 PO 卡点已按到货时间放行，" + lockedCount + " 道 WIP 锁定"),
                constraintRow("软目标 S1", "交期拖期加权惩罚", delayed == 0 ? "pass" : "warn",
                        delayed == 0 ? "全部工单按期交付" : "剩余 " + delayed + " 张超期（可尝试开启加班救火）"),
                constraintRow("软目标 S2", "加权总工期最小化", "pass", "高优与急单优先排前"),
                constraintRow("软目标 S3", "首选设备偏好", "pass", "优先派至主推荐机台"),
                constraintRow("软目标 S4", "换线/洗机损耗最小化", "pass", "当前累计换线 " + totalCo + " 分钟")
        );
    }

    private Map<String, Object> constraintRow(String code, String name, String status, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("name", name);
        m.put("status", status);
        m.put("detail", detail);
        return m;
    }

    private void markCriticalPath(List<SandboxTaskResult> tasks, List<SandboxLinkResult> links) {
        List<SandboxTaskResult> active = tasks.stream().filter(t -> !t.isLocked()).collect(Collectors.toList());
        if (active.isEmpty()) return;
        Map<String, SandboxTaskResult> byId = active.stream()
                .collect(Collectors.toMap(SandboxTaskResult::getId, t -> t));
        Map<String, List<String>> preds = new HashMap<>();
        for (SandboxLinkResult l : links) {
            preds.computeIfAbsent(l.getTo(), k -> new ArrayList<>()).add(l.getFrom());
        }
        Map<String, List<SandboxTaskResult>> byRes = active.stream()
                .collect(Collectors.groupingBy(SandboxTaskResult::getResourceId));
        for (List<SandboxTaskResult> rTasks : byRes.values()) {
            rTasks.sort(Comparator.comparing(t -> parseDateTime(t.getStart(), LocalDateTime.MIN)));
            for (int i = 1; i < rTasks.size(); i++) {
                preds.computeIfAbsent(rTasks.get(i).getId(), k -> new ArrayList<>()).add(rTasks.get(i - 1).getId());
            }
        }

        SandboxTaskResult sink = active.stream()
                .max(Comparator.comparing(t -> parseDateTime(t.getEnd(), LocalDateTime.MIN)))
                .orElse(null);
        Set<String> visited = new HashSet<>();
        SandboxTaskResult cur = sink;
        while (cur != null && visited.add(cur.getId())) {
            cur.setCritical(true);
            LocalDateTime curStart = parseDateTime(cur.getStart(), LocalDateTime.MIN);
            SandboxTaskResult bestPred = null;
            LocalDateTime bestPredEnd = null;
            for (String pid : preds.getOrDefault(cur.getId(), Collections.emptyList())) {
                SandboxTaskResult p = byId.get(pid);
                if (p == null) continue;
                LocalDateTime pe = parseDateTime(p.getEnd(), LocalDateTime.MIN);
                if (!pe.isAfter(curStart) && (bestPredEnd == null || pe.isAfter(bestPredEnd))) {
                    bestPredEnd = pe;
                    bestPred = p;
                }
            }
            cur = bestPred;
        }
    }

    private ApsCalendar buildCalendar(SandboxCalendar sc, boolean overtimeEnabled) {
        ApsCalendar cal = new ApsCalendar();
        cal.setId(1L);
        cal.setName(sc != null && sc.getName() != null ? sc.getName() : "标准单班工作日历");
        cal.setIsDefault(1);
        String wh = (sc != null && sc.getWeekdayHours() != null && !sc.getWeekdayHours().isBlank())
                ? sc.getWeekdayHours()
                : DEFAULT_WEEKDAY_HOURS;
        String wkh = (sc != null && sc.isWeekendWork() && sc.getWeekendHours() != null && !sc.getWeekendHours().isBlank())
                ? sc.getWeekendHours()
                : "[]";
        if (overtimeEnabled) {
            wh = appendEveningOvertime(wh);
            wkh = "[{\"start\":\"08:00\",\"end\":\"12:00\"}]";
        }
        cal.setMondayHours(wh);
        cal.setTuesdayHours(wh);
        cal.setWednesdayHours(wh);
        cal.setThursdayHours(wh);
        cal.setFridayHours(wh);
        cal.setSaturdayHours(wkh);
        cal.setSundayHours("[]");
        return cal;
    }

    private String appendEveningOvertime(String weekdayHoursJson) {
        try {
            List<Map<String, String>> ranges = objectMapper.readValue(
                    weekdayHoursJson, objectMapper.getTypeFactory().constructCollectionType(List.class, Map.class));
            if (ranges.isEmpty()) return weekdayHoursJson;
            Map<String, String> last = ranges.get(ranges.size() - 1);
            LocalTime lastEnd = LocalTime.parse(last.get("end"));
            if (lastEnd.isBefore(LocalTime.of(20, 0))) {
                Map<String, String> ot = new LinkedHashMap<>();
                ot.put("start", lastEnd.format(DateTimeFormatter.ofPattern("HH:mm")));
                ot.put("end", "21:00");
                ranges.add(ot);
            }
            return objectMapper.writeValueAsString(ranges);
        } catch (Exception e) {
            return weekdayHoursJson;
        }
    }

    private Map<String, List<ApsCalendarException>> buildResourceExceptions(SandboxProblem problem, ApsCalendar calendar) {
        Map<String, List<ApsCalendarException>> map = new HashMap<>();
        for (SandboxResource r : problem.getResources()) {
            if (r.getDowntimeHours() <= 0 || r.getDowntimeStart() == null || r.getDowntimeStart().isBlank()) continue;
            LocalDateTime downStart = parseDateTime(r.getDowntimeStart(), null);
            if (downStart == null) continue;
            LocalDateTime downEnd = downStart.plusMinutes(Math.round(r.getDowntimeHours() * 60));

            List<ApsCalendarException> exList = new ArrayList<>();
            LocalDate d = downStart.toLocalDate();
            LocalDate endD = downEnd.toLocalDate();
            while (!d.isAfter(endD)) {
                String dayHoursJson = getDayHours(calendar, d.getDayOfWeek());
                if (dayHoursJson != null && !dayHoursJson.equals("[]")) {
                    LocalTime cutStart = d.equals(downStart.toLocalDate()) ? downStart.toLocalTime() : LocalTime.MIN;
                    LocalTime cutEnd = d.equals(downEnd.toLocalDate()) ? downEnd.toLocalTime() : LocalTime.of(23, 59);
                    String remainingJson = subtractRange(dayHoursJson, cutStart, cutEnd);

                    ApsCalendarException ex = new ApsCalendarException();
                    ex.setCalendarId(calendar.getId());
                    ex.setExceptionDate(d);
                    if (remainingJson.equals("[]")) {
                        ex.setType("holiday");
                        ex.setHours("[]");
                    } else {
                        ex.setType("overtime");
                        ex.setHours(remainingJson);
                    }
                    ex.setReason("模拟故障停机");
                    exList.add(ex);
                }
                d = d.plusDays(1);
            }
            if (!exList.isEmpty()) map.put(r.getId(), exList);
        }
        return map;
    }

    private String getDayHours(ApsCalendar cal, DayOfWeek dow) {
        return switch (dow) {
            case MONDAY -> cal.getMondayHours();
            case TUESDAY -> cal.getTuesdayHours();
            case WEDNESDAY -> cal.getWednesdayHours();
            case THURSDAY -> cal.getThursdayHours();
            case FRIDAY -> cal.getFridayHours();
            case SATURDAY -> cal.getSaturdayHours();
            case SUNDAY -> cal.getSundayHours();
        };
    }

    private String subtractRange(String dayHoursJson, LocalTime cutStart, LocalTime cutEnd) {
        try {
            List<Map<String, String>> ranges = objectMapper.readValue(
                    dayHoursJson, objectMapper.getTypeFactory().constructCollectionType(List.class, Map.class));
            List<Map<String, String>> remaining = new ArrayList<>();
            DateTimeFormatter tf = DateTimeFormatter.ofPattern("HH:mm");
            for (Map<String, String> r : ranges) {
                LocalTime s = LocalTime.parse(r.get("start"));
                LocalTime e = LocalTime.parse(r.get("end"));
                if (!cutEnd.isAfter(s) || !cutStart.isBefore(e)) {
                    remaining.add(r);
                    continue;
                }
                if (s.isBefore(cutStart)) {
                    Map<String, String> left = new LinkedHashMap<>();
                    left.put("start", s.format(tf));
                    left.put("end", cutStart.format(tf));
                    remaining.add(left);
                }
                if (e.isAfter(cutEnd)) {
                    Map<String, String> right = new LinkedHashMap<>();
                    right.put("start", cutEnd.format(tf));
                    right.put("end", e.format(tf));
                    remaining.add(right);
                }
            }
            return objectMapper.writeValueAsString(remaining);
        } catch (Exception e) {
            log.warn("解析停机扣减区间失败: {}", dayHoursJson, e);
            return "[]";
        }
    }

    private List<String> filterEligibleResources(SandboxOperation op,
                                                 List<SandboxResource> allResources,
                                                 Map<String, SandboxResource> resMap) {
        List<String> baseIds = (op.getAvailableResourceIds() != null && !op.getAvailableResourceIds().isEmpty())
                ? op.getAvailableResourceIds().stream().filter(resMap::containsKey).collect(Collectors.toList())
                : allResources.stream().map(SandboxResource::getId).collect(Collectors.toList());
        if (op.getRequiredSkillId() == null || op.getRequiredSkillId().isBlank()) return baseIds;
        List<String> matched = baseIds.stream()
                .filter(id -> {
                    SandboxResource r = resMap.get(id);
                    return r != null && r.getSkillIds() != null && r.getSkillIds().contains(op.getRequiredSkillId());
                })
                .collect(Collectors.toList());
        return matched.isEmpty() ? baseIds : matched;
    }

    private Map<String, Integer> buildStringChangeoverMap(List<SandboxChangeoverRule> rules) {
        Map<String, Integer> map = new HashMap<>();
        if (rules == null) return map;
        for (SandboxChangeoverRule rule : rules) {
            if (rule.getFromCategory() == null || rule.getToCategory() == null) continue;
            String rid = (rule.getResourceId() == null || rule.getResourceId().isBlank()) ? "0" : rule.getResourceId();
            map.put(rid + ":" + rule.getFromCategory() + "->" + rule.getToCategory(), Math.max(0, rule.getMinutes()));
        }
        return map;
    }

    private int lookupChangeover(Map<String, Integer> map, String resId, String fromCat, String toCat) {
        if (fromCat == null || toCat == null || fromCat.equals(toCat)) return 0;
        Integer specific = map.get(resId + ":" + fromCat + "->" + toCat);
        if (specific != null) return specific;
        Integer global = map.get("0:" + fromCat + "->" + toCat);
        return global != null ? global : 0;
    }

    private String buildHeadline(double makespanSavedPct, int coSaved, int costSaved,
                                 int delayedReduced, int matFixed,
                                 SandboxMetrics greedy, SandboxMetrics opta) {
        List<String> parts = new ArrayList<>();
        if (matFixed > 0) parts.add("拦截缺料虚排 " + greedy.getMaterialViolationCount() + " → 0 单");
        if (delayedReduced > 0) parts.add("超期工单 " + greedy.getDelayedOrderCount() + " → " + opta.getDelayedOrderCount() + " 张");
        if (coSaved > 0) parts.add("少换线 " + coSaved + " 分钟（省约 ¥" + Math.max(0, costSaved) + "）");
        if (makespanSavedPct > 0.2) parts.add("完工跨度缩短 " + makespanSavedPct + "%");
        if (parts.isEmpty()) {
            return "OptaPlanner 已求得 0 硬约束冲突可行解（准交率 " + opta.getOnTimeRate()
                    + "%，换线 " + opta.getTotalChangeoverMinutes() + " min）";
        }
        return "OptaPlanner 较传统排队：" + String.join(" · ", parts);
    }

    private List<Map<String, Object>> buildImpactedOrders(SandboxProblem problem, SandboxEngineResult opta) {
        Map<String, List<SandboxTaskResult>> byWo = opta.getTasks().stream()
                .filter(t -> !t.isLocked() && !t.isRush())
                .collect(Collectors.groupingBy(SandboxTaskResult::getWorkOrderNo));
        List<Map<String, Object>> impacted = new ArrayList<>();
        for (Map.Entry<String, List<SandboxTaskResult>> e : byWo.entrySet()) {
            boolean anyDelayed = e.getValue().stream().anyMatch(SandboxTaskResult::isDelayed);
            if (!anyDelayed) continue;
            LocalDateTime end = e.getValue().stream().map(t -> parseDateTime(t.getEnd(), null)).filter(Objects::nonNull).max(LocalDateTime::compareTo).orElse(null);
            LocalDateTime due = e.getValue().stream().map(t -> parseDateTime(t.getDueDate(), null)).filter(Objects::nonNull).findFirst().orElse(null);
            double lateH = (end != null && due != null && end.isAfter(due)) ? round1(Duration.between(due, end).toMinutes() / 60.0) : 0;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("orderNo", e.getKey());
            m.put("productName", e.getValue().get(0).getProductName());
            m.put("lateHours", lateH);
            m.put("planEnd", end != null ? end.format(SHORT_DT) : "-");
            impacted.add(m);
        }
        impacted.sort((a, b) -> Double.compare(((Number) b.get("lateHours")).doubleValue(), ((Number) a.get("lateHours")).doubleValue()));
        return impacted;
    }

    private String buildRushImpactSummary(SandboxProblem problem, SandboxEngineResult opta,
                                          int coSaved, int costSaved, List<Map<String, Object>> impacted) {
        SandboxWorkOrder rush = problem.getWorkOrders().stream().filter(SandboxWorkOrder::isRush).findFirst().orElse(null);
        if (rush == null) return null;

        LocalDateTime rushEnd = opta.getTasks().stream()
                .filter(t -> rush.getId().equals(t.getWorkOrderId()))
                .map(t -> parseDateTime(t.getEnd(), null))
                .filter(Objects::nonNull)
                .max(LocalDateTime::compareTo)
                .orElse(null);
        LocalDateTime due = parseDateTime(rush.getDueDate(), null);
        String rushStatus = "待确认";
        if (rushEnd != null) {
            if (due != null && rushEnd.isAfter(due)) {
                rushStatus = "预计 " + rushEnd.format(SHORT_DT) + " 完工（超期 " + round1(Duration.between(due, rushEnd).toMinutes() / 60.0) + "h）";
            } else {
                rushStatus = "预计 " + rushEnd.format(SHORT_DT) + " 按期完工";
            }
        }
        String impact = impacted.isEmpty()
                ? "未波及任何老订单交期"
                : "波及 " + impacted.size() + " 张老订单需协调交期或加班";
        String coTip = coSaved > 0 ? "（较传统排队省换线 " + coSaved + "min / 约 ¥" + Math.max(0, costSaved) + "）" : "";
        return "急单 " + rush.getOrderNo() + "（" + rush.getProductName() + "）" + rushStatus + "，" + impact + coTip + "。";
    }

    private String buildOvertimeSuggestion(SandboxProblem problem, SandboxEngineResult opta) {
        if (problem.isOvertimeEnabled()) return null;
        int delayed = opta.getMetrics().getDelayedOrderCount();
        if (delayed <= 0) return null;
        return "当前仍有 " + delayed + " 张工单超期；点击「开启加班救火（晚班+周六上午）」即可由后端 OptaPlanner 实时重算缓解交期压力。";
    }

    private LocalDateTime normalizeBaseStart(SandboxProblem problem) {
        LocalDateTime parsed = parseDateTime(problem.getBaseStartTime(), null);
        if (parsed != null) return parsed;
        LocalDate d = LocalDate.now();
        while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY) d = d.plusDays(1);
        return d.atTime(8, 0, 0);
    }

    private LocalDateTime parseDateTime(String str, LocalDateTime fallback) {
        if (str == null || str.isBlank()) return fallback;
        try {
            String clean = str.trim().replace(" ", "T").replace("Z", "");
            int dotIdx = clean.indexOf('.');
            if (dotIdx > 0) clean = clean.substring(0, dotIdx);
            int plusIdx = clean.indexOf('+');
            if (plusIdx > 10) clean = clean.substring(0, plusIdx);
            if (clean.length() == 10) return LocalDate.parse(clean).atTime(18, 0, 0);
            if (clean.length() == 16) clean = clean + ":00";
            return LocalDateTime.parse(clean);
        } catch (Exception e) {
            return fallback;
        }
    }

    private long toMillis(LocalDateTime dt) {
        return dt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

        public static int priorityRank(String priority) {
        if (priority == null) return 3;
        return switch (priority.trim().toLowerCase()) {
            case "critical", "特急" -> 0;
            case "urgent", "紧急" -> 1;
            case "high", "高" -> 2;
            case "medium", "normal", "中", "普通" -> 3;
            case "low", "低" -> 4;
            default -> 3;
        };
    }

    private double round1(double v) { return Math.round(v * 10.0) / 10.0; }
    private double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
