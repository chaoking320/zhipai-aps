package com.zhipai.aps.model;

import lombok.Data;

import java.time.LocalDate;

@Data
public class ApsCalendarException {
    private Long id;
    private Long calendarId;
    private LocalDate exceptionDate;
    private String type;
    private String hours;
    private String reason;
}
