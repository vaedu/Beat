package com.beat.pay.dto.config;

import java.time.LocalDate;
import lombok.Data;

/** 对应接口文档 Schema HolidayDay */
@Data
public class HolidayDay {
    private LocalDate date;
    /** HOLIDAY / MAKEUP_WORKDAY */
    private String type;
    private String name;
}
