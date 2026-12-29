package com.beat.pay.dto.phase3;

import java.time.LocalDate;

/**
 * 每日签到结果
 */
public record CheckInVO(
        /* 签到日期（服务端北京时间） */
        LocalDate checkinDate,
        /* 本次签到处于连签周期的第几天，范围 1~30 */
        int cycleDay,
        /* 本次基础签到积分（基础 5 分，会员 6 分） */
        int dailyPoints,
        /* 本次连签里程碑额外奖励积分（第 7、15、30 天分别为 10、20、30 分） */
        int milestonePoints,
        /* 本次签到总获得积分（= dailyPoints + milestonePoints） */
        int totalPoints,
        /* 本次签到后的积分总额 */
        long balance) {}
