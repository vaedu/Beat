package com.beat.pay.dto.phase3;

import com.beat.pay.common.PageResult;

/**
 * 积分概览
 */
public record PointsOverviewVO(
        /* 积分总额 */
        long balance,
        /* 因退款审核中而被冻结的积分 */
        long frozen,
        /* 可用积分（= balance - frozen，可为负） */
        long available,
        /* 今日是否已签到 */
        boolean checkedInToday,
        /* 当前连续签到周期天数，范围 0~30，断签后为 0 */
        int cycleDay,
        /* 积分流水分页记录，按时间倒序 */
        PageResult<PointsRecordVO> records) {}
