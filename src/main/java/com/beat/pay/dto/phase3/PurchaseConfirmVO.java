package com.beat.pay.dto.phase3;

/** orderStatus: PAID / DELIVERED / REFUNDED */
public record PurchaseConfirmVO(String orderStatus, MembershipVO membership, long pointsAwarded) {}
