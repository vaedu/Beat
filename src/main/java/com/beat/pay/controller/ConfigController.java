package com.beat.pay.controller;

import com.beat.pay.common.Result;
import com.beat.pay.dto.config.CityBenchmarksResult;
import com.beat.pay.dto.config.HolidaysResult;
import com.beat.pay.dto.exchange.ExchangeRatesVO;
import com.beat.pay.service.ConfigService;
import com.beat.pay.service.ExchangeService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 二期：配置数据下发（不含个人数据，无需云同步同意）；节假日、汇率表免登录（见 WebMvcConfig），城市数据需登录 */
@RestController
@RequestMapping("/v2")
@RequiredArgsConstructor
public class ConfigController {

    private final ConfigService configService;
    private final ExchangeService exchangeService;

    /** API-CFG-01（需求：CFG-003）；knownVersion 未变化返回 304 */
    @GetMapping("/config/holidays")
    public ResponseEntity<Result<HolidaysResult>> holidays(@RequestParam int year,
                                                           @RequestParam(required = false) String knownVersion) {
        HolidaysResult r = configService.holidays(year, knownVersion);
        return r == null ? ResponseEntity.status(304).build() : ResponseEntity.ok(Result.ok(r));
    }

    /** API-CFG-02（需求：CFG-002, TOOL-028）；knownVersion 未变化返回 304 */
    @GetMapping("/config/city-benchmarks")
    public ResponseEntity<Result<CityBenchmarksResult>> cityBenchmarks(
            @RequestParam(required = false) String knownVersion) {
        CityBenchmarksResult r = configService.cityBenchmarks(knownVersion);
        return r == null ? ResponseEntity.status(304).build() : ResponseEntity.ok(Result.ok(r));
    }

    /** API-CFG-03（需求：TOOL-017a）：Frankfurter CNY 基准汇率表 */
    @GetMapping("/config/exchange-rates")
    public Result<ExchangeRatesVO> exchangeRates() {
        return Result.ok(exchangeService.rates());
    }
}
