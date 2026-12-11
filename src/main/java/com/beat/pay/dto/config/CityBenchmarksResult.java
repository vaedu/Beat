package com.beat.pay.dto.config;

import java.util.List;
import lombok.Data;

/** API-CFG-02 响应 data（对应接口文档 Schema CityBenchmarks） */
@Data
public class CityBenchmarksResult {
    private String dataVersion;
    private Long updatedAt;
    private List<CityBenchmarkVO> cities;
}
