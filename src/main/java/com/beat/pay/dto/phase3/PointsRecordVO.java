package com.beat.pay.dto.phase3;

import com.beat.pay.enums.PointsChangeType;

/**
 * 单条积分流水
 */
public record PointsRecordVO(
        /* 变更类型：CHECK_IN 每日签到 / CONSECUTIVE_BONUS 连签里程碑奖励 / PURCHASE 购买赠送 / REFUND 退款扣回 / REDEMPTION 兑换消耗 / ADMIN_ADJUSTMENT 人工调整 */
        PointsChangeType changeType,
        /* 本次积分变动值，可为负 */
        long pointsDelta,
        /* 本次变更后的余额，可为负 */
        long balanceAfter,
        /* 流水描述 */
        String description,
        /* 流水创建时间（毫秒时间戳，UTC） */
        long createdAt) {}
