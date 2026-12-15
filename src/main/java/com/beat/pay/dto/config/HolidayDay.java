package com.beat.pay.dto.config;

import com.beat.pay.enums.HolidayType;
import java.time.LocalDate;
import lombok.Data;

/** 对应接口文档 Schema HolidayDay */
@Data
public class HolidayDay {
    private LocalDate date;
    private HolidayType type;
    private String name;
}
