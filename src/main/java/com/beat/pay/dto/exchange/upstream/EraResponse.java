package com.beat.pay.dto.exchange.upstream;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record EraResponse(
		String result,
		@JsonProperty("error-type") String errorType,
		@JsonProperty("time_last_update_unix") Long timeLastUpdateUnix,
		@JsonProperty("conversion_rates") Map<String, BigDecimal> conversionRates) {}
