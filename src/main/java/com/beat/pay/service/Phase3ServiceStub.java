package com.beat.pay.service;

import com.beat.pay.dto.phase3.Phase3ActionRequest;
import com.beat.pay.dto.phase3.Phase3PageVO;
import com.beat.pay.dto.phase3.Phase3StatusVO;
import org.springframework.stereotype.Service;

@Service
public class Phase3ServiceStub implements Phase3Service {
    private UnsupportedOperationException todo() {
        return new UnsupportedOperationException("TODO: implement phase-three business logic");
    }

    @Override public Phase3StatusVO membership() { throw todo(); }
    @Override public Phase3StatusVO confirmPurchase(Phase3ActionRequest request) { throw todo(); }
    @Override public Phase3StatusVO iapNotification(Phase3ActionRequest request) { throw todo(); }
    @Override public Phase3PageVO points() { throw todo(); }
    @Override public Phase3StatusVO checkIn() { throw todo(); }
    @Override public Phase3PageVO pointStore() { throw todo(); }
    @Override public Phase3StatusVO redeem(Phase3ActionRequest request) { throw todo(); }
    @Override public Phase3PageVO compensatoryLeave() { throw todo(); }
    @Override public Phase3PageVO annualLeave() { throw todo(); }
    @Override public Phase3PageVO reimbursements() { throw todo(); }
    @Override public Phase3PageVO salaryScenarios() { throw todo(); }
}
