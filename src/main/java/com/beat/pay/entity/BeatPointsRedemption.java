package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.beat.pay.enums.RedemptionStatus;
import lombok.Data;
import lombok.EqualsAndHashCode;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("beat_points_redemption")
public class BeatPointsRedemption extends CreatedOnlyEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private Long productId;
    private String productCode;
    private Integer pointsCost;
    private RedemptionStatus status;
    private Long grantId;
    private String idempotencyKey;
    private Long completedAt;
}
