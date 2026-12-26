package com.zhipai.aps.domain;

import com.zhipai.aps.model.ApsCalendar;
import com.zhipai.aps.model.ApsCalendarException;
import com.zhipai.aps.service.ApsCalendarService;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 排程求解上下文（OptaPlanner @ProblemFactProperty）
 * 供 ConstraintProvider 通过 .join(ScheduleContext.class) 安全访问日历、技能矩阵、物料齐套与基准时间
 */
@Data
@NoArgsConstructor
public class ScheduleContext {

    private long scheduleStartMillis;
    private Map<Long, Set<Long>> resourceSkillsMap;
    private Map<Long, Boolean> materialAvailableMap;

    private transient ApsCalendarService calendarService;
    private transient ApsCalendar defaultCalendar;
    private transient List<ApsCalendarException> defaultExceptions;
    private transient Map<Long, ApsCalendar> resourceCalendarMap;
    private transient Map<Long, List<ApsCalendarException>> resourceExceptionsMap;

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
