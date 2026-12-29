package com.beat.pay.dto.phase3;

/**
 * 当前会员权益状态
 */
public record MembershipVO(
        /* 当前是否享有高级权益 */
        boolean active,
        /* 是否终身会员 */
        boolean permanent,
        /* 到期时间（毫秒时间戳，UTC）；终身会员或从未开通时为 null */
        Long expiresAt) {}
