package com.beat.pay.enums;

/** 积分兑换状态（beat_points_redemption.status） */
public enum RedemptionStatus {
    PENDING,    // 处理中
    SUCCEEDED,  // 兑换成功
    FAILED,     // 失败
    CANCELLED   // 已取消
}
