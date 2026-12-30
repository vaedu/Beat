package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.beat.pay.dto.phase3.MembershipVO;
import com.beat.pay.entity.BeatMembership;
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
        long now = System.currentTimeMillis();
        BeatMembership membership = membershipMapper.selectOne(new LambdaQueryWrapper<BeatMembership>().eq(BeatMembership::getUserId, userId));
        if (membership == null) return new MembershipVO(false, false, null);
        if (membership.getExpiresAt() != null && membership.getExpiresAt() < now)
            return new MembershipVO(false, false, membership.getExpiresAt());
        return new MembershipVO(true, membership.getPermanent(), membership.getExpiresAt());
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
