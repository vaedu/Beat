package com.beat.pay.dto.iap;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class IapRefundRequestData {
    /** LEGAL / UNINTENDED_PURCHASE / UNSATISFIED_WITH_PURCHASE / FULFILLMENT_ISSUE / OTHER */
    private String refundReason;
    private String purchaseOrderId;
    /** 待实测：字段名与所在层级未从通知文档确认 */
    private String refundBatchNo;
    /** 待实测：单位为分 */
    private Long refundMoney;
}
