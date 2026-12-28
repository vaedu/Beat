package com.beat.pay.dto.phase3;

import java.util.List;

/** 在售会员商品；价格由客户端向华为 IAP 查询，后端不返回 */
public record MembershipProductsVO(long serverTime, List<Item> items) {
    /** kind: NON_RENEWING/NON_CONSUMABLE；endAt: 停售时间（毫秒），长期在售为 null */
    public record Item(String productId, String kind, int sort, Long endAt) {}
}
