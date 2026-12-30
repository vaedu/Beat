package com.beat.pay.service;

import com.beat.pay.dto.phase3.MembershipVO;
import com.beat.pay.enums.MembershipDurationUnit;
import com.beat.pay.enums.MembershipSourceType;

public interface MembershipService {

    MembershipVO get(Long userId);

    Long grant(Long userId, MembershipSourceType sourceType, String sourceId, MembershipDurationUnit unit, int value, long grantedAt);

    void revoke(Long userId, String sourceType, String sourceId);
}
