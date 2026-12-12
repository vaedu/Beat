package com.beat.pay.client;

import java.math.BigDecimal;
import java.util.Map;

/** 汇率上游抽象，便于替换数据源 */
public interface ExchangeRateSource {


    /**
     * 获取上游原始汇率 JSON
     */
    Snapshot fetch(String base);

    record Snapshot(String source, String base, String rateDate,
                    long updatedAt, Map<String, BigDecimal> rates) {}
}
