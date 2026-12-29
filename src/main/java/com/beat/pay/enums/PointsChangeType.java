package com.beat.pay.enums;

/** 积分变更类型（beat_points_ledger.change_type） */
public enum PointsChangeType {
    CHECK_IN,          // 每日签到
    CONSECUTIVE_BONUS, // 连签里程碑奖励
    PURCHASE,          // 购买赠送
    REDEMPTION,        // 兑换消耗
    REFUND,            // 退款扣回
    ADMIN_ADJUSTMENT   // 人工调整
}
