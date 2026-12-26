package com.zhipai.aps.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipai.aps.model.ApsCalendar;
import com.zhipai.aps.model.ApsCalendarException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;

/**
 * 纯内存多班次工作日历服务（支持午休跳过、周末停工、例外停机与加班时段）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApsCalendarService {

    private final ObjectMapper objectMapper;

    public boolean isWorkingTime(ApsCalendar calendar, List<ApsCalendarException> exceptions, LocalDateTime time) {
        if (calendar == null || time == null) return true;
        LocalDate date = time.toLocalDate();
        if (exceptions != null) {
            for (ApsCalendarException ex : exceptions) {
                if (ex.getExceptionDate().equals(date)) {
                    if ("holiday".equals(ex.getType())) return false;
                    if ("overtime".equals(ex.getType()) && ex.getHours() != null) {
                        return isWithinHourRanges(ex.getHours(), time.toLocalTime());
                    }
                }
            }
        }
        String dayHours = getDayHours(calendar, date.getDayOfWeek());
        if (dayHours == null || dayHours.equals("[]")) return false;
        return isWithinHourRanges(dayHours, time.toLocalTime());
    }

    public LocalDateTime alignToWorkingTime(ApsCalendar calendar, List<ApsCalendarException> exceptions, LocalDateTime time) {
        if (calendar == null || time == null) return time;
        List<ApsCalendarException> safeEx = exceptions != null ? exceptions : Collections.emptyList();
        if (isWorkingTime(calendar, safeEx, time)) return time;
        LocalDateTime next = nextWorkingTime(calendar, safeEx, time);
        return next != null ? next : time;
    }

    public LocalDateTime calculateEndTime(ApsCalendar calendar, List<ApsCalendarException> exceptions,
                                          LocalDateTime start, long durationMinutes) {
        if (start == null) return null;
        if (calendar == null) return start.plusMinutes(Math.max(0, durationMinutes));
        List<ApsCalendarException> safeEx = exceptions != null ? exceptions : Collections.emptyList();
        LocalDateTime cursor = alignToWorkingTime(calendar, safeEx, start);
        long remaining = durationMinutes;

        int guard = 0;
        while (remaining > 0 && guard++ < 2000) {
            if (!isWorkingTime(calendar, safeEx, cursor)) {
                cursor = nextWorkingTime(calendar, safeEx, cursor);
                if (cursor == null) break;
                continue;
            }
            LocalDateTime periodEnd = currentPeriodEnd(calendar, safeEx, cursor);
            long available = ChronoUnit.MINUTES.between(cursor, periodEnd);
            if (available <= 0) {
                cursor = cursor.plusMinutes(1);
                continue;
            }
            if (available >= remaining) {
                return cursor.plusMinutes(remaining);
            }
            remaining -= available;
            cursor = periodEnd;
        }
        return cursor;
    }

    private LocalDateTime nextWorkingTime(ApsCalendar calendar, List<ApsCalendarException> exceptions, LocalDateTime from) {
        LocalDateTime cursor = from;
        int maxDays = 365;
        while (maxDays-- > 0) {
            LocalDate date = cursor.toLocalDate();
            boolean isHoliday = false;
            String customHours = null;
            for (ApsCalendarException ex : exceptions) {
                if (ex.getExceptionDate().equals(date)) {
                    if ("holiday".equals(ex.getType())) { isHoliday = true; break; }
                    if ("overtime".equals(ex.getType())) { customHours = ex.getHours(); }
                }
            }
            if (isHoliday) {
                cursor = date.plusDays(1).atStartOfDay();
                continue;
            }
            String dayHours = customHours != null ? customHours : getDayHours(calendar, date.getDayOfWeek());
            if (dayHours == null || dayHours.equals("[]")) {
                cursor = date.plusDays(1).atStartOfDay();
                continue;
            }
            try {
                HourRange[] ranges = objectMapper.readValue(dayHours, HourRange[].class);
                LocalTime curTime = cursor.toLocalTime();
                for (HourRange r : ranges) {
                    LocalTime rs = LocalTime.parse(r.start);
                    LocalTime re = LocalTime.parse(r.end);
                    if (!curTime.isBefore(rs) && curTime.isBefore(re)) return cursor;
                    if (curTime.isBefore(rs)) return LocalDateTime.of(date, rs);
                }
            } catch (Exception e) {
                log.warn("Failed to parse hour ranges: {}", dayHours, e);
            }
            cursor = date.plusDays(1).atStartOfDay();
        }
        return null;
    }

    private LocalDateTime currentPeriodEnd(ApsCalendar calendar, List<ApsCalendarException> exceptions, LocalDateTime now) {
        LocalDate date = now.toLocalDate();
        String customHours = null;
        for (ApsCalendarException ex : exceptions) {
            if (ex.getExceptionDate().equals(date)) {
                if ("holiday".equals(ex.getType())) return now;
                if ("overtime".equals(ex.getType()) && ex.getHours() != null) customHours = ex.getHours();
            }
        }
        String dayHours = customHours != null ? customHours : getDayHours(calendar, date.getDayOfWeek());
        if (dayHours == null || dayHours.equals("[]")) return now;
        try {
            HourRange[] ranges = objectMapper.readValue(dayHours, HourRange[].class);
            LocalTime curTime = now.toLocalTime();
            for (HourRange r : ranges) {
                LocalTime rs = LocalTime.parse(r.start);
                LocalTime re = LocalTime.parse(r.end);
                if (!curTime.isBefore(rs) && curTime.isBefore(re)) return LocalDateTime.of(date, re);
            }
        } catch (Exception e) {
            log.warn("Failed to parse hour ranges: {}", dayHours, e);
        }
        return now;
    }

    private boolean isWithinHourRanges(String json, LocalTime time) {
        try {
            HourRange[] ranges = objectMapper.readValue(json, HourRange[].class);
            for (HourRange r : ranges) {
                LocalTime s = LocalTime.parse(r.start);
                LocalTime e = LocalTime.parse(r.end);
                if (!time.isBefore(s) && time.isBefore(e)) return true;
            }
        } catch (Exception e) {
            log.warn("Failed to parse hour ranges: {}", json, e);
        }
        return false;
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

    public static class HourRange {
        public String start;
        public String end;
    }
}
