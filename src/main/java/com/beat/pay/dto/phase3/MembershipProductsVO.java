package com.beat.pay.dto.phase3;

import java.util.List;

/** 在售会员商品；价格由客户端向华为 IAP 查询，后端不返回 */
public record MembershipProductsVO(
        /* 服务器当前时间（毫秒时间戳，UTC），用于客户端倒计时基准 */
        long serverTime,
        /* 在售会员商品列表 */
        List<Item> items) {
    /**
     * 单个在售会员商品
     */
    public record Item(
            /* 华为商品 ID，与 AGC 配置一致、区分大小写 */
            String productId,
            /* 商品类型：NON_RENEWING 非续期订阅 / NON_CONSUMABLE 非消耗型 */
            String kind,
            /* 展示排序序号，值越小越靠前 */
            int sort,
            /* 停售时间（毫秒时间戳，UTC），长期在售时为 null */
            Long endAt) {}
}
