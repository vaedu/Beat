package com.beat.pay.dto.phase3;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RedeemRequest(@NotBlank @Size(max = 64) String productCode,
                            @NotBlank @Size(max = 64) String idempotencyKey) {}
