package com.beat.pay.dto.phase3;

import jakarta.validation.constraints.NotBlank;

public record PurchaseConfirmRequest(@NotBlank String jwsPurchaseOrder) {}
