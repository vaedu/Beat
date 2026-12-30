package com.beat.pay.dto.phase3;

import com.beat.pay.enums.PointsProductType;

/**
 * 积分商城商品
 */
public record StoreProductVO(
        /* 商品编码（唯一），如 MEMBERSHIP_1_DAY / MEMBERSHIP_7_DAYS / UI_SKIN_TBD */
        String productCode,
        /* 商品名称 */
        String name,
        /* 商品类型：MEMBERSHIP_DURATION 会员时长 / UI_SKIN UI 皮肤 */
        PointsProductType type,
        /* 兑换所需积分 */
        int pointsCost,
        /* 会员天数（会员时长类商品为 1 或 7 等），皮肤类商品为 null */
        Integer durationDays,
        /* 皮肤标识，如 JOURNAL / MECHANICAL；会员时长类商品为 null */
        String skinCode,
        /* 当前用户是否已拥有该皮肤；会员时长类商品恒为 false */
        boolean owned) {}
