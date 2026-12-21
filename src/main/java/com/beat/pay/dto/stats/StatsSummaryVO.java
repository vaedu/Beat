package com.beat.pay.dto.stats;

import lombok.Data;

/** API-STA-01 响应 data（对应接口文档 Schema StatsSummary）。金额为分，时长为毫秒 */
@Data
public class StatsSummaryVO {
    private Long totalDurationMs;
    private Long totalEarnCents;
    private Integer workDays;
    private Integer recordCount;
    private Long overtimeMs;
}
