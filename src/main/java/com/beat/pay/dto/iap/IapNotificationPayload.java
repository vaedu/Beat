package com.beat.pay.dto.iap;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import lombok.ToString;

/** jwsNotification 验签解码后的内容。未知字段忽略，新增子类型不应导致解析失败 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class IapNotificationPayload {
    private String notificationType;
    private String notificationSubtype;
    private String notificationRequestId;
    private String notificationVersion;
    private MetaData notificationMetaData;
    /** 仅退款申请通知携带 */
    private IapRefundRequestData refundRequestData;

    /** 不含 productId：发货前需查单，或等客户端上报 */
    @Data
    @ToString(exclude = "purchaseToken")
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class MetaData {
        /** NORMAL / SANDBOX */
        private String environment;
        private String applicationId;
        private String packageName;
        /** 0 消耗型、1 非消耗型、2 自动续期、3 非续期 */
        private Integer type;
        private String currentProductId;
        private String subscriptionId;
        private String purchaseToken;
        private String purchaseOrderId;
    }
}
