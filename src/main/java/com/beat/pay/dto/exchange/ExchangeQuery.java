package com.beat.pay.dto.exchange;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import lombok.Data;

@Data
public class ExchangeQuery {
    @NotBlank
    @Pattern(regexp = "^[A-Z]{3}$", message = "币种须为 3 位大写字母")
    private String from;
    @NotBlank
    @Pattern(regexp = "^[A-Z]{3}$", message = "币种须为 3 位大写字母")
    private String to;
    @NotNull
    @DecimalMin(value = "0", inclusive = false)
    private BigDecimal amount;
}
