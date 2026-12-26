package com.beat.pay.dto.iap;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class IapShipmentConfirmation {
    @NotBlank
    private String purchaseToken;

    private String purchaseOrderId;
}
