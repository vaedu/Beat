package com.beat.pay.controller;

import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.iap.IapNotificationRequest;
import com.beat.pay.dto.phase3.PurchaseConfirmRequest;
import com.beat.pay.dto.phase3.PurchaseConfirmVO;
import com.beat.pay.common.Result;
import com.beat.pay.dto.phase3.Phase3PageVO;
import com.beat.pay.service.Phase3Service;
import com.beat.pay.dto.query.PageQuery;
import com.beat.pay.security.UserContext;
import com.beat.pay.service.MembershipService;
import com.beat.pay.service.PointsService;
import com.beat.pay.dto.phase3.CheckInRequest;
import com.beat.pay.dto.phase3.CheckInVO;
import com.beat.pay.dto.phase3.MembershipVO;
import com.beat.pay.dto.phase3.PointsOverviewVO;
import com.beat.pay.dto.phase3.RedeemRequest;
import com.beat.pay.dto.phase3.RedeemVO;
import com.beat.pay.dto.phase3.StoreProductVO;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.ModelAttribute;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 三期接口：会员与积分已实现，其余仍为 TODO */
@RestController
@RequestMapping("/v3")
@RequiredArgsConstructor
public class Phase3Controller {
    private final Phase3Service phase3Service;
    private final MembershipService membershipService;
    private final PointsService pointsService;

    @GetMapping("/membership")
    public Result<MembershipVO> membership(@RequestParam Long userId) {
        if (!UserContext.userId().equals(userId)) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        return Result.ok(membershipService.get(userId)); }

    @PostMapping("/membership/purchase-confirmations")
    public Result<PurchaseConfirmVO> confirmPurchase(@Valid @RequestBody PurchaseConfirmRequest request) {
        return Result.ok(phase3Service.confirmPurchase(request));
    }

    @PostMapping("/iap/notifications")
    public Result<Void> iapNotification(@Valid @RequestBody IapNotificationRequest request) {
        phase3Service.iapNotification(request);
        return Result.ok(null);
    }

    @GetMapping("/points")
    public Result<PointsOverviewVO> points(@Valid @ModelAttribute PageQuery query) {
        return Result.ok(pointsService.overview(UserContext.userId(), query.getPage(), query.getSize()));
    }

    @PostMapping("/points/check-ins")
    public Result<CheckInVO> checkIn(@RequestBody(required = false) CheckInRequest request) {
        return Result.ok(pointsService.checkIn(UserContext.userId(),
                request == null ? null : request.clientDate()));
    }

    @GetMapping("/points/store")
    public Result<List<StoreProductVO>> pointStore() { return Result.ok(pointsService.store(UserContext.userId())); }

    @PostMapping("/points/redemptions")
    public Result<RedeemVO> redeem(@Valid @RequestBody RedeemRequest request) {
        return Result.ok(pointsService.redeem(UserContext.userId(), request));
    }

    @GetMapping("/leave/compensatory")
    public Result<Phase3PageVO> compensatoryLeave() { return Result.ok(phase3Service.compensatoryLeave()); }

    @GetMapping("/leave/annual")
    public Result<Phase3PageVO> annualLeave() { return Result.ok(phase3Service.annualLeave()); }

    @GetMapping("/reimbursements")
    public Result<Phase3PageVO> reimbursements() { return Result.ok(phase3Service.reimbursements()); }

    @GetMapping("/salary-scenarios")
    public Result<Phase3PageVO> salaryScenarios() { return Result.ok(phase3Service.salaryScenarios()); }
}
