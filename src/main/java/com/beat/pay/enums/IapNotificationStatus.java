package com.beat.pay.enums;

/** IAP 回调处理状态（beat_iap_notification.process_status） */
public enum IapNotificationStatus {
    RECEIVED,   // 已接收
    SUCCEEDED,  // 处理成功
    FAILED,     // 处理失败
    IGNORED     // 已忽略
}
