package com.beat.pay.service;

import com.beat.pay.dto.phase3.MembershipVO;

public interface MembershipService {

    /** TODO: 读当前权益缓存；active = 永久或未到期 */
    MembershipVO get(Long userId);

    /** TODO: 锁定用户会员行，写发放记录（来源唯一键保证幂等），重算缓存 */
    Long grant(Long userId, String sourceType, String sourceId, String unit, int value, long grantedAt);

    /** TODO: 撤销该来源的发放记录后重算，其他记录继续生效 */
    void revoke(Long userId, String sourceType, String sourceId);
}
