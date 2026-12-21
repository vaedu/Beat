package com.beat.pay.enums;

import lombok.Getter;

/** 意见反馈分类；枚举名用于接口传输，label 用于邮件展示 */
@Getter
public enum FeedbackType {
    PROBLEM("问题"),
    SUGGESTION("建议"),
    EXPERIENCE("体验");

    private final String label;

    FeedbackType(String label) {
        this.label = label;
    }

}
