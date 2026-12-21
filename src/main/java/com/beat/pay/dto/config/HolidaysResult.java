package com.beat.pay.dto.config;

import java.util.List;
import lombok.Data;

/** API-CFG-01 响应 data（对应接口文档 Schema HolidayYear） */
@Data
public class HolidaysResult {
    private Integer year;
    private String dataVersion;
    private String source;
    private Long updatedAt;
    private List<HolidayDay> days;
}
