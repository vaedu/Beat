package com.beat.pay.dto.iap;

import lombok.Data;

/** TODO: Fill with the Huawei IAP order-status response fields. */
@Data
public class IapOrderStatus {
    private String purchaseOrderId;
    private String productId;
    private String status;
}
