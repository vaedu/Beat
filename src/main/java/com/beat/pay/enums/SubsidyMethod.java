package com.beat.pay.enums;

/** 补贴计算方式（beat_subsidy_rule.method） */
public enum SubsidyMethod {
    MANUAL,   // 手工录入
    MONTHLY,  // 每月固定
    WORKDAY,  // 按出勤天数
    SHIFT,    // 按班次
    HOURLY    // 按小时
}
