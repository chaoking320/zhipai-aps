package com.zhipai.aps.constraints;

import com.zhipai.aps.model.ApsCalendar;
import com.zhipai.aps.model.ApsCalendarException;
import com.zhipai.aps.domain.PlannedOperation;
import com.zhipai.aps.domain.ScheduleContext;
import org.optaplanner.core.api.score.buildin.hardsoft.HardSoftScore;
import org.optaplanner.core.api.score.stream.Constraint;
import org.optaplanner.core.api.score.stream.ConstraintFactory;
import org.optaplanner.core.api.score.stream.ConstraintProvider;
import org.optaplanner.core.api.score.stream.Joiners;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 排程约束提供者（工业级 6 硬约束 + 4 软约束）
 *
 * 硬约束（不可违反）：
 *   1. 资源有效性：工序只能分配给其可选资源列表内的设备
 *   2. 资源互斥：同一设备上任意两道工序时间不能重叠
 *   3. 工序顺序：同一工单内后道工序不能早于前道工序结束
 *   4. 工时日历：工序必须在设备日历的工作时段内执行（含例外日期与多班次）
 *   5. 技能匹配：工序要求的技能必须被所分配设备具备
 *   6. 物料齐套：工单所需 BOM 子件库存充足才能排产
 *
 * 软约束（尽量优化）：
 *   1. 交期拖期惩罚（按工单优先级加权）：每超期 1 分钟扣分，特急/紧急工单加倍惩罚
 *   2. 总工期与高优工单尽早完工：按优先级加权最小化完工时间（Makespan）
 *   3. 首选设备偏好：优先使用 is_primary=1 的主设备
 *   4. 换线时间最小化：最小化同机台品类切换造成的物理换线损耗
 */
public class ScheduleConstraintProvider implements ConstraintProvider {

    @Override
    public Constraint[] defineConstraints(ConstraintFactory factory) {
        return new Constraint[]{
                // ====== 硬约束 ======
                resourceNotValid(factory),
                resourceConflict(factory),
                operationSequence(factory),
                workHoursConstraint(factory),
                skillMatchConstraint(factory),
                materialAvailabilityConstraint(factory),
                // ====== 软约束 ======
                dueDateDelay(factory),
                makespanMinimize(factory),
                preferredResource(factory),
                changeoverMinimize(factory)
        };
    }

    /** 硬约束 1：工序只能分配给其可选资源 */
    Constraint resourceNotValid(ConstraintFactory factory) {
        return factory.forEach(PlannedOperation.class)
                .filter(op -> !op.isResourceValid())
                .penalize(HardSoftScore.ONE_HARD, op -> 100)
                .asConstraint("Resource not in available list");
    }

    /** 硬约束 2：同一设备上两道工序时间不能重叠 */
    Constraint resourceConflict(ConstraintFactory factory) {
        return factory.forEachUniquePair(PlannedOperation.class,
                        Joiners.equal(PlannedOperation::getResourceId))
                .filter((op1, op2) -> {
                    if (op1.getStartMillis() == null || op2.getStartMillis() == null) return false;
                    if (op1.getEndMillis() == null || op2.getEndMillis() == null) return false;
                    return op1.getStartMillis() < op2.getEndMillis()
                            && op2.getStartMillis() < op1.getEndMillis();
                })
                .penalize(HardSoftScore.ONE_HARD, (op1, op2) -> {
                    long overlapStart = Math.max(op1.getStartMillis(), op2.getStartMillis());
                    long overlapEnd = Math.min(op1.getEndMillis(), op2.getEndMillis());
                    return (int) Math.min(Math.max(1, (overlapEnd - overlapStart) / 60000), 10000);
                })
                .asConstraint("Resource time conflict");
    }

    /** 硬约束 3：同一工单内，后序工序不能在前序工序完成前开始 */
    Constraint operationSequence(ConstraintFactory factory) {
        return factory.forEachUniquePair(PlannedOperation.class,
                        Joiners.equal(PlannedOperation::getWorkOrderId))
                .filter((op1, op2) -> {
                    if (op1.getStartMillis() == null || op2.getStartMillis() == null) return false;
                    if (op1.getEndMillis() == null || op2.getEndMillis() == null) return false;
                    PlannedOperation earlier = op1.getSeq() < op2.getSeq() ? op1 : op2;
                    PlannedOperation later = op1.getSeq() < op2.getSeq() ? op2 : op1;
                    return earlier.getEndMillis() > later.getStartMillis();
                })
                .penalize(HardSoftScore.ONE_HARD, (op1, op2) -> {
                    PlannedOperation earlier = op1.getSeq() < op2.getSeq() ? op1 : op2;
                    PlannedOperation later = op1.getSeq() < op2.getSeq() ? op2 : op1;
                    long violation = (earlier.getEndMillis() - later.getStartMillis()) / 60000;
                    return (int) Math.min(Math.max(1, violation), 10000);
                })
                .asConstraint("Operation sequence violation");
    }

    /**
     * 硬约束 4：工时日历约束（支持设备专属日历）
     * 注意：任务结束时刻恰好落在班次下班边界（如 12:00 或 17:00）属于合法边界，检查 endTime.minusMinutes(1)
     */
    Constraint workHoursConstraint(ConstraintFactory factory) {
        return factory.forEach(PlannedOperation.class)
                .join(ScheduleContext.class)
                .filter((op, ctx) -> {
                    if (op.getStartMillis() == null || op.getEndMillis() == null) return false;
                    if (ctx.getCalendarService() == null) return false;
                    ApsCalendar cal = ctx.getCalendarForResource(op.getResourceId());
                    if (cal == null) return false;
                    List<ApsCalendarException> exs = ctx.getExceptionsForResource(op.getResourceId());

                    LocalDateTime start = op.getStartTime();
                    LocalDateTime endCheck = op.getEndTime().isAfter(start)
                            ? op.getEndTime().minusMinutes(1)
                            : start;
                    return !ctx.getCalendarService().isWorkingTime(cal, exs, start)
                            || !ctx.getCalendarService().isWorkingTime(cal, exs, endCheck);
                })
                .penalize(HardSoftScore.ONE_HARD, (op, ctx) -> 50)
                .asConstraint("Outside work hours");
    }

    /** 硬约束 5：技能匹配约束 */
    Constraint skillMatchConstraint(ConstraintFactory factory) {
        return factory.forEach(PlannedOperation.class)
                .filter(op -> op.getRequiredSkillId() != null && op.getResourceId() != null)
                .join(ScheduleContext.class)
                .filter((op, ctx) -> {
                    Map<Long, Set<Long>> map = ctx.getResourceSkillsMap();
                    if (map == null) return false;
                    Set<Long> skills = map.get(op.getResourceId());
                    return skills == null || !skills.contains(op.getRequiredSkillId());
                })
                .penalize(HardSoftScore.ONE_HARD, (op, ctx) -> 100)
                .asConstraint("Skill mismatch");
    }

    /** 硬约束 6：物料齐套约束 */
    Constraint materialAvailabilityConstraint(ConstraintFactory factory) {
        return factory.forEach(PlannedOperation.class)
                .join(ScheduleContext.class)
                .filter((op, ctx) -> {
                    Map<Long, Boolean> map = ctx.getMaterialAvailableMap();
                    if (map == null) return false;
                    Boolean available = map.get(op.getWorkOrderId());
                    return available != null && !available;
                })
                .penalize(HardSoftScore.ONE_HARD, (op, ctx) -> 200)
                .asConstraint("Material shortage");
    }

    // ==================== 软约束 ====================

    /** 软约束 1：交期拖期惩罚（高优先级工单超期惩罚倍增） */
    Constraint dueDateDelay(ConstraintFactory factory) {
        return factory.forEach(PlannedOperation.class)
                .filter(PlannedOperation::isDelayed)
                .penalize(HardSoftScore.ONE_SOFT, op -> {
                    long delayMin = op.getDelayMinutes();
                    int prioWeight = op.getPriorityWeight() != null ? op.getPriorityWeight() : 3;
                    int multiplier = Math.max(1, 6 - prioWeight); // critical=6x, urgent=5x, high=4x, normal=3x, low=2x
                    return (int) Math.min(delayMin * multiplier * 10L, 500_000L);
                })
                .asConstraint("Due date delay");
    }

    /** 软约束 2：总工期与高优工单尽早完工（Makespan + 优先级加权完工时间） */
    Constraint makespanMinimize(ConstraintFactory factory) {
        return factory.forEach(PlannedOperation.class)
                .filter(op -> op.getEndMillis() != null)
                .join(ScheduleContext.class)
                .penalize(HardSoftScore.ONE_SOFT, (op, ctx) -> {
                    long minutesFromStart = Math.max(0L, (op.getEndMillis() - ctx.getScheduleStartMillis()) / 60000);
                    int prioWeight = op.getPriorityWeight() != null ? op.getPriorityWeight() : 3;
                    int weight = Math.max(1, 5 - prioWeight); // 越紧急的工单越倾向于排在前面
                    return (int) Math.min((minutesFromStart * weight) / 5, 50_000L);
                })
                .asConstraint("Minimize weighted makespan");
    }

    /** 软约束 3：优先使用首选设备 */
    Constraint preferredResource(ConstraintFactory factory) {
        return factory.forEach(PlannedOperation.class)
                .filter(op -> op.getPreferredResourceId() != null && !op.isUsingPreferred())
                .penalize(HardSoftScore.ofSoft(50))
                .asConstraint("Not using preferred resource");
    }

    /** 软约束 4：换线时间最小化（鼓励同品类工序在同设备连续成批生产） */
    Constraint changeoverMinimize(ConstraintFactory factory) {
        return factory.forEach(PlannedOperation.class)
                .filter(op -> op.getChangeoverMinutes() != null && op.getChangeoverMinutes() > 0)
                .penalize(HardSoftScore.ONE_SOFT, op -> Math.min(op.getChangeoverMinutes() * 5, 10_000))
                .asConstraint("Minimize changeover time");
    }
}
