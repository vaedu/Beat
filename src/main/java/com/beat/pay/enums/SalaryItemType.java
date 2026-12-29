package com.beat.pay.enums;

/** 奖金与扣款项类型（beat_salary_item.item_type） */
public enum SalaryItemType {
    PERFORMANCE,       // 绩效
    BONUS,             // 奖金
    CUSTOM_INCOME,     // 自定义收入
    LATE,              // 迟到扣款
    EARLY_LEAVE,       // 早退扣款
    LEAVE,             // 请假扣款
    OTHER_DEDUCTION,   // 其他扣款
    CUSTOM_DEDUCTION   // 自定义扣款
}
