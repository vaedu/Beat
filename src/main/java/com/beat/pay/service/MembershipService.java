package com.beat.pay.service;

import com.beat.pay.dto.phase3.MembershipVO;
import com.beat.pay.mapper.BeatMembershipGrantMapper;
import com.beat.pay.mapper.BeatMembershipMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MembershipService {
    private final BeatMembershipMapper membershipMapper;
    private final BeatMembershipGrantMapper grantMapper;

    /** TODO: 读当前权益缓存；active = 永久或未到期 */
    public MembershipVO get(Long userId) {
        throw new UnsupportedOperationException("TODO: get");
    }

    /** TODO: 锁定用户会员行，写发放记录（来源唯一键保证幂等），重算缓存 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Long grant(Long userId, String sourceType, String sourceId, String unit, int value, long grantedAt) {
        throw new UnsupportedOperationException("TODO: grant");
    }

    /** TODO: 撤销该来源的发放记录后重算，其他记录继续生效 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void revoke(Long userId, String sourceType, String sourceId) {
        throw new UnsupportedOperationException("TODO: revoke");
    }
}
