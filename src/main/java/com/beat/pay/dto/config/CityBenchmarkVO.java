package com.beat.pay.dto.config;

import lombok.Data;

/** 对应接口文档 Schema CityBenchmark；金额为分，字段含义见需求文档附录 E.3 */
@Data
public class CityBenchmarkVO {
    private String cityCode;
    private String cityName;
    private Long avgMonthlySalaryCents;
    private Long livingCostCents;
    private Long commuteCostCents;
}
