package com.beat.pay.service.impl;

import com.beat.pay.dto.config.CityBenchmarksResult;
import com.beat.pay.dto.config.HolidaysResult;
import com.beat.pay.service.ConfigService;
import org.springframework.stereotype.Service;

@Service
public class ConfigServiceImpl implements ConfigService {

    @Override
    public HolidaysResult holidays(int year, String knownVersion) {
        // TODO: API-CFG-01（需求：CFG-003）
        throw new UnsupportedOperationException("TODO: API-CFG-01");
    }

    @Override
    public CityBenchmarksResult cityBenchmarks(String knownVersion) {
        // TODO: API-CFG-02（需求：CFG-002, TOOL-028）
        throw new UnsupportedOperationException("TODO: API-CFG-02");
    }
}
