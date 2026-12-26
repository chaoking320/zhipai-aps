package com.zhipai.aps.domain;

import com.zhipai.aps.model.ApsCalendar;
import com.zhipai.aps.model.ApsCalendarException;
import com.zhipai.aps.service.ApsCalendarService;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.optaplanner.core.api.domain.solution.PlanningEntityCollectionProperty;
import org.optaplanner.core.api.domain.solution.PlanningScore;
import org.optaplanner.core.api.domain.solution.PlanningSolution;
import org.optaplanner.core.api.domain.solution.ProblemFactCollectionProperty;
import org.optaplanner.core.api.domain.solution.ProblemFactProperty;
import org.optaplanner.core.api.domain.valuerange.ValueRangeProvider;
import org.optaplanner.core.api.score.buildin.hardsoft.HardSoftScore;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * 排程方案（OptaPlanner PlanningSolution）
 */
@Data
@NoArgsConstructor
@PlanningSolution
public class SchedulePlan {

    /** 所有可选资源 ID（供 OptaPlanner 分配 resourceId） */
    @ValueRangeProvider(id = "resourceRange")
    @ProblemFactCollectionProperty
    private List<Long> resourceIds;

    /** 工序排程优先次序槽位（供 OptaPlanner 调整同机台工序先后顺序） */
    @ValueRangeProvider(id = "sequenceRange")
    @ProblemFactCollectionProperty
    private List<Integer> sequenceOrders;

    /** 所有待排工序（PlanningEntity 集合） */
    @PlanningEntityCollectionProperty
    private List<PlannedOperation> operations;

    /** 排程基准开始时间（epoch 毫秒） */
    private long scheduleStartMillis;

    /** 资源已有在制品占用的最早空闲时间: resourceId → epoch 毫秒 */
    private Map<Long, Long> resourceInitialFreeMillis;

    /** 工序间缓冲时间（分钟） */
    private int bufferMinutes = 0;

    /** 是否启用物理换线时间计算 */
    private boolean considerChangeover = true;

    /** 技能矩阵：resourceId → 该设备拥有的 skillId 集合 */
    private Map<Long, Set<Long>> resourceSkillsMap;

    /** 换线时间矩阵："resourceId:fromCat->toCat" → 换线分钟数 */
    private Map<String, Integer> changeoverMinutesMap;

    /** 物料齐套性：workOrderId → true(齐套)/false(缺料) */
    private Map<Long, Boolean> materialAvailableMap;

    /** 日历服务引用（用于工时感知计算，transient 不参与序列化） */
    private transient ApsCalendarService calendarService;

    /** 默认日历缓存 */
    private transient ApsCalendar defaultCalendar;

    /** 默认日历的例外日期缓存 */
    private transient List<ApsCalendarException> defaultExceptions;

    /** 资源专属日历缓存：resourceId → ApsCalendar */
    private transient Map<Long, ApsCalendar> resourceCalendarMap;

    /** 资源专属日历例外缓存：resourceId → List<ApsCalendarException> */
    private transient Map<Long, List<ApsCalendarException>> resourceExceptionsMap;

    /** 排程求解上下文（供 ConstraintStream join 使用） */
    @ProblemFactProperty
    private ScheduleContext context;

    /** OptaPlanner 评分 */
    @PlanningScore
    private HardSoftScore score;

    /**
     * 基于拓扑就绪队列（Topological Ready Queue）计算所有工序的开始与结束时间：
     * 1. 严格保证同一工单内 seq(i) -> seq(i+1) 的先后依赖与工序间 bufferMinutes
     * 2. 允许不同工单之间根据 (sequenceOrder, priorityWeight, dueDateMillis) 抢占同机台优先排产权
     * 3. 将品类切换产生的物理换线时间（changeoverMinutes）与班次日历直接计入计划起止时间
     */
    public void computeTiming() {
        if (operations == null || operations.isEmpty()) return;

        Map<Long, Long> resourceFreeAt = new HashMap<>();
        if (resourceInitialFreeMillis != null) {
            resourceFreeAt.putAll(resourceInitialFreeMillis);
        }
        Map<Long, String> resourceLastCategory = new HashMap<>();

        // 按工单分组并按 seq 升序排列
        Map<Long, List<PlannedOperation>> byWorkOrder = new HashMap<>();
        for (PlannedOperation op : operations) {
            if (op.getResourceId() == null) {
                op.setStartMillis(null);
                op.setEndMillis(null);
                op.setChangeoverMinutes(0);
                continue;
            }
            byWorkOrder.computeIfAbsent(op.getWorkOrderId(), k -> new ArrayList<>()).add(op);
        }
        for (List<PlannedOperation> woOps : byWorkOrder.values()) {
            woOps.sort(Comparator.comparingInt(o -> o.getSeq() != null ? o.getSeq() : 0));
        }

        // 记录每个工单当前待排的工序下标与上一道工序结束时间
        Map<Long, Integer> nextOpIndex = new HashMap<>();
        Map<Long, Long> woPrevEndMillis = new HashMap<>();

        // 优先队列：按 (sequenceOrder, priorityWeight, dueDateMillis, workOrderId, seq) 决定哪道就绪工序先上机
        PriorityQueue<PlannedOperation> readyQueue = new PriorityQueue<>((a, b) -> {
            int sa = a.getSequenceOrder() != null ? a.getSequenceOrder() : 999;
            int sb = b.getSequenceOrder() != null ? b.getSequenceOrder() : 999;
            if (sa != sb) return Integer.compare(sa, sb);

            int pa = a.getPriorityWeight() != null ? a.getPriorityWeight() : 3;
            int pb = b.getPriorityWeight() != null ? b.getPriorityWeight() : 3;
            if (pa != pb) return Integer.compare(pa, pb);

            long da = a.getDueDateMillis() != null ? a.getDueDateMillis() : Long.MAX_VALUE;
            long db = b.getDueDateMillis() != null ? b.getDueDateMillis() : Long.MAX_VALUE;
            if (da != db) return Long.compare(da, db);

            int wCmp = Long.compare(
                    a.getWorkOrderId() != null ? a.getWorkOrderId() : 0L,
                    b.getWorkOrderId() != null ? b.getWorkOrderId() : 0L);
            if (wCmp != 0) return wCmp;

            return Integer.compare(a.getSeq() != null ? a.getSeq() : 0, b.getSeq() != null ? b.getSeq() : 0);
        });

        for (Map.Entry<Long, List<PlannedOperation>> entry : byWorkOrder.entrySet()) {
            List<PlannedOperation> woOps = entry.getValue();
            if (!woOps.isEmpty()) {
                nextOpIndex.put(entry.getKey(), 0);
                readyQueue.offer(woOps.get(0));
            }
        }

        long bufferMs = Math.max(0L, bufferMinutes) * 60_000L;

        while (!readyQueue.isEmpty()) {
            PlannedOperation op = readyQueue.poll();
            Long woId = op.getWorkOrderId();
            Long rid = op.getResourceId();

            long resFree = resourceFreeAt.getOrDefault(rid, scheduleStartMillis);
            Long prevEnd = woPrevEndMillis.get(woId);
            long earliestWoStart = (prevEnd != null) ? (prevEnd + bufferMs) : scheduleStartMillis;
            long releaseMillis = op.getEarliestStartMillis() != null ? op.getEarliestStartMillis() : scheduleStartMillis;
            long candidateStartMillis = Math.max(Math.max(Math.max(resFree, earliestWoStart), releaseMillis), scheduleStartMillis);

            // 计算同机台相邻工序的物理换线时间
            int coMin = 0;
            String prevCat = resourceLastCategory.get(rid);
            if (considerChangeover && prevCat != null && op.getCategory() != null && !prevCat.equals(op.getCategory())) {
                coMin = lookupChangeoverMinutes(rid, prevCat, op.getCategory());
            }
            op.setChangeoverMinutes(coMin);
            long totalDurationMinutes = Math.max(1L, op.getDurationMinutes() + coMin);

            long actualStartMillis;
            long actualEndMillis;

            if (calendarService != null && defaultCalendar != null) {
                ApsCalendar cal = getCalendarForResource(rid);
                List<ApsCalendarException> exs = getExceptionsForResource(rid);

                LocalDateTime startLdt = LocalDateTime.ofInstant(
                        Instant.ofEpochMilli(candidateStartMillis), ZoneId.systemDefault());
                LocalDateTime alignedStart = calendarService.alignToWorkingTime(cal, exs, startLdt);
                LocalDateTime endLdt = calendarService.calculateEndTime(cal, exs, alignedStart, totalDurationMinutes);

                actualStartMillis = alignedStart.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                actualEndMillis = endLdt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            } else {
                actualStartMillis = candidateStartMillis;
                actualEndMillis = candidateStartMillis + totalDurationMinutes * 60_000L;
            }

            op.setStartMillis(actualStartMillis);
            op.setEndMillis(actualEndMillis);

            resourceFreeAt.put(rid, actualEndMillis);
            if (op.getCategory() != null) {
                resourceLastCategory.put(rid, op.getCategory());
            }
            woPrevEndMillis.put(woId, actualEndMillis);

            // 推进该工单的下一道工序进入就绪队列
            List<PlannedOperation> woOps = byWorkOrder.get(woId);
            int nextIdx = nextOpIndex.getOrDefault(woId, 0) + 1;
            if (woOps != null && nextIdx < woOps.size()) {
                nextOpIndex.put(woId, nextIdx);
                readyQueue.offer(woOps.get(nextIdx));
            }
        }
    }

    private int lookupChangeoverMinutes(Long resourceId, String fromCat, String toCat) {
        if (changeoverMinutesMap == null || fromCat == null || toCat == null || fromCat.equals(toCat)) {
            return 0;
        }
        Integer specific = changeoverMinutesMap.get(resourceId + ":" + fromCat + "->" + toCat);
        if (specific != null) return specific;
        Integer global = changeoverMinutesMap.get("0:" + fromCat + "->" + toCat);
        return global != null ? global : 0;
    }

    public ApsCalendar getCalendarForResource(Long resourceId) {
        if (resourceCalendarMap != null && resourceCalendarMap.containsKey(resourceId)) {
            return resourceCalendarMap.get(resourceId);
        }
        return defaultCalendar;
    }

    public List<ApsCalendarException> getExceptionsForResource(Long resourceId) {
        if (resourceExceptionsMap != null && resourceExceptionsMap.containsKey(resourceId)) {
            return resourceExceptionsMap.get(resourceId);
        }
        return defaultExceptions != null ? defaultExceptions : Collections.emptyList();
    }
}
