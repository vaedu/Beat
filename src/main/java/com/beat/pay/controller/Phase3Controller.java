package com.beat.pay.controller;

import com.beat.pay.common.Result;
import com.beat.pay.dto.phase3.Phase3ActionRequest;
import com.beat.pay.dto.phase3.Phase3PageVO;
import com.beat.pay.dto.phase3.Phase3StatusVO;
import com.beat.pay.service.Phase3Service;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Phase-three route skeleton. Service methods intentionally remain TODO stubs. */
@RestController
@RequestMapping("/v3")
@RequiredArgsConstructor
public class Phase3Controller {
    private final Phase3Service phase3Service;

    @GetMapping("/membership")
    public Result<Phase3StatusVO> membership() { return Result.ok(phase3Service.membership()); }

    @PostMapping("/membership/purchase-confirmations")
    public Result<Phase3StatusVO> confirmPurchase(@Valid @RequestBody Phase3ActionRequest request) {
        return Result.ok(phase3Service.confirmPurchase(request));
    }

    @PostMapping("/iap/notifications")
    public Result<Phase3StatusVO> iapNotification(@RequestBody Phase3ActionRequest request) {
        return Result.ok(phase3Service.iapNotification(request));
    }

    @GetMapping("/points")
    public Result<Phase3PageVO> points() { return Result.ok(phase3Service.points()); }

    @PostMapping("/points/check-ins")
    public Result<Phase3StatusVO> checkIn() { return Result.ok(phase3Service.checkIn()); }

    @GetMapping("/points/store")
    public Result<Phase3PageVO> pointStore() { return Result.ok(phase3Service.pointStore()); }

    @PostMapping("/points/redemptions")
    public Result<Phase3StatusVO> redeem(@Valid @RequestBody Phase3ActionRequest request) {
        return Result.ok(phase3Service.redeem(request));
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
