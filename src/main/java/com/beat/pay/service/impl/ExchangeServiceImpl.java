package com.beat.pay.service.impl;

import com.beat.pay.dto.exchange.ExchangeQuery;
import com.beat.pay.dto.exchange.ExchangeRatesVO;
import com.beat.pay.dto.exchange.ExchangeResultVO;
import com.beat.pay.service.ExchangeService;
import org.springframework.stereotype.Service;

@Service
public class ExchangeServiceImpl implements ExchangeService {

    @Override
    public ExchangeRatesVO rates() {
        // TODO: API-CFG-03（需求：TOOL-017a）
        throw new UnsupportedOperationException("TODO: API-CFG-03");
    }

    @Override
    public ExchangeResultVO convert(Long userId, ExchangeQuery query) {
        // TODO: API-TOL-01（需求：TOOL-017a）
        throw new UnsupportedOperationException("TODO: API-TOL-01");
    }

    @Override
    public void refreshFrankfurterTable() {
        // TODO: 定时任务（需求：TOOL-017a）刷新 Frankfurter CNY 基准汇率表
        throw new UnsupportedOperationException("TODO: refreshFrankfurterTable");
    }

    @Override
    public void prewarmEra() {
        // TODO: 定时任务（需求：TOOL-017a）预热 ExchangeRate-API 高频基准币种缓存
        throw new UnsupportedOperationException("TODO: prewarmEra");
    }
}
