package com.beat.pay.dto.exchange.upstream;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

@JsonIgnoreProperties(ignoreUnknown = true)

/*
date 以yyyy-MM-dd格式的日期
*base 基础货币
*quote 目标货币
*rate 汇率
*/
public record FrankfurterRate(String date, String base, String quote, BigDecimal rate) {

}