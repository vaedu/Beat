package com.beat.pay.dto.phase3;

import lombok.Data;

/** Placeholder request for phase-three actions. Replace with endpoint-specific DTOs. */
@Data
public class Phase3ActionRequest {
    private String productId;
    private String purchaseToken;
    private String purchaseOrderId;
    private String signedPayload;
}
