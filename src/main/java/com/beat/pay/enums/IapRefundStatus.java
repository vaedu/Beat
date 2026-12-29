package com.beat.pay.enums;

/** IAP 退款申请状态（beat_iap_refund.status） */
public enum IapRefundStatus {
    REQUESTED,  // 已申请（审核中）
    REFUNDED,   // 已退款
    RELEASED    // 审核未通过已解除冻结
}
