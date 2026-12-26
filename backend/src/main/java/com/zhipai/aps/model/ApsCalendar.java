package com.zhipai.aps.model;

import lombok.Data;

@Data
public class ApsCalendar {
    private Long id;
    private String name;
    private String description;
    private Integer isDefault;
    private String mondayHours;
    private String tuesdayHours;
    private String wednesdayHours;
    private String thursdayHours;
    private String fridayHours;
    private String saturdayHours;
    private String sundayHours;
}
