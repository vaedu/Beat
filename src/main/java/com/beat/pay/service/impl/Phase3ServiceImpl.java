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

    /** TODO: 确认购买并发货 */
    @Override public PurchaseConfirmVO confirmPurchase(PurchaseConfirmRequest request) { throw todo(); }
    /** TODO: 处理华为 IAP 通知 */
    @Override public void iapNotification(IapNotificationRequest request) { throw todo(); }
    /** TODO: 调休 */
    @Override public Phase3PageVO compensatoryLeave() { throw todo(); }
    /** TODO: 年假 */
    @Override public Phase3PageVO annualLeave() { throw todo(); }
    /** TODO: 报销 */
    @Override public Phase3PageVO reimbursements() { throw todo(); }
    /** TODO: 薪资场景 */
    @Override public Phase3PageVO salaryScenarios() { throw todo(); }
}
