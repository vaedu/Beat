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

    @Override
    public PointsOverviewVO overview(Long userId, int page, int size) {
        throw new UnsupportedOperationException("TODO: overview");
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CheckInVO checkIn(Long userId, LocalDate clientDate) {
        throw new UnsupportedOperationException("TODO: checkIn");
    }

    @Override
    public List<StoreProductVO> store() {
        throw new UnsupportedOperationException("TODO: store");
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RedeemVO redeem(Long userId, RedeemRequest request) {
        throw new UnsupportedOperationException("TODO: redeem");
    }
}
