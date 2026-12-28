package com.beat.pay.service;

import com.beat.pay.dto.phase3.MembershipProductsVO;
import org.springframework.stereotype.Service;

@Service
public class MembershipProductService {

    /** TODO: 返回 VIP_1M、VIP_1Y、VIP_Per；VIP_XF 仅在已配置结束时间且未到期时返回；VIP_TEST 仅在开关开启时返回 */
    public MembershipProductsVO list() {
        throw new UnsupportedOperationException("TODO: list");
    }
}
