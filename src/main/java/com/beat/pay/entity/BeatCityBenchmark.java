package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** beat_city_benchmark（二批，CFG-002）；金额单位：分/月 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("beat_city_benchmark")
public class BeatCityBenchmark extends BaseEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String cityCode;
    private String cityName;
    private Long avgMonthlySalaryCents;
    private Long livingCostCents;
    private Long commuteCostCents;
    private String dataVersion;
}
