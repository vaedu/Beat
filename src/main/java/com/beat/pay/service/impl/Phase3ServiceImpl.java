package com.beat.pay.service.impl;

import com.beat.pay.dto.iap.IapNotificationRequest;
import com.beat.pay.dto.phase3.PurchaseConfirmRequest;
import com.beat.pay.dto.phase3.PurchaseConfirmVO;
import com.beat.pay.dto.phase3.Phase3PageVO;
import com.beat.pay.service.Phase3Service;
import org.springframework.stereotype.Service;

@Service
public class Phase3ServiceImpl implements Phase3Service {
    private UnsupportedOperationException todo() {
        return new UnsupportedOperationException("TODO: implement phase-three business logic");
    }

    @Override public PurchaseConfirmVO confirmPurchase(PurchaseConfirmRequest request) { throw todo(); }
    @Override public void iapNotification(IapNotificationRequest request) { throw todo(); }
    @Override public Phase3PageVO compensatoryLeave() { throw todo(); }
    @Override public Phase3PageVO annualLeave() { throw todo(); }
    @Override public Phase3PageVO reimbursements() { throw todo(); }
    @Override public Phase3PageVO salaryScenarios() { throw todo(); }
}
