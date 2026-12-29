package com.beat.pay.enums;

/** 报销状态（beat_reimbursement.status） */
public enum ReimbursementStatus {
    PENDING,      // 待报销
    IN_PROGRESS,  // 报销中
    PARTIAL,      // 部分到账
    RECEIVED,     // 已到账
    CANCELLED     // 已取消
}
