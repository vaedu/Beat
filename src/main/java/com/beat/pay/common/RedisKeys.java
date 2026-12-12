package com.beat.pay.common;

import java.time.YearMonth;

public final class RedisKeys {
    private RedisKeys() {}

    /** Frankfurter CNY 基准汇率表（JSON 字符串，存 ExchangeRatesVO） */
    public static final String FX_TABLE = "fx:frankfurter:table";
    /** ExchangeRate-API 按基准币种缓存的汇率表（仅服务端内部使用） */
    public static String fxEra(String base, java.time.LocalDate utcDate) { return "fx:era:" + base + ":" + utcDate; }
    /** ExchangeRate-API 月度调用计数 */
    public static String fxEraQuota(YearMonth ym) { return "fx:era:quota:" + ym; }

    /** 免登录公开接口：按 IP 的分钟窗口计数（group：config / exchange） */
    public static String rateLimit(String group, String ip, long minuteBucket) {
        return "rl:" + group + ":" + ip + ":" + minuteBucket;
    }
}
