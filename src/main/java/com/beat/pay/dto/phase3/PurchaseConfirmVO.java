package com.beat.pay.dto.phase3;

/**
 * 上报购买凭证结果
 */
public record PurchaseConfirmVO(
        /* 订单状态：PAID 已支付待发货确认 / DELIVERED 已开通 / REFUNDED 已退款 */
        String orderStatus,
        /* 当前会员权益状态 */
        MembershipVO membership,
        /* 本单发放的积分 */
        long pointsAwarded) {}
