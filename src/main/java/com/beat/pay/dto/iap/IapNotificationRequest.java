package com.beat.pay.dto.iap;

import jakarta.validation.constraints.NotBlank;

/** 华为回调外层报文。关键事件通知按官方 v3 字段；退款申请是否同样包装【待实测】 */
public record IapNotificationRequest(@NotBlank String jwsNotification) {}
