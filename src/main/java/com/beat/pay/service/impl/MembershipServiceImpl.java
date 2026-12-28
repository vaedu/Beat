package com.beat.pay.service.impl;

import com.beat.pay.dto.phase3.MembershipVO;
import com.beat.pay.mapper.BeatMembershipGrantMapper;
import com.beat.pay.mapper.BeatMembershipMapper;
import com.beat.pay.service.MembershipService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MembershipServiceImpl implements MembershipService {
    private final BeatMembershipMapper membershipMapper;
    private final BeatMembershipGrantMapper grantMapper;

    @Override
    public MembershipVO get(Long userId) {
        throw new UnsupportedOperationException("TODO: get");
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Long grant(Long userId, String sourceType, String sourceId, String unit, int value, long grantedAt) {
        throw new UnsupportedOperationException("TODO: grant");
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void revoke(Long userId, String sourceType, String sourceId) {
        throw new UnsupportedOperationException("TODO: revoke");
    }
}
