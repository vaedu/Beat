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
        // 1. 查 beat_holiday where year = ? 按 holiday_date 升序；没有记录抛 BizException(ErrorCode.NOT_FOUND)（30002）
        // 2. dataVersion 取该年记录的 data_version（同一年所有行相同）；knownVersion 非空且相同 → 返回 null（控制器转 304）
        // 3. 组装 HolidaysResult：year、dataVersion、source（beat.biz.holiday.source）、
        //    updatedAt（该年记录 created_at 的最大值）、days（date、type、name，按日期升序）
        // 依赖：BeatHolidayMapper、BizProperties
        throw new UnsupportedOperationException("TODO: API-CFG-01");
    }

    @Override
    public CityBenchmarksResult cityBenchmarks(String knownVersion) {
        // TODO: API-CFG-02（需求：CFG-002, TOOL-028）
        throw new UnsupportedOperationException("TODO: API-CFG-02");
    }
}
