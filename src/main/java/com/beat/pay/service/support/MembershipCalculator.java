package com.beat.pay.service.support;

import com.beat.pay.entity.BeatMembershipGrant;
import java.time.ZoneId;
import java.util.List;

/** 按发放记录重算会员权益（纯函数） */
public final class MembershipCalculator {
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private MembershipCalculator() {}

    /** permanent=true 时 expiresAt 为 null */
    public record Entitlement(boolean permanent, Long expiresAt) {}

    /** TODO: 按 grantedAt 依次叠加未撤销记录：start=max(上次到期, grantedAt)；月、年按北京时间日历；PERMANENT 即永久 */
    public static Entitlement calculate(List<BeatMembershipGrant> grants) {
        throw new UnsupportedOperationException("TODO: calculate");
    }
}
