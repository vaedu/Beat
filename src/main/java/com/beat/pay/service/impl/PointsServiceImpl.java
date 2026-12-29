package com.beat.pay.service.impl;

import com.beat.pay.dto.phase3.CheckInVO;
import com.beat.pay.dto.phase3.PointsOverviewVO;
import com.beat.pay.dto.phase3.RedeemRequest;
import com.beat.pay.dto.phase3.RedeemVO;
import com.beat.pay.dto.phase3.StoreProductVO;
import com.beat.pay.mapper.BeatPointsAccountMapper;
import com.beat.pay.mapper.BeatPointsCheckinMapper;
import com.beat.pay.mapper.BeatPointsLedgerMapper;
import com.beat.pay.mapper.BeatPointsProductMapper;
import com.beat.pay.mapper.BeatPointsRedemptionMapper;
import com.beat.pay.mapper.BeatUserSkinMapper;
import com.beat.pay.service.MembershipService;
import com.beat.pay.service.PointsService;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PointsServiceImpl implements PointsService {
    private final BeatPointsAccountMapper accountMapper;
    private final BeatPointsCheckinMapper checkinMapper;
    private final BeatPointsLedgerMapper ledgerMapper;
    private final BeatPointsProductMapper productMapper;
    private final BeatPointsRedemptionMapper redemptionMapper;
    private final BeatUserSkinMapper skinMapper;
    private final MembershipService membershipService;

    /** TODO: 可用 = balance - frozen；流水按时间倒序分页；断签后 cycleDay 返回 0 */
    @Override
    public PointsOverviewVO overview(Long userId, int page, int size) {
        throw new UnsupportedOperationException("TODO: overview");
    }

    /** TODO: 锁账户；服务端北京时间；当天重复返回原结果；基础5/会员6，第7、15、30天另加10、20、30 */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CheckInVO checkIn(Long userId, LocalDate clientDate) {
        throw new UnsupportedOperationException("TODO: checkIn");
    }

    /** TODO: 只返回启用且已定价的商品 */
    @Override
    public List<StoreProductVO> store() {
        throw new UnsupportedOperationException("TODO: store");
    }

    /** TODO: 锁账户；按 idempotencyKey 幂等；终身会员不可兑换会员商品；校验可用积分；扣分、记流水、发权益同一事务 */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RedeemVO redeem(Long userId, RedeemRequest request) {
        throw new UnsupportedOperationException("TODO: redeem");
    }
}
