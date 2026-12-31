package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.phase3.MembershipVO;
import com.beat.pay.entity.BeatMembership;
import com.beat.pay.entity.BeatMembershipGrant;
import com.beat.pay.enums.MembershipDurationUnit;
import com.beat.pay.enums.MembershipSourceType;
import com.beat.pay.mapper.BeatMembershipGrantMapper;
import com.beat.pay.mapper.BeatMembershipMapper;
import com.beat.pay.service.MembershipService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

@Service
@RequiredArgsConstructor
public class MembershipServiceImpl implements MembershipService {
    private final BeatMembershipMapper membershipMapper;
    private final BeatMembershipGrantMapper grantMapper;

    @Override
    public MembershipVO get(Long userId) {
        long now = System.currentTimeMillis();
        BeatMembership membership = membershipMapper.selectOne(new LambdaQueryWrapper<BeatMembership>().eq(BeatMembership::getUserId, userId));
        if (membership == null) {
            return new MembershipVO(false,false,null);
        }
        boolean permanent = Boolean.TRUE.equals(membership.getPermanent());
        boolean active = permanent
                || (membership.getExpiresAt() != null && membership.getExpiresAt() > now);
        return new MembershipVO(active, permanent, membership.getExpiresAt());
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Long grant(Long userId, MembershipSourceType sourceType, String sourceId, MembershipDurationUnit unit,
                      int value, long grantedAt) {
        // 加行锁
        membershipMapper.selectOne(new LambdaQueryWrapper<BeatMembership>()
                .eq(BeatMembership::getUserId, userId)
                .last("FOR UPDATE"));
        // 构建并插入发放记录
        BeatMembershipGrant grant = new BeatMembershipGrant();
        grant.setUserId(userId);
        grant.setSourceType(sourceType);
        grant.setSourceId(sourceId);
        grant.setDurationUnit(unit);
        grant.setDurationValue(value);
        grant.setGrantedAt(grantedAt);
        grantMapper.insert(grant);
        // 对权益进行发放并更新
        // 1. 查询当前用户的会员
        BeatMembership membership =
                membershipMapper.selectOne(new LambdaQueryWrapper<BeatMembership>()
                        .eq(BeatMembership::getUserId, userId));
        //2.更新会员权益
        //2.1 判断要加的权益是否是永久会员
        boolean permanent = unit == MembershipDurationUnit.PERMANENT;
        //2.2 判断当前用户是否已经是永久会员
        //若要添加的权益是永久会员且当前用户是永久会员则直接返回
        if (permanent && membership != null && Boolean.TRUE.equals(membership.getPermanent())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "该用户已是永久会员");
        }
        long now = System.currentTimeMillis();
        // 2.3 算基准时间，若过期时间或查询不到当前用户的会员权益则为now，若当前用户不是永久会员则取保存的过期时间与当前时间的最大值
        long baseMillis = (membership == null || membership.getExpiresAt() == null)
                ? now : Math.max(membership.getExpiresAt(), now);
        // 2.4 算过期时间，若要添加的权益是永久会员则为null，否则为计算出的过期时间
        Long expiresAt = permanent ? null : calcExpiresAt(baseMillis, unit, value);
        // 2.5 更新会员权益
        if (membership == null) {
            membership = new BeatMembership();
            membership.setUserId(userId);
            membership.setPermanent(permanent);
            membership.setExpiresAt(expiresAt);
            membershipMapper.insert(membership);
        } else {
            membership.setPermanent(permanent || Boolean.TRUE.equals(membership.getPermanent()));
            membership.setExpiresAt(expiresAt);
            membershipMapper.updateById(membership);
        }
        // 3.根据userId和grantedAt查询刚写入的发放记录id进行返回
        return grantMapper.selectOne(new LambdaQueryWrapper<BeatMembershipGrant>()
                .eq(BeatMembershipGrant::getUserId, userId)
                .eq(BeatMembershipGrant::getGrantedAt,grantedAt)).getId();
    }

    /**
     * 根据指定的基准时间、会员时长单位和时长数值计算会员过期时间。
     * 计算时使用 Asia/Shanghai 时区进行日期时间加算，并返回对应的毫秒时间戳。
     *
     * @param baseMillis 基准时间的毫秒时间戳
     * @param unit       会员时长单位，支持天、月、年；永久会员不应传入
     * @param value      要增加的时长数值
     * @return 计算后的过期时间毫秒时间戳
     * @throws IllegalArgumentException 当会员时长单位为永久会员时抛出
     */
    private long calcExpiresAt(long baseMillis, MembershipDurationUnit unit, int value) {
        ZonedDateTime time = Instant.ofEpochMilli(baseMillis).atZone(ZoneId.of("Asia/Shanghai"));
        ZonedDateTime target = switch (unit) {
            case DAY -> time.plusDays(value);
            case MONTH -> time.plusMonths(value);
            case YEAR -> time.plusYears(value);
            case PERMANENT -> throw new IllegalArgumentException("永久会员不应按期数计算");
        };
        return target.toInstant().toEpochMilli();
    }

    /** TODO: 撤销该来源的发放记录后重算，其他记录继续生效 */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void revoke(Long userId, String sourceType, String sourceId) {
        throw new UnsupportedOperationException("TODO: revoke");
    }
}
