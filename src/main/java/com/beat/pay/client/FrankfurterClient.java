package com.beat.pay.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Frankfurter（ECB 参考汇率）：用于下发 CNY 基准汇率表 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FrankfurterClient implements ExchangeRateSource {

    @Override
    public String fetchRaw(String base) {
        // TODO: 请求汇率Ex
        throw new UnsupportedOperationException("请求汇率Ex");
    }
}
