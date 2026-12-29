package com.beat.pay.dto.iap;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import lombok.ToString;

/** jwsPurchaseOrder 验签解码后的订单信息 */
@Data
@ToString(exclude = "purchaseToken")
@JsonIgnoreProperties(ignoreUnknown = true)
public class IapPurchaseOrderPayload {
    private String purchaseOrderId;
    private String purchaseToken;
    private String applicationId;
    private String productId;
    private String productType;
    /** 单位：分 */
    private Long price;
    private String currency;
    private Long purchaseTime;
    private String environment;
    private String developerPayload;
    private String finishStatus;
    /** 非空表示订单已撤销 */
    private String purchaseOrderRevocationReasonCode;
    private Long revocationTime;
}
