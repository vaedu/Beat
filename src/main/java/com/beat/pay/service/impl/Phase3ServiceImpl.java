package com.beat.pay.service.impl;

import com.beat.pay.dto.phase3.Phase3ActionRequest;
import com.beat.pay.dto.phase3.Phase3PageVO;
import com.beat.pay.dto.phase3.Phase3StatusVO;
import com.beat.pay.service.Phase3Service;
import org.springframework.stereotype.Service;

@Service
public class Phase3ServiceImpl implements Phase3Service {
    private UnsupportedOperationException todo() {
        return new UnsupportedOperationException("TODO: implement phase-three business logic");
    }

    @Override public Phase3StatusVO confirmPurchase(Phase3ActionRequest request) { throw todo(); }
    @Override public Phase3StatusVO iapNotification(Phase3ActionRequest request) { throw todo(); }
    @Override public Phase3PageVO compensatoryLeave() { throw todo(); }
    @Override public Phase3PageVO annualLeave() { throw todo(); }
    @Override public Phase3PageVO reimbursements() { throw todo(); }
    @Override public Phase3PageVO salaryScenarios() { throw todo(); }
}
