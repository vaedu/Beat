package com.beat.pay.service;

import com.beat.pay.dto.iap.IapNotificationRequest;
import com.beat.pay.dto.phase3.PurchaseConfirmRequest;
import com.beat.pay.dto.phase3.PurchaseConfirmVO;
import com.beat.pay.dto.phase3.Phase3PageVO;

/** Business-layer seams for phase three. Every method is an intentional TODO stub. */
public interface Phase3Service {
    PurchaseConfirmVO confirmPurchase(PurchaseConfirmRequest request);
    void iapNotification(IapNotificationRequest request);
    Phase3PageVO compensatoryLeave();
    Phase3PageVO annualLeave();
    Phase3PageVO reimbursements();
    Phase3PageVO salaryScenarios();
}
