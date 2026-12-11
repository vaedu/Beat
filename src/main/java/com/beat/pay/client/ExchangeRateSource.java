package com.beat.pay.client;

import java.math.BigDecimal;
import java.util.Map;

/** 汇率上游抽象，便于替换数据源 */
public interface ExchangeRateSource {

    /** 拉取以 base 为基准的汇率表；失败抛出 IllegalStateException，由调用方决定降级 */
    Snapshot fetch(String base);

    record Snapshot(String base, String rateDate, Map<String, BigDecimal> rates) {}
}
