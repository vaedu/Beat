package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.beat.pay.enums.PointsChangeType;
import lombok.Data;
import lombok.EqualsAndHashCode;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("beat_points_ledger")
public class BeatPointsLedger extends CreatedOnlyEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private PointsChangeType changeType;
    private Long pointsDelta;
    private Long balanceAfter;
    private String businessKey;
    private String description;
}
