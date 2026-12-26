package com.zhipai.aps.domain;

import com.zhipai.aps.constraints.TimingVariableListener;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.optaplanner.core.api.domain.entity.PlanningEntity;
import org.optaplanner.core.api.domain.lookup.PlanningId;
import org.optaplanner.core.api.domain.variable.CustomShadowVariable;
import org.optaplanner.core.api.domain.variable.PlanningVariable;
import org.optaplanner.core.api.domain.variable.PlanningVariableReference;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 排程工序（OptaPlanner PlanningEntity）
 *
 * 双决策变量模型：
 * 1. resourceId — 分配给哪台设备（机器分配问题 Machine Assignment）
 * 2. sequenceOrder — 在排程队列中的优先次序槽位（同机台工序排序问题 Job Sequencing）
 *
 * 影子变量 startMillis / endMillis 由 TimingVariableListener 自动重算（含换线时间、缓冲时间与班次日历）
 */
@Data
@NoArgsConstructor
@PlanningEntity
public class PlannedOperation {

    @PlanningId
    private Long id;

    private Long workOrderId;
    private String workOrderNo;
    private Integer seq;
    private String name;

    /** 工序总时长（分钟）= (准备时间 + 单件时间 × 数量) × 60 */
    private long durationMinutes;

    /** 工单交期（epoch 毫秒），null 表示无交期约束 */
    private Long dueDateMillis;

    /** 工单语义优先级权重（0=critical, 1=urgent, 2=high, 3=normal, 4=low） */
    private Integer priorityWeight = 3;

    /** 该工序可选的资源 ID 列表（来自 aps_operation_resource） */
    private List<Long> availableResourceIds;

    /** 该工序的首选资源 ID（is_primary=1 的那个），可能为 null */
    private Long preferredResourceId;

    /** 该工序要求的技能 ID（来自 aps_operation.required_skill_id），null 表示无要求 */
    private Long requiredSkillId;

    /** 产品工艺类别（来自 aps_operation.category），用于计算换线时间 */
    private String category;

    /** 最早可开工时间（epoch 毫秒，用于采购在途物料齐套卡点；null 表示无限制） */
    private Long earliestStartMillis;

    // ====== OptaPlanner 规划变量 ======

    /** 分配的资源 ID（决策变量 1：设备分配） */
    @PlanningVariable(valueRangeProviderRefs = {"resourceRange"})
    private Long resourceId;

    /** 排程队列次序槽位（决策变量 2：工序先后次序，越小越先排） */
    @PlanningVariable(valueRangeProviderRefs = {"sequenceRange"})
    private Integer sequenceOrder;

    // ====== 影子变量：由 TimingVariableListener 自动更新 ======

    /** 计划开始时间（epoch 毫秒） */
    @CustomShadowVariable(
            variableListenerClass = TimingVariableListener.class,
            sources = {
                    @PlanningVariableReference(variableName = "resourceId"),
                    @PlanningVariableReference(variableName = "sequenceOrder")
            })
    private Long startMillis;

    /** 计划结束时间（epoch 毫秒） */
    @CustomShadowVariable(
            variableListenerRef = @PlanningVariableReference(variableName = "startMillis"))
    private Long endMillis;

    /** 实际发生的物理换线时间（分钟，由 computeTiming 动态填入） */
    private Integer changeoverMinutes = 0;

    // ====== 辅助方法 ======

    public LocalDateTime getStartTime() {
        return startMillis != null
                ? LocalDateTime.ofInstant(Instant.ofEpochMilli(startMillis), ZoneId.systemDefault())
                : null;
    }

    public LocalDateTime getEndTime() {
        return endMillis != null
                ? LocalDateTime.ofInstant(Instant.ofEpochMilli(endMillis), ZoneId.systemDefault())
                : null;
    }

    public boolean isDelayed() {
        return dueDateMillis != null && endMillis != null && endMillis > dueDateMillis;
    }

    public long getDelayMinutes() {
        if (!isDelayed()) return 0;
        return (endMillis - dueDateMillis) / 60000;
    }

    public boolean isResourceValid() {
        return resourceId != null && availableResourceIds != null && availableResourceIds.contains(resourceId);
    }

    public boolean isUsingPreferred() {
        return preferredResourceId != null && preferredResourceId.equals(resourceId);
    }
}
