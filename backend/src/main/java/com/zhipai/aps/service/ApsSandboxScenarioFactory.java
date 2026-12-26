package com.zhipai.aps.service;

import com.zhipai.aps.dto.SandboxDtos.*;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 预置 3 套高密度工业场景剧本工厂：
 * - 动态锚定“下一个有效工作日 08:00”（严格避开周六/周日休息日，杜绝全员超期假象）
 * - 每套场景均含 4 个灰色在制品锁定任务（WIP）、2~3 张采购在途卡点工单（PO 齐套时间窗）、
 *   非对称换线矩阵与真实工时成本参数。
 */
@Component
public class ApsSandboxScenarioFactory {

    public static final String SCENARIO_CNC = "cnc-machining";
    public static final String SCENARIO_INJECTION = "injection-molding";
    public static final String SCENARIO_SMT = "smt-electronics";

    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    public List<ScenarioMeta> listMetas() {
        return Arrays.asList(
                metaCnc(),
                metaInjection(),
                metaSmt()
        );
    }

    public ScenarioMeta getMeta(String scenarioId) {
        String id = normalizeId(scenarioId);
        return switch (id) {
            case SCENARIO_INJECTION -> metaInjection();
            case SCENARIO_SMT -> metaSmt();
            default -> metaCnc();
        };
    }

    public SandboxProblem buildProblem(String scenarioId) {
        String id = normalizeId(scenarioId);
        return switch (id) {
            case SCENARIO_INJECTION -> buildInjectionProblem();
            case SCENARIO_SMT -> buildSmtProblem();
            default -> buildCncProblem();
        };
    }

    public String normalizeId(String scenarioId) {
        if (scenarioId == null) return SCENARIO_CNC;
        return switch (scenarioId.trim().toLowerCase()) {
            case SCENARIO_INJECTION, "injection", "molding" -> SCENARIO_INJECTION;
            case SCENARIO_SMT, "smt", "electronics" -> SCENARIO_SMT;
            default -> SCENARIO_CNC;
        };
    }

    /** 始终锚定最近的有效工作日（周一至周五）08:00 */
    private LocalDateTime computeBaseWorkingStart() {
        LocalDate date = LocalDate.now();
        while (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
            date = date.plusDays(1);
        }
        return date.atTime(8, 0, 0);
    }

    private String fmt(LocalDateTime dt) {
        return dt.format(ISO);
    }

    // ==================== 1. 精密机加工厂 · 7 机台 × 17 工单 × 48 工序 + 4 WIP 锁单 ====================

    private ScenarioMeta metaCnc() {
        return ScenarioMeta.builder()
                .id(SCENARIO_CNC)
                .name("精密机加工厂")
                .industry("CNC 车铣磨 + 三坐标质检")
                .badge("旗舰高密度 · 52 任务")
                .tagline("7 台异构机台 × 48 道多工序串联 + 4 在制锁单 + 3 项采购在途卡点")
                .description("还原真实机加车间：含五轴专属技能限制、进行中 WIP 锁定、采购毛坯到货红线、合金换刀换夹具损耗与三坐标质检瓶颈。")
                .highlights(Arrays.asList("在制品 WIP 锁定", "PO 到货齐套卡点", "五轴技能互斥", "合金换刀成本核算"))
                .build();
    }

    private SandboxProblem buildCncProblem() {
        LocalDateTime base = computeBaseWorkingStart();
        SandboxCalendar cal = SandboxCalendar.builder()
                .name("标准单班（周一至周五 08-12 / 13-18）")
                .weekdayHours("[{\"start\":\"08:00\",\"end\":\"12:00\"},{\"start\":\"13:00\",\"end\":\"18:00\"}]")
                .weekendWork(false)
                .weekendHours("[]")
                .build();

        List<SandboxResource> resources = Arrays.asList(
                res("CNC-01", "CNC-01", "五轴加工中心 A", "machine", Arrays.asList("S_CNC", "S_5AXIS")),
                res("CNC-02", "CNC-02", "五轴加工中心 B", "machine", Arrays.asList("S_CNC", "S_5AXIS")),
                res("CNC-03", "CNC-03", "立式加工中心", "machine", Collections.singletonList("S_CNC")),
                res("LATHE-01", "LATHE-01", "数控车床 A", "machine", Collections.singletonList("S_LATHE")),
                res("LATHE-02", "LATHE-02", "数控车床 B", "machine", Collections.singletonList("S_LATHE")),
                res("GRIND-01", "GRIND-01", "精密外圆磨床", "machine", Collections.singletonList("S_GRIND")),
                res("CMM-01", "CMM-01", "三坐标质检仪", "qc", Collections.singletonList("S_CMM"))
        );

        List<SandboxLockedTask> locked = Arrays.asList(
                locked("WIP-1", "WIP-088", "昨日航空壳体(尾数)", "五轴精铣收尾", "CNC-01", "五轴加工中心 A", fmt(base), fmt(base.plusHours(2)), "铝合金"),
                locked("WIP-2", "WIP-089", "昨日液压主轴(在制)", "精车端面", "LATHE-01", "数控车床 A", fmt(base), fmt(base.plusMinutes(90)), "不锈钢"),
                locked("WIP-3", "WIP-090", "昨日齿轮箱体(在制)", "基准外圆磨", "GRIND-01", "精密外圆磨床", fmt(base), fmt(base.plusMinutes(90)), "合金钢"),
                locked("WIP-4", "WIP-091", "昨日精密阀座(待检)", "全尺寸抽检", "CMM-01", "三坐标质检仪", fmt(base), fmt(base.plusMinutes(60)), "不锈钢")
        );

        List<SandboxChangeoverRule> rules = Arrays.asList(
                rule("0", "不锈钢", "铝合金", 45),
                rule("0", "铝合金", "不锈钢", 35),
                rule("0", "钛合金", "不锈钢", 75),
                rule("0", "钛合金", "铝合金", 90),
                rule("0", "不锈钢", "钛合金", 60),
                rule("0", "铝合金", "钛合金", 70),
                rule("0", "合金钢", "铝合金", 50),
                rule("0", "铝合金", "合金钢", 40),
                rule("0", "合金钢", "钛合金", 65),
                rule("0", "钛合金", "合金钢", 60),
                rule("0", "合金钢", "不锈钢", 35),
                rule("0", "不锈钢", "合金钢", 35)
        );

        List<String> lathes = Arrays.asList("LATHE-01", "LATHE-02");
        List<String> cncs = Arrays.asList("CNC-01", "CNC-02", "CNC-03");
        List<String> fiveAxis = Arrays.asList("CNC-01", "CNC-02");
        List<String> grinders = Collections.singletonList("GRIND-01");
        List<String> cmms = Collections.singletonList("CMM-01");

        // 17 工单 × 2~3 工序 = 48 道待排工序 + 4 在制锁单 = 52 任务块
        List<SandboxWorkOrder> orders = Arrays.asList(
                wo("WO-101", "WO-101", "航空铝合金壳体", 40, "urgent", fmt(base.plusDays(1).plusHours(6)), null, null, false,
                        op("OP-101-1", 10, "数控粗车", 120, lathes, "LATHE-01", "S_LATHE", "铝合金"),
                        op("OP-101-2", 20, "五轴精铣", 150, fiveAxis, "CNC-01", "S_5AXIS", "铝合金"),
                        op("OP-101-3", 30, "三坐标终检", 60, cmms, "CMM-01", "S_CMM", "铝合金")),
                wo("WO-102", "WO-102", "钛合金叶轮座", 20, "urgent", fmt(base.plusDays(2).plusHours(8)),
                        fmt(base.plusDays(1).plusHours(5)), "航空钛合金毛坯 PO-2601", false,
                        op("OP-102-1", 10, "棒料车削", 120, lathes, "LATHE-02", "S_LATHE", "钛合金"),
                        op("OP-102-2", 20, "五轴曲面", 180, fiveAxis, "CNC-02", "S_5AXIS", "钛合金"),
                        op("OP-102-3", 30, "精密检测", 60, cmms, "CMM-01", "S_CMM", "钛合金")),
                wo("WO-103", "WO-103", "不锈钢液压阀体", 60, "high", fmt(base.plusDays(1).plusHours(10)), null, null, false,
                        op("OP-103-1", 10, "基准车削", 120, lathes, "LATHE-02", "S_LATHE", "不锈钢"),
                        op("OP-103-2", 20, "腔体铣削", 150, cncs, "CNC-03", "S_CNC", "不锈钢"),
                        op("OP-103-3", 30, "内孔精磨", 90, grinders, "GRIND-01", "S_GRIND", "不锈钢")),
                wo("WO-104", "WO-104", "合金钢齿轮轴", 50, "high", fmt(base.plusDays(2).plusHours(2)), null, null, false,
                        op("OP-104-1", 10, "外圆粗车", 120, lathes, "LATHE-01", "S_LATHE", "合金钢"),
                        op("OP-104-2", 20, "键槽铣削", 120, cncs, "CNC-03", "S_CNC", "合金钢"),
                        op("OP-104-3", 30, "轴颈精磨", 120, grinders, "GRIND-01", "S_GRIND", "合金钢")),
                wo("WO-105", "WO-105", "铝合金散热底板", 120, "normal", fmt(base.plusDays(2).plusHours(10)), null, null, false,
                        op("OP-105-1", 10, "端面铣削", 120, cncs, "CNC-03", "S_CNC", "铝合金"),
                        op("OP-105-2", 20, "精车定位", 90, lathes, "LATHE-02", "S_LATHE", "铝合金"),
                        op("OP-105-3", 30, "三坐标抽检", 45, cmms, "CMM-01", "S_CMM", "铝合金")),
                wo("WO-106", "WO-106", "进口丝杠螺母座", 30, "urgent", fmt(base.plusDays(3).plusHours(6)),
                        fmt(base.plusDays(1).plusHours(7)), "进口高精度丝杠 PO-2605", false,
                        op("OP-106-1", 10, "精车止口", 120, lathes, "LATHE-01", "S_LATHE", "合金钢"),
                        op("OP-106-2", 20, "五轴钻镗", 150, fiveAxis, "CNC-01", "S_5AXIS", "合金钢"),
                        op("OP-106-3", 30, "全检出货", 60, cmms, "CMM-01", "S_CMM", "合金钢")),
                wo("WO-107", "WO-107", "不锈钢传动主轴", 50, "high", fmt(base.plusDays(2).plusHours(9)), null, null, false,
                        op("OP-107-1", 10, "车削台阶", 150, lathes, "LATHE-01", "S_LATHE", "不锈钢"),
                        op("OP-107-2", 20, "铣削花键", 120, cncs, "CNC-02", "S_CNC", "不锈钢"),
                        op("OP-107-3", 30, "外圆精磨", 90, grinders, "GRIND-01", "S_GRIND", "不锈钢")),
                wo("WO-108", "WO-108", "钛合金关节支架", 25, "normal", fmt(base.plusDays(3).plusHours(8)), null, null, false,
                        op("OP-108-1", 10, "粗铣轮廓", 150, cncs, "CNC-02", "S_CNC", "钛合金"),
                        op("OP-108-2", 20, "五轴清角", 150, fiveAxis, "CNC-01", "S_5AXIS", "钛合金"),
                        op("OP-108-3", 30, "轮廓检验", 60, cmms, "CMM-01", "S_CMM", "钛合金")),
                wo("WO-109", "WO-109", "伺服联轴器法兰", 45, "normal", fmt(base.plusDays(3).plusHours(10)),
                        fmt(base.plusDays(2).plusHours(1)), "定制联轴器坯料 PO-2609", false,
                        op("OP-109-1", 10, "精密车削", 120, lathes, "LATHE-02", "S_LATHE", "不锈钢"),
                        op("OP-109-2", 20, "端面铣孔", 90, cncs, "CNC-03", "S_CNC", "不锈钢"),
                        op("OP-109-3", 30, "端面磨削", 90, grinders, "GRIND-01", "S_GRIND", "不锈钢")),
                wo("WO-110", "WO-110", "铝合金导轨滑块", 80, "normal", fmt(base.plusDays(3).plusHours(6)), null, null, false,
                        op("OP-110-1", 10, "CNC铣槽", 120, cncs, "CNC-03", "S_CNC", "铝合金"),
                        op("OP-110-2", 20, "基准精磨", 90, grinders, "GRIND-01", "S_GRIND", "铝合金")),
                wo("WO-111", "WO-111", "合金钢减速箱体", 35, "high", fmt(base.plusDays(3).plusHours(4)), null, null, false,
                        op("OP-111-1", 10, "粗铣箱面", 150, cncs, "CNC-02", "S_CNC", "合金钢"),
                        op("OP-111-2", 20, "五轴镗孔", 150, fiveAxis, "CNC-02", "S_5AXIS", "合金钢"),
                        op("OP-111-3", 30, "同轴度检测", 60, cmms, "CMM-01", "S_CMM", "合金钢")),
                wo("WO-112", "WO-112", "不锈钢密封端盖", 70, "low", fmt(base.plusDays(4).plusHours(8)), null, null, false,
                        op("OP-112-1", 10, "精车止口", 90, lathes, "LATHE-02", "S_LATHE", "不锈钢"),
                        op("OP-112-2", 20, "钻攻孔系", 90, cncs, "CNC-03", "S_CNC", "不锈钢")),
                wo("WO-113", "WO-113", "铝合金激光镜座", 40, "high", fmt(base.plusDays(3).plusHours(10)), null, null, false,
                        op("OP-113-1", 10, "粗铣减重", 90, cncs, "CNC-01", "S_CNC", "铝合金"),
                        op("OP-113-2", 20, "五轴精光", 120, fiveAxis, "CNC-01", "S_5AXIS", "铝合金"),
                        op("OP-113-3", 30, "平面度检测", 45, cmms, "CMM-01", "S_CMM", "铝合金")),
                wo("WO-114", "WO-114", "钛合金医疗骨钉", 150, "high", fmt(base.plusDays(4).plusHours(4)), null, null, false,
                        op("OP-114-1", 10, "走心车削", 120, lathes, "LATHE-01", "S_LATHE", "钛合金"),
                        op("OP-114-2", 20, "五轴开槽", 120, fiveAxis, "CNC-02", "S_5AXIS", "钛合金"),
                        op("OP-114-3", 30, "光学全检", 60, cmms, "CMM-01", "S_CMM", "钛合金")),
                wo("WO-115", "WO-115", "合金钢花键套", 55, "normal", fmt(base.plusDays(4).plusHours(8)), null, null, false,
                        op("OP-115-1", 10, "内孔车削", 120, lathes, "LATHE-02", "S_LATHE", "合金钢"),
                        op("OP-115-2", 20, "外圆精磨", 90, grinders, "GRIND-01", "S_GRIND", "合金钢"),
                        op("OP-115-3", 30, "三坐标检", 45, cmms, "CMM-01", "S_CMM", "合金钢")),
                wo("WO-116", "WO-116", "不锈钢喷嘴座", 65, "normal", fmt(base.plusDays(4).plusHours(10)), null, null, false,
                        op("OP-116-1", 10, "数控车削", 90, lathes, "LATHE-01", "S_LATHE", "不锈钢"),
                        op("OP-116-2", 20, "立式铣槽", 90, cncs, "CNC-03", "S_CNC", "不锈钢")),
                wo("WO-117", "WO-117", "铝合金电池托盘件", 90, "low", fmt(base.plusDays(5).plusHours(8)), null, null, false,
                        op("OP-117-1", 10, "高效铣削", 120, cncs, "CNC-03", "S_CNC", "铝合金"),
                        op("OP-117-2", 20, "基准精磨", 60, grinders, "GRIND-01", "S_GRIND", "铝合金"))
        );

        SandboxWorkOrder rush = wo("WO-RUSH-CNC", "WO-RUSH-CNC", "VIP 航空发动机法兰急单", 18, "critical",
                fmt(base.plusDays(1).plusHours(8)), null, null, true,
                op("OP-RUSH-C1", 10, "精密车削", 90, lathes, "LATHE-01", "S_LATHE", "钛合金"),
                op("OP-RUSH-C2", 20, "五轴精铣", 120, fiveAxis, "CNC-01", "S_5AXIS", "钛合金"),
                op("OP-RUSH-C3", 30, "全尺寸复检", 45, cmms, "CMM-01", "S_CMM", "钛合金"));

        return SandboxProblem.builder()
                .scenarioId(SCENARIO_CNC)
                .scenarioName("精密机加工厂 · 7 机台多工序协同")
                .baseStartTime(fmt(base))
                .considerChangeover(true)
                .overtimeEnabled(false)
                .bufferMinutes(0)
                .changeoverCostPerHour(380)
                .delayPenaltyPerOrder(1200)
                .calendar(cal)
                .resources(resources)
                .lockedTasks(locked)
                .workOrders(orders)
                .changeoverRules(rules)
                .rushOrderTemplate(rush)
                .build();
    }

    // ==================== 2. 注塑模具车间 · 8 产线 × 18 工单 × 36 工序 + 4 WIP 锁单 ====================

    private ScenarioMeta metaInjection() {
        return ScenarioMeta.builder()
                .id(SCENARIO_INJECTION)
                .name("注塑模具车间")
                .industry("换色洗机 + 后道丝印装配")
                .badge("换线省钱最直观 · 40 任务")
                .tagline("6 台注塑机 + 2 条后道线 × 36 工序，黑换白洗机 120 分钟直接换算成钱")
                .description("18 张黑/白/红/透明料工单交错下达，含色粉在途到货卡点与进行中模具锁定。看 OptaPlanner 如何自动同色合批省下真金白银。")
                .highlights(Arrays.asList("非对称洗机矩阵", "换色成本折算¥", "同色自动成批", "后道丝印防拥堵"))
                .build();
    }

    private SandboxProblem buildInjectionProblem() {
        LocalDateTime base = computeBaseWorkingStart();
        SandboxCalendar cal = SandboxCalendar.builder()
                .name("两班连轴（周一至周五 08:00-20:00）")
                .weekdayHours("[{\"start\":\"08:00\",\"end\":\"20:00\"}]")
                .weekendWork(false)
                .weekendHours("[]")
                .build();

        List<SandboxResource> resources = Arrays.asList(
                res("INJ-180", "INJ-180T", "180T 注塑机", "machine", Collections.singletonList("S_INJ")),
                res("INJ-250A", "INJ-250A", "250T 注塑机 A", "machine", Collections.singletonList("S_INJ")),
                res("INJ-250B", "INJ-250B", "250T 注塑机 B", "machine", Collections.singletonList("S_INJ")),
                res("INJ-320A", "INJ-320A", "320T 注塑机 A", "machine", Collections.singletonList("S_INJ")),
                res("INJ-320B", "INJ-320B", "320T 注塑机 B", "machine", Collections.singletonList("S_INJ")),
                res("INJ-450", "INJ-450T", "450T 注塑机", "machine", Collections.singletonList("S_INJ")),
                res("POST-PRINT", "PRINT-01", "去毛刺丝印线", "line", Collections.singletonList("S_PRINT")),
                res("POST-ASM", "ASM-01", "装配包装线", "line", Collections.singletonList("S_ASM"))
        );

        List<SandboxLockedTask> locked = Arrays.asList(
                locked("WIP-I1", "WIP-301", "昨日黑壳电源盒(在制)", "黑色ABS连打", "INJ-180", "180T 注塑机", fmt(base), fmt(base.plusHours(2)), "黑色ABS"),
                locked("WIP-I2", "WIP-302", "昨日透明灯罩(在制)", "透明PC保压", "INJ-320A", "320T 注塑机 A", fmt(base), fmt(base.plusMinutes(90)), "透明PC"),
                locked("WIP-I3", "WIP-303", "昨日白壳面框(在制)", "白色PP收尾", "INJ-250A", "250T 注塑机 A", fmt(base), fmt(base.plusHours(1)), "白色PP"),
                locked("WIP-I4", "WIP-304", "昨日工具手柄(待丝印)", "激光丝印", "POST-PRINT", "去毛刺丝印线", fmt(base), fmt(base.plusMinutes(60)), "红色ABS")
        );

        List<SandboxChangeoverRule> rules = Arrays.asList(
                rule("0", "黑色ABS", "白色PP", 120),
                rule("0", "黑色ABS", "透明PC", 150),
                rule("0", "黑色ABS", "红色ABS", 80),
                rule("0", "红色ABS", "白色PP", 90),
                rule("0", "红色ABS", "透明PC", 120),
                rule("0", "红色ABS", "黑色ABS", 35),
                rule("0", "白色PP", "透明PC", 45),
                rule("0", "白色PP", "红色ABS", 35),
                rule("0", "白色PP", "黑色ABS", 25),
                rule("0", "透明PC", "白色PP", 25),
                rule("0", "透明PC", "红色ABS", 35),
                rule("0", "透明PC", "黑色ABS", 25)
        );

        List<String> allInj = Arrays.asList("INJ-180", "INJ-250A", "INJ-250B", "INJ-320A", "INJ-320B", "INJ-450");
        List<String> bigInj = Arrays.asList("INJ-250A", "INJ-250B", "INJ-320A", "INJ-320B", "INJ-450");
        List<String> smallInj = Arrays.asList("INJ-180", "INJ-250A", "INJ-250B", "INJ-320A");
        List<String> printLine = Collections.singletonList("POST-PRINT");
        List<String> asmLine = Collections.singletonList("POST-ASM");

        List<SandboxWorkOrder> orders = Arrays.asList(
                wo("WO-201", "WO-201", "黑壳路由器面板", 800, "urgent", fmt(base.plusDays(1).plusHours(6)), null, null, false,
                        op("OP-201-1", 10, "黑色ABS注塑", 180, allInj, "INJ-180", "S_INJ", "黑色ABS"),
                        op("OP-201-2", 20, "去毛刺丝印", 90, printLine, "POST-PRINT", "S_PRINT", "黑色ABS")),
                wo("WO-202", "WO-202", "白壳净水器面盖", 600, "urgent", fmt(base.plusDays(1).plusHours(8)), null, null, false,
                        op("OP-202-1", 10, "白色PP注塑", 180, allInj, "INJ-250A", "S_INJ", "白色PP"),
                        op("OP-202-2", 20, "装配包装", 90, asmLine, "POST-ASM", "S_ASM", "白色PP")),
                wo("WO-203", "WO-203", "红壳电动工具手柄", 500, "high", fmt(base.plusDays(1).plusHours(10)), null, null, false,
                        op("OP-203-1", 10, "红色ABS注塑", 150, smallInj, "INJ-250B", "S_INJ", "红色ABS"),
                        op("OP-203-2", 20, "移印LOGO", 60, printLine, "POST-PRINT", "S_PRINT", "红色ABS")),
                wo("WO-204", "WO-204", "透明PC灯罩透镜", 400, "high", fmt(base.plusDays(2).plusHours(4)),
                        fmt(base.plusDays(1).plusHours(2)), "光学级PC粒子 PO-7701", false,
                        op("OP-204-1", 10, "透明PC注塑", 150, bigInj, "INJ-320A", "S_INJ", "透明PC"),
                        op("OP-204-2", 20, "洁净封装", 60, asmLine, "POST-ASM", "S_ASM", "透明PC")),
                wo("WO-205", "WO-205", "白壳空调出风口", 700, "high", fmt(base.plusDays(1).plusHours(11)), null, null, false,
                        op("OP-205-1", 10, "白色PP注塑", 180, allInj, "INJ-320B", "S_INJ", "白色PP"),
                        op("OP-205-2", 20, "叶片组装", 90, asmLine, "POST-ASM", "S_ASM", "白色PP")),
                wo("WO-206", "WO-206", "黑壳仪表边框", 900, "normal", fmt(base.plusDays(2).plusHours(6)), null, null, false,
                        op("OP-206-1", 10, "黑色ABS注塑", 180, bigInj, "INJ-450", "S_INJ", "黑色ABS"),
                        op("OP-206-2", 20, "修边丝印", 60, printLine, "POST-PRINT", "S_PRINT", "黑色ABS")),
                wo("WO-207", "WO-207", "透明PC扫码视窗", 450, "normal", fmt(base.plusDays(2).plusHours(8)), null, null, false,
                        op("OP-207-1", 10, "透明PC注塑", 150, smallInj, "INJ-320A", "S_INJ", "透明PC"),
                        op("OP-207-2", 20, "防刮贴膜", 60, asmLine, "POST-ASM", "S_ASM", "透明PC")),
                wo("WO-208", "WO-208", "红壳消防报警壳", 650, "normal", fmt(base.plusDays(2).plusHours(8)), null, null, false,
                        op("OP-208-1", 10, "红色ABS注塑", 150, allInj, "INJ-250B", "S_INJ", "红色ABS"),
                        op("OP-208-2", 20, "丝印警示语", 60, printLine, "POST-PRINT", "S_PRINT", "红色ABS")),
                wo("WO-209", "WO-209", "黑壳充电桩底壳", 500, "high", fmt(base.plusDays(2).plusHours(10)), null, null, false,
                        op("OP-209-1", 10, "黑色ABS注塑", 210, bigInj, "INJ-450", "S_INJ", "黑色ABS"),
                        op("OP-209-2", 20, "铜螺母压入", 90, asmLine, "POST-ASM", "S_ASM", "黑色ABS")),
                wo("WO-210", "WO-210", "白壳智能插座框", 1000, "normal", fmt(base.plusDays(2).plusHours(11)), null, null, false,
                        op("OP-210-1", 10, "白色PP注塑", 180, smallInj, "INJ-180", "S_INJ", "白色PP"),
                        op("OP-210-2", 20, "外观包装", 60, asmLine, "POST-ASM", "S_ASM", "白色PP")),
                wo("WO-211", "WO-211", "红壳咖啡机水盖", 550, "normal", fmt(base.plusDays(3).plusHours(4)), null, null, false,
                        op("OP-211-1", 10, "红色ABS注塑", 150, smallInj, "INJ-250A", "S_INJ", "红色ABS"),
                        op("OP-211-2", 20, "丝印刻度", 60, printLine, "POST-PRINT", "S_PRINT", "红色ABS")),
                wo("WO-212", "WO-212", "透明PC医疗滴管帽", 1200, "urgent", fmt(base.plusDays(3).plusHours(6)),
                        fmt(base.plusDays(1).plusHours(5)), "医用级PC母粒 PO-7708", false,
                        op("OP-212-1", 10, "透明PC注塑", 150, bigInj, "INJ-320B", "S_INJ", "透明PC"),
                        op("OP-212-2", 20, "无尘封装", 60, asmLine, "POST-ASM", "S_ASM", "透明PC")),
                wo("WO-213", "WO-213", "黑壳车载中控框", 400, "normal", fmt(base.plusDays(3).plusHours(8)), null, null, false,
                        op("OP-213-1", 10, "黑色ABS注塑", 180, bigInj, "INJ-450", "S_INJ", "黑色ABS"),
                        op("OP-213-2", 20, "修毛刺丝印", 60, printLine, "POST-PRINT", "S_PRINT", "黑色ABS")),
                wo("WO-214", "WO-214", "白壳扫地机面盖", 600, "normal", fmt(base.plusDays(3).plusHours(9)), null, null, false,
                        op("OP-214-1", 10, "白色PP注塑", 180, allInj, "INJ-250A", "S_INJ", "白色PP"),
                        op("OP-214-2", 20, "激光打标", 60, printLine, "POST-PRINT", "S_PRINT", "白色PP")),
                wo("WO-215", "WO-215", "红壳电钻尾盖", 750, "low", fmt(base.plusDays(4).plusHours(6)), null, null, false,
                        op("OP-215-1", 10, "红色ABS注塑", 150, smallInj, "INJ-180", "S_INJ", "红色ABS"),
                        op("OP-215-2", 20, "装配质检", 60, asmLine, "POST-ASM", "S_ASM", "红色ABS")),
                wo("WO-216", "WO-216", "黑壳无人机机身", 350, "high", fmt(base.plusDays(3).plusHours(10)), null, null, false,
                        op("OP-216-1", 10, "黑色ABS注塑", 180, bigInj, "INJ-320A", "S_INJ", "黑色ABS"),
                        op("OP-216-2", 20, "去边丝印", 60, printLine, "POST-PRINT", "S_PRINT", "黑色ABS")),
                wo("WO-217", "WO-217", "透明PC光导柱", 900, "normal", fmt(base.plusDays(4).plusHours(8)), null, null, false,
                        op("OP-217-1", 10, "透明PC注塑", 150, allInj, "INJ-320B", "S_INJ", "透明PC"),
                        op("OP-217-2", 20, "全检装盒", 60, asmLine, "POST-ASM", "S_ASM", "透明PC")),
                wo("WO-218", "WO-218", "白壳智能门铃壳", 700, "low", fmt(base.plusDays(4).plusHours(10)), null, null, false,
                        op("OP-218-1", 10, "白色PP注塑", 150, smallInj, "INJ-250B", "S_INJ", "白色PP"),
                        op("OP-218-2", 20, "打包入库", 60, asmLine, "POST-ASM", "S_ASM", "白色PP"))
        );

        SandboxWorkOrder rush = wo("WO-RUSH-INJ", "WO-RUSH-INJ", "新能源车灯壳急单", 350, "critical",
                fmt(base.plusDays(1).plusHours(7)), null, null, true,
                op("OP-RUSH-I1", 10, "透明PC高光注塑", 150, bigInj, "INJ-320A", "S_INJ", "透明PC"),
                op("OP-RUSH-I2", 20, "无尘质检封装", 60, asmLine, "POST-ASM", "S_ASM", "透明PC"));

        return SandboxProblem.builder()
                .scenarioId(SCENARIO_INJECTION)
                .scenarioName("注塑模具车间 · 换色洗机与后道协同")
                .baseStartTime(fmt(base))
                .considerChangeover(true)
                .overtimeEnabled(false)
                .bufferMinutes(0)
                .changeoverCostPerHour(480)
                .delayPenaltyPerOrder(1000)
                .calendar(cal)
                .resources(resources)
                .lockedTasks(locked)
                .workOrders(orders)
                .changeoverRules(rules)
                .rushOrderTemplate(rush)
                .build();
    }

    // ==================== 3. 电子 SMT 贴片组装 · 7 产线 × 16 工单 × 44 工序 + 4 WIP 锁单 ====================

    private ScenarioMeta metaSmt() {
        return ScenarioMeta.builder()
                .id(SCENARIO_SMT)
                .name("电子 SMT 组装")
                .industry("多班次交期 + 芯片齐套")
                .badge("三时段日历 · 48 任务")
                .tagline("7 条产线 × 44 道工序，模拟车规级芯片在途卡点与 BGA/0402 飞达换线")
                .description("覆盖早/午/晚三时段电子厂节拍，含 4 个进行中批次与 2 张缺芯卡点工单，精准平衡三条高速贴片线与回流焊瓶颈。")
                .highlights(Arrays.asList("早午晚三时段", "缺芯防虚排卡点", "3线SMT负载均衡", "飞达转线损耗优化"))
                .build();
    }

    private SandboxProblem buildSmtProblem() {
        LocalDateTime base = computeBaseWorkingStart();
        SandboxCalendar cal = SandboxCalendar.builder()
                .name("电子厂三时段（周一至周五 08-12 / 13-18 / 19-22）")
                .weekdayHours("[{\"start\":\"08:00\",\"end\":\"12:00\"},{\"start\":\"13:00\",\"end\":\"18:00\"},{\"start\":\"19:00\",\"end\":\"22:00\"}]")
                .weekendWork(false)
                .weekendHours("[]")
                .build();

        List<SandboxResource> resources = Arrays.asList(
                res("SMT-A", "SMT-A", "高速贴片线 A", "line", Collections.singletonList("S_SMT")),
                res("SMT-B", "SMT-B", "高速贴片线 B", "line", Collections.singletonList("S_SMT")),
                res("SMT-C", "SMT-C", "精密贴片线 C", "line", Collections.singletonList("S_SMT")),
                res("REFLOW-01", "REFLOW-01", "氮气回流焊线", "line", Collections.singletonList("S_REFLOW")),
                res("DIP-01", "DIP-01", "波峰焊插件线", "line", Collections.singletonList("S_DIP")),
                res("AOI-01", "AOI-01", "3D-AOI 光学检测", "qc", Collections.singletonList("S_AOI")),
                res("ASM-01", "ASM-01", "整机测试包装线", "line", Collections.singletonList("S_ASM"))
        );

        List<SandboxLockedTask> locked = Arrays.asList(
                locked("WIP-S1", "WIP-501", "昨日蓝牙模块(贴装中)", "0402精贴收尾", "SMT-A", "高速贴片线 A", fmt(base), fmt(base.plusMinutes(90)), "0402精贴"),
                locked("WIP-S2", "WIP-502", "昨日电机驱动板(过炉)", "回流焊接", "REFLOW-01", "氮气回流焊线", fmt(base), fmt(base.plusMinutes(60)), "电源板"),
                locked("WIP-S3", "WIP-503", "昨日工业IO板(插件中)", "波峰焊收尾", "DIP-01", "波峰焊插件线", fmt(base), fmt(base.plusMinutes(75)), "电源板"),
                locked("WIP-S4", "WIP-504", "昨日摄像头主板(终检)", "AOI复检", "AOI-01", "3D-AOI 光学检测", fmt(base), fmt(base.plusMinutes(45)), "BGA主控")
        );

        List<SandboxChangeoverRule> rules = Arrays.asList(
                rule("0", "0402精贴", "BGA主控", 60),
                rule("0", "BGA主控", "0402精贴", 55),
                rule("0", "BGA主控", "电源板", 45),
                rule("0", "电源板", "BGA主控", 50),
                rule("0", "0402精贴", "电源板", 75),
                rule("0", "电源板", "0402精贴", 70)
        );

        List<String> smts = Arrays.asList("SMT-A", "SMT-B", "SMT-C");
        List<String> reflow = Collections.singletonList("REFLOW-01");
        List<String> dip = Collections.singletonList("DIP-01");
        List<String> aoi = Collections.singletonList("AOI-01");
        List<String> asm = Collections.singletonList("ASM-01");

        List<SandboxWorkOrder> orders = Arrays.asList(
                wo("WO-301", "WO-301", "工业网关主控板", 500, "urgent", fmt(base.plusDays(1).plusHours(6)), null, null, false,
                        op("OP-301-1", 10, "BGA精贴", 120, smts, "SMT-A", "S_SMT", "BGA主控"),
                        op("OP-301-2", 20, "回流焊接", 60, reflow, "REFLOW-01", "S_REFLOW", "BGA主控"),
                        op("OP-301-3", 30, "AOI光学检", 45, aoi, "AOI-01", "S_AOI", "BGA主控")),
                wo("WO-302", "WO-302", "车规MCU域控板", 300, "urgent", fmt(base.plusDays(2).plusHours(6)),
                        fmt(base.plusDays(1).plusHours(3)), "车规级MCU主控芯片 PO-9910", false,
                        op("OP-302-1", 10, "BGA贴装", 150, smts, "SMT-C", "S_SMT", "BGA主控"),
                        op("OP-302-2", 20, "氮气回流", 60, reflow, "REFLOW-01", "S_REFLOW", "BGA主控"),
                        op("OP-302-3", 30, "功能测试", 90, asm, "ASM-01", "S_ASM", "BGA主控")),
                wo("WO-303", "WO-303", "TWS耳机充电仓板", 1200, "high", fmt(base.plusDays(1).plusHours(10)), null, null, false,
                        op("OP-303-1", 10, "0402超密贴", 150, smts, "SMT-B", "S_SMT", "0402精贴"),
                        op("OP-303-2", 20, "回流焊接", 60, reflow, "REFLOW-01", "S_REFLOW", "0402精贴"),
                        op("OP-303-3", 30, "AOI全检", 45, aoi, "AOI-01", "S_AOI", "0402精贴")),
                wo("WO-304", "WO-304", "48V快充电源板", 800, "high", fmt(base.plusDays(1).plusHours(12)), null, null, false,
                        op("OP-304-1", 10, "电源贴片", 120, smts, "SMT-A", "S_SMT", "电源板"),
                        op("OP-304-2", 20, "波峰焊插件", 90, dip, "DIP-01", "S_DIP", "电源板"),
                        op("OP-304-3", 30, "老化包装", 90, asm, "ASM-01", "S_ASM", "电源板")),
                wo("WO-305", "WO-305", "高速光耦隔离板", 450, "high", fmt(base.plusDays(2).plusHours(10)),
                        fmt(base.plusDays(1).plusHours(6)), "高速光耦器件 PO-9914", false,
                        op("OP-305-1", 10, "精密贴装", 120, smts, "SMT-B", "S_SMT", "电源板"),
                        op("OP-305-2", 20, "波峰焊接", 90, dip, "DIP-01", "S_DIP", "电源板"),
                        op("OP-305-3", 30, "AOI检测", 45, aoi, "AOI-01", "S_AOI", "电源板")),
                wo("WO-306", "WO-306", "智能手表传感板", 1000, "normal", fmt(base.plusDays(2).plusHours(4)), null, null, false,
                        op("OP-306-1", 10, "0402贴片", 150, smts, "SMT-C", "S_SMT", "0402精贴"),
                        op("OP-306-2", 20, "回流焊接", 60, reflow, "REFLOW-01", "S_REFLOW", "0402精贴"),
                        op("OP-306-3", 30, "AOI光学检", 45, aoi, "AOI-01", "S_AOI", "0402精贴")),
                wo("WO-307", "WO-307", "车载毫米波雷达板", 350, "urgent", fmt(base.plusDays(2).plusHours(8)), null, null, false,
                        op("OP-307-1", 10, "BGA精贴", 120, smts, "SMT-A", "S_SMT", "BGA主控"),
                        op("OP-307-2", 20, "回流焊接", 60, reflow, "REFLOW-01", "S_REFLOW", "BGA主控"),
                        op("OP-307-3", 30, "整机校准", 90, asm, "ASM-01", "S_ASM", "BGA主控")),
                wo("WO-308", "WO-308", "PLC模拟量IO板", 400, "normal", fmt(base.plusDays(2).plusHours(12)), null, null, false,
                        op("OP-308-1", 10, "SMT贴片", 120, smts, "SMT-B", "S_SMT", "电源板"),
                        op("OP-308-2", 20, "插件波峰焊", 90, dip, "DIP-01", "S_DIP", "电源板")),
                wo("WO-309", "WO-309", "光模块高速板", 600, "high", fmt(base.plusDays(3).plusHours(6)), null, null, false,
                        op("OP-309-1", 10, "0402精密贴", 120, smts, "SMT-C", "S_SMT", "0402精贴"),
                        op("OP-309-2", 20, "回流焊接", 60, reflow, "REFLOW-01", "S_REFLOW", "0402精贴"),
                        op("OP-309-3", 30, "功能测试", 90, asm, "ASM-01", "S_ASM", "0402精贴")),
                wo("WO-310", "WO-310", "伺服驱动电源板", 450, "low", fmt(base.plusDays(3).plusHours(10)), null, null, false,
                        op("OP-310-1", 10, "SMT贴片", 120, smts, "SMT-A", "S_SMT", "电源板"),
                        op("OP-310-2", 20, "波峰焊插件", 90, dip, "DIP-01", "S_DIP", "电源板")),
                wo("WO-311", "WO-311", "智能家居中控板", 700, "normal", fmt(base.plusDays(3).plusHours(8)), null, null, false,
                        op("OP-311-1", 10, "BGA贴装", 120, smts, "SMT-B", "S_SMT", "BGA主控"),
                        op("OP-311-2", 20, "氮气回流", 60, reflow, "REFLOW-01", "S_REFLOW", "BGA主控"),
                        op("OP-311-3", 30, "AOI光学检", 45, aoi, "AOI-01", "S_AOI", "BGA主控")),
                wo("WO-312", "WO-312", "便携储能BMS板", 550, "high", fmt(base.plusDays(3).plusHours(12)), null, null, false,
                        op("OP-312-1", 10, "电源贴片", 120, smts, "SMT-C", "S_SMT", "电源板"),
                        op("OP-312-2", 20, "波峰焊接", 90, dip, "DIP-01", "S_DIP", "电源板"),
                        op("OP-312-3", 30, "测试老化", 90, asm, "ASM-01", "S_ASM", "电源板")),
                wo("WO-313", "WO-313", "AR眼镜显示驱动板", 400, "high", fmt(base.plusDays(4).plusHours(6)), null, null, false,
                        op("OP-313-1", 10, "0402超密贴", 120, smts, "SMT-A", "S_SMT", "0402精贴"),
                        op("OP-313-2", 20, "回流焊接", 60, reflow, "REFLOW-01", "S_REFLOW", "0402精贴"),
                        op("OP-313-3", 30, "AOI全检", 45, aoi, "AOI-01", "S_AOI", "0402精贴")),
                wo("WO-314", "WO-314", "工业视觉采集卡", 300, "normal", fmt(base.plusDays(4).plusHours(8)), null, null, false,
                        op("OP-314-1", 10, "BGA精贴", 120, smts, "SMT-C", "S_SMT", "BGA主控"),
                        op("OP-314-2", 20, "回流焊接", 60, reflow, "REFLOW-01", "S_REFLOW", "BGA主控"),
                        op("OP-314-3", 30, "整机测试", 90, asm, "ASM-01", "S_ASM", "BGA主控")),
                wo("WO-315", "WO-315", "无人机飞控主板", 500, "normal", fmt(base.plusDays(4).plusHours(10)), null, null, false,
                        op("OP-315-1", 10, "0402精贴", 120, smts, "SMT-B", "S_SMT", "0402精贴"),
                        op("OP-315-2", 20, "回流焊接", 60, reflow, "REFLOW-01", "S_REFLOW", "0402精贴")),
                wo("WO-316", "WO-316", "充电桩通信模块", 600, "low", fmt(base.plusDays(4).plusHours(12)), null, null, false,
                        op("OP-316-1", 10, "电源贴片", 120, smts, "SMT-A", "S_SMT", "电源板"),
                        op("OP-316-2", 20, "波峰焊", 90, dip, "DIP-01", "S_DIP", "电源板"))
        );

        SandboxWorkOrder rush = wo("WO-RUSH-SMT", "WO-RUSH-SMT", "医疗监护仪主板急单", 200, "critical",
                fmt(base.plusDays(1).plusHours(8)), null, null, true,
                op("OP-RUSH-S1", 10, "SMT加急贴片", 90, smts, "SMT-A", "S_SMT", "BGA主控"),
                op("OP-RUSH-S2", 20, "氮气回流", 60, reflow, "REFLOW-01", "S_REFLOW", "BGA主控"),
                op("OP-RUSH-S3", 30, "医疗全检", 60, asm, "ASM-01", "S_ASM", "BGA主控"));

        return SandboxProblem.builder()
                .scenarioId(SCENARIO_SMT)
                .scenarioName("电子 SMT 贴片组装 · 7 产线多班协同")
                .baseStartTime(fmt(base))
                .considerChangeover(true)
                .overtimeEnabled(false)
                .bufferMinutes(0)
                .changeoverCostPerHour(520)
                .delayPenaltyPerOrder(1500)
                .calendar(cal)
                .resources(resources)
                .lockedTasks(locked)
                .workOrders(orders)
                .changeoverRules(rules)
                .rushOrderTemplate(rush)
                .build();
    }

    // ==================== 构造辅助 ====================

    private SandboxResource res(String id, String code, String name, String type, List<String> skills) {
        return SandboxResource.builder()
                .id(id).code(code).name(name).type(type).skillIds(skills).downtimeHours(0)
                .build();
    }

    private SandboxLockedTask locked(String id, String woNo, String prodName, String opName,
                                     String resId, String resName, String start, String end, String category) {
        return SandboxLockedTask.builder()
                .id(id).workOrderNo(woNo).productName(prodName).name(opName)
                .resourceId(resId).resourceName(resName).start(start).end(end).category(category)
                .build();
    }

    private SandboxChangeoverRule rule(String resourceId, String from, String to, int minutes) {
        return SandboxChangeoverRule.builder()
                .resourceId(resourceId).fromCategory(from).toCategory(to).minutes(minutes)
                .build();
    }

    private SandboxOperation op(String id, int seq, String name, int durationMinutes,
                                List<String> availRes, String preferredRes, String skillId, String category) {
        return SandboxOperation.builder()
                .id(id).seq(seq).name(name).durationMinutes(durationMinutes)
                .availableResourceIds(availRes).preferredResourceId(preferredRes)
                .requiredSkillId(skillId).category(category)
                .build();
    }

    private SandboxWorkOrder wo(String id, String orderNo, String productName, int qty,
                                String priority, String dueDate, String materialReadyTime, String materialName,
                                boolean isRush, SandboxOperation... ops) {
        return SandboxWorkOrder.builder()
                .id(id).orderNo(orderNo).productName(productName).quantity(qty)
                .priority(priority).dueDate(dueDate)
                .materialReadyTime(materialReadyTime).materialName(materialName)
                .isRush(isRush)
                .operations(Arrays.asList(ops))
                .build();
    }
}
