package com.beat.pay.service;

import com.beat.pay.dto.phase3.MembershipProductsVO;

public interface MembershipProductService {

    /** TODO: 返回 enabled 且未过停售时间的商品，按 sort_order 排序；VIP_XF 未设置 sale_end_at 时不返回 */
    MembershipProductsVO list();
}
