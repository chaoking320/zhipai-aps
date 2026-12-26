package com.zhipai.aps.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 智排 APS 在线无状态沙盘 DTO。
 * 注意：JacksonConfig 全局将 Long 序列化为 String，因此所有 ID 均使用 String，
 * 数值型指标与时长使用 int / double，时间统一使用 ISO LocalDateTime 字符串。
 */
public class SandboxDtos {

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ScenarioMeta {
        private String id;
        private String name;
        private String industry;
        private String badge;
        private String tagline;
        private String description;
        @Builder.Default
        private List<String> highlights = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxResource {
        private String id;
        private String code;
        private String name;
        private String type;
        @Builder.Default
        private List<String> skillIds = new ArrayList<>();
        /** 故障停机开始时间（ISO LocalDateTime 字符串，可为空） */
        private String downtimeStart;
        /** 故障停机持续小时数（0 表示正常运行） */
        @Builder.Default
        private double downtimeHours = 0;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxLockedTask {
        private String id;
        private String workOrderNo;
        private String productName;
        private String name;
        private String resourceId;
        private String resourceName;
        private String start;
        private String end;
        private String category;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxOperation {
        private String id;
        private int seq;
        private String name;
        private int durationMinutes;
        @Builder.Default
        private List<String> availableResourceIds = new ArrayList<>();
        private String preferredResourceId;
        private String requiredSkillId;
        private String category;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxWorkOrder {
        private String id;
        private String orderNo;
        private String productName;
        private int quantity;
        private String priority;
        /** 交期（ISO LocalDateTime 字符串） */
        private String dueDate;
        /** 采购在途物料预计齐套时间（ISO LocalDateTime 字符串，空表示已齐套） */
        private String materialReadyTime;
        /** 卡点物料名称（如 "航空钛合金毛坯 PO-2601"） */
        private String materialName;
        @Builder.Default
        private boolean isRush = false;
        @Builder.Default
        private List<SandboxOperation> operations = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxChangeoverRule {
        /** 资源 ID，为 null 或 "0" 时表示全局通用换线规则 */
        private String resourceId;
        private String fromCategory;
        private String toCategory;
        private int minutes;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxCalendar {
        private String name;
        /** JSON 数组字符串，例如 [{"start":"08:00","end":"12:00"},{"start":"13:00","end":"18:00"}] */
        private String weekdayHours;
        private boolean weekendWork;
        private String weekendHours;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxProblem {
        private String scenarioId;
        private String scenarioName;
        /** 排程基准开始时间（ISO LocalDateTime 字符串） */
        private String baseStartTime;
        @Builder.Default
        private boolean considerChangeover = true;
        @Builder.Default
        private boolean overtimeEnabled = false;
        @Builder.Default
        private int bufferMinutes = 0;
        /** 每小时换线/洗机综合成本（元），用于换算老板能听懂的省钱账本 */
        @Builder.Default
        private double changeoverCostPerHour = 380;
        /** 每张超期工单的违约/加急估算成本（元） */
        @Builder.Default
        private double delayPenaltyPerOrder = 800;
        private SandboxCalendar calendar;
        @Builder.Default
        private List<SandboxResource> resources = new ArrayList<>();
        @Builder.Default
        private List<SandboxLockedTask> lockedTasks = new ArrayList<>();
        @Builder.Default
        private List<SandboxWorkOrder> workOrders = new ArrayList<>();
        @Builder.Default
        private List<SandboxChangeoverRule> changeoverRules = new ArrayList<>();
        private SandboxWorkOrder rushOrderTemplate;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxTaskResult {
        private String id;
        private String workOrderId;
        private String workOrderNo;
        private String productName;
        private String operationId;
        private int seq;
        private String name;
        private String resourceId;
        private String resourceName;
        private String start;
        private String end;
        private double durationHours;
        private int changeoverMinutes;
        private String status;
        private boolean delayed;
        private boolean critical;
        private boolean isRush;
        private boolean locked;
        private String materialReadyTime;
        private String materialName;
        private boolean materialViolation;
        private String priority;
        private String dueDate;
        private String category;
        @Builder.Default
        private List<String> constraintHits = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxLinkResult {
        private String id;
        private String from;
        private String to;
        private String type;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxMetrics {
        private int orderCount;
        private int taskCount;
        private int lockedTaskCount;
        private double makespanHours;
        private double totalDurationHours;
        private int totalChangeoverMinutes;
        private int changeoverCostYuan;
        private int delayedOrderCount;
        private int materialViolationCount;
        private double onTimeRate;
        private double avgUtilization;
        private String bottleneckResourceName;
        private double bottleneckUtilPct;
        private int solveTimeMs;
        private String score;
        private String engineImpl;
        private boolean cacheHit;
        @Builder.Default
        private List<Map<String, Object>> constraintSummary = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxEngineResult {
        private String engine;
        @Builder.Default
        private List<SandboxTaskResult> tasks = new ArrayList<>();
        @Builder.Default
        private List<SandboxLinkResult> links = new ArrayList<>();
        private SandboxMetrics metrics;
        @Builder.Default
        private List<Map<String, Object>> resourceLoad = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxCompareResponse {
        private String baseStartTime;
        private SandboxEngineResult greedy;
        private SandboxEngineResult optaplanner;
        private double makespanSavedPct;
        private int changeoverSavedMinutes;
        private int costSavedYuan;
        private int delayedReduced;
        private int materialViolationsFixed;
        private boolean cacheHit;
        private String headline;
        private String rushImpactSummary;
        private String overtimeSuggestion;
        @Builder.Default
        private List<Map<String, Object>> impactedOrders = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SandboxScenarioBundle {
        private ScenarioMeta meta;
        private SandboxProblem problem;
        private SandboxCompareResponse comparison;
    }
}
