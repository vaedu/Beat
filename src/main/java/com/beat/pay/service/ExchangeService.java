package com.beat.pay.service;

import com.beat.pay.dto.exchange.ExchangeQuery;
import com.beat.pay.dto.exchange.ExchangeRatesVO;
import com.beat.pay.dto.exchange.ExchangeResultVO;

public interface ExchangeService {

    /** GET /config/exchange-rates：读取 Redis 中的 Frankfurter CNY 基准表（需求：TOOL-017a） */
    ExchangeRatesVO rates();

    /** GET /tools/exchange（免登录，按 IP 限流）：ExchangeRate-API 换算结果；额度用完/上游失败抛 EXCHANGE_UNAVAILABLE，客户端降级本地交叉汇率 */
    ExchangeResultVO convert(ExchangeQuery query);

    /** 定时任务调用：拉取 Frankfurter 并写入 Redis（失败保留旧数据） */
    void refreshFrankfurterTable();

    /** 定时任务调用：预热高频基准币种的 ExchangeRate-API 缓存（受额度保护） */
    void prewarmEra();
}
