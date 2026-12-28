package com.beat.pay.service;

import com.beat.pay.dto.phase3.Phase3ActionRequest;
import com.beat.pay.dto.phase3.Phase3PageVO;
import com.beat.pay.dto.phase3.Phase3StatusVO;

/** Business-layer seams for phase three. Every method is an intentional TODO stub. */
public interface Phase3Service {
    Phase3StatusVO confirmPurchase(Phase3ActionRequest request);
    Phase3StatusVO iapNotification(Phase3ActionRequest request);
    Phase3PageVO compensatoryLeave();
    Phase3PageVO annualLeave();
    Phase3PageVO reimbursements();
    Phase3PageVO salaryScenarios();
}
