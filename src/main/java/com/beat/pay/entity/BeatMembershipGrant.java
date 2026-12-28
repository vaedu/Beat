package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;

@Data
@TableName("beat_membership_grant")
public class BeatMembershipGrant {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private String sourceType;
    private String sourceId;
    private String durationUnit;
    private Integer durationValue;
    private Long grantedAt;
    private Long revokedAt;
}
