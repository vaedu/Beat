package com.beat.pay.enums;

/** 华为 IAP 订单状态（beat_iap_order.order_status） */
public enum IapOrderStatus {
    PAID,       // 已支付
    DELIVERED,  // 已发货（已发权益）
    REFUNDED    // 已退款
}
