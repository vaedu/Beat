package com.beat.pay.service;

import com.beat.pay.dto.config.CityBenchmarksResult;
import com.beat.pay.dto.config.HolidaysResult;

public interface ConfigService {

    /**
     * API-CFG-01（需求：CFG-003）。该年份无数据抛 NOT_FOUND(30002)；
     * knownVersion 与当前 dataVersion 一致时返回 null，由控制器返回 HTTP 304。
     */
    HolidaysResult holidays(int year, String knownVersion);

    /** API-CFG-02（需求：CFG-002）；knownVersion 未变化时返回 null → 304 */
    CityBenchmarksResult cityBenchmarks(String knownVersion);
}
