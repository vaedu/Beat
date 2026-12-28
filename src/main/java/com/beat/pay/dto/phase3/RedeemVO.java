package com.beat.pay.dto.phase3;


/** redemptionId 以字符串返回，避免客户端丢失长整型精度 */
public record RedeemVO(String redemptionId, long balance, MembershipVO membership) {}
