package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.config.CityBenchmarkVO;
import com.beat.pay.dto.config.CityBenchmarksResult;
import com.beat.pay.dto.config.HolidaysResult;
import com.beat.pay.entity.BeatCityBenchmark;
import com.beat.pay.mapper.BeatCityBenchmarkMapper;
import com.beat.pay.service.ConfigService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@AllArgsConstructor
public class ConfigServiceImpl implements ConfigService {
    private final BeatCityBenchmarkMapper cityMapper;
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
        List<BeatCityBenchmark> list = cityMapper.selectList(new LambdaQueryWrapper<BeatCityBenchmark>()
                .orderByDesc(BeatCityBenchmark::getAvgMonthlySalaryCents)
                .orderByAsc(BeatCityBenchmark::getLivingCostCents));
        if (list == null || list.isEmpty()) throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
		String dataVersion = list.get(0).getDataVersion();
        Long updatedAt = list.get(0).getUpdatedAt();
        for (int i = 0; i < list.size(); i++) {
            if (i == 0) continue;
            String version = list.get(i).getDataVersion();
            if (version == null) throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
            if (!version.equals(dataVersion)) throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
            updatedAt = Math.max(updatedAt, list.get(i).getUpdatedAt());
        }
		if (knownVersion != null && knownVersion.equals(dataVersion)) return null;
        CityBenchmarksResult result = new CityBenchmarksResult();
        List<CityBenchmarkVO> clities = list.stream().map(city -> {
            CityBenchmarkVO vo = new CityBenchmarkVO();
            vo.setCityCode(city.getCityCode());
            vo.setCityName(city.getCityName());
            vo.setAvgMonthlySalaryCents(city.getAvgMonthlySalaryCents());
            vo.setLivingCostCents(city.getLivingCostCents());
            return vo;
        }).toList();
        result.setCities(clities);
        result.setUpdatedAt(updatedAt);
        result.setDataVersion(dataVersion);
        return result;
    }
}
