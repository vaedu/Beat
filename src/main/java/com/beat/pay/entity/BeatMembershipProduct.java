package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("beat_membership_product")
public class BeatMembershipProduct extends BaseEntity {
    @TableId(type = IdType.INPUT)
    private String productId;
    private String kind;
    private String durationUnit;
    private Integer durationValue;
    private Integer sortOrder;
    private Boolean enabled;
    private Long saleEndAt;
}
