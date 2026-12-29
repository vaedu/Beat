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

    /** TODO: 读当前权益缓存；active = 永久或未到期 */
    @Override
    public MembershipVO get(Long userId) {
        throw new UnsupportedOperationException("TODO: get");
    }

    /** TODO: 锁定用户会员行，写发放记录（来源唯一键保证幂等），重算缓存 */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Long grant(Long userId, String sourceType, String sourceId, String unit, int value, long grantedAt) {
        throw new UnsupportedOperationException("TODO: grant");
    }

    /** TODO: 撤销该来源的发放记录后重算，其他记录继续生效 */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void revoke(Long userId, String sourceType, String sourceId) {
        throw new UnsupportedOperationException("TODO: revoke");
    }
}
