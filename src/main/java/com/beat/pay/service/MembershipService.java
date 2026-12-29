package com.beat.pay.service;

import com.beat.pay.dto.phase3.MembershipVO;

public interface MembershipService {

    MembershipVO get(Long userId);

    Long grant(Long userId, String sourceType, String sourceId, String unit, int value, long grantedAt);

    void revoke(Long userId, String sourceType, String sourceId);
}
