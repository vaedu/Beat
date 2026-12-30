package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.beat.pay.enums.MembershipDurationUnit;
import com.beat.pay.enums.MembershipSourceType;
import lombok.Data;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;

@Data
@TableName("beat_membership_grant")
public class BeatMembershipGrant {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private MembershipSourceType sourceType;
    private String sourceId;
    private MembershipDurationUnit durationUnit;
    private Integer durationValue;
    private Long grantedAt;
    private Long revokedAt;
}
