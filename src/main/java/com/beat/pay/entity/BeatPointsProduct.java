package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.beat.pay.enums.PointsProductType;
import lombok.Data;
import lombok.EqualsAndHashCode;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("beat_points_product")
public class BeatPointsProduct extends BaseEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String productCode;
    private PointsProductType productType;
    private String name;
    private Integer pointsCost;
    private Integer durationDays;
    private String skinCode;
    private Boolean enabled;
    private Integer sortOrder;
}
