package com.beat.pay.service;

import com.beat.pay.dto.phase3.CheckInVO;
import com.beat.pay.dto.phase3.PointsOverviewVO;
import com.beat.pay.dto.phase3.RedeemRequest;
import com.beat.pay.dto.phase3.RedeemVO;
import com.beat.pay.dto.phase3.StoreProductVO;
import java.time.LocalDate;
import java.util.List;

public interface PointsService {

    PointsOverviewVO overview(Long userId, int page, int size);

    CheckInVO checkIn(Long userId, LocalDate clientDate);

    List<StoreProductVO> store(Long userId);

    RedeemVO redeem(Long userId, RedeemRequest request);
}
