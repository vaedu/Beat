package com.beat.pay.dto.phase3;

/**
 * 积分兑换结果
 */
public record RedeemVO(
        /* 兑换记录 ID，以字符串返回避免客户端丢失长整型精度 */
        String redemptionId,
        /* 兑换后的积分总额 */
        long balance,
        /* 兑换后的会员权益状态 */
        MembershipVO membership) {}
