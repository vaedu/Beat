package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.StringUtils;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.dto.config.CityBenchmarkVO;
import com.beat.pay.dto.config.CityBenchmarksResult;
import com.beat.pay.dto.config.HolidayDay;
import com.beat.pay.dto.config.HolidaysResult;
import com.beat.pay.entity.BeatCityBenchmark;
import com.beat.pay.entity.BeatHoliday;
import com.beat.pay.mapper.BeatCityBenchmarkMapper;
import com.beat.pay.mapper.BeatHolidayMapper;
import com.beat.pay.service.ConfigService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;

@Service
@AllArgsConstructor
public class ConfigServiceImpl implements ConfigService {
	private final BeatCityBenchmarkMapper cityMapper;
	private final BeatHolidayMapper holidayMapper;
	private final BizProperties biz;

	@Override
	public HolidaysResult holidays(int year, String knownVersion) {
		// 1. 查 beat_holiday where year = ? 按 holiday_date 升序；没有记录抛 BizException(ErrorCode.NOT_FOUND)（30002）
		List<BeatHoliday> list = holidayMapper.selectList(new LambdaQueryWrapper<BeatHoliday>()
				.eq(BeatHoliday::getYear, year)
				.orderByAsc(BeatHoliday::getHolidayDate));
		if (list == null || list.isEmpty()) throw new BizException(ErrorCode.NOT_FOUND);
		// 2. dataVersion 取该年记录的 data_version（同一年所有行相同）；knownVersion 非空且相同 → 返回 null（控制器转 304）
		String dataVersion = list.get(0).getDataVersion();
        for (BeatHoliday holiday : list) {
            if (holiday.getDataVersion() == null||!holiday.getDataVersion().equals(dataVersion))
                throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
        }
		if (StringUtils.isNotBlank(knownVersion) && knownVersion.equals(dataVersion)) return null;
		// 3. 组装 HolidaysResult：year、dataVersion、source（beat.biz.holiday.source）、
		//    updatedAt（该年记录 created_at 的最大值）、days（date、type、name，按日期升序）
		HolidaysResult result = new HolidaysResult();
		result.setYear(year);
		result.setDataVersion(dataVersion);
		result.setSource(biz.getHoliday().getSource());
		result.setUpdatedAt(list.stream().map(BeatHoliday::getCreatedAt).max(Comparator.naturalOrder()).orElse(null));
		result.setDays(list.stream().map(holiday -> {
            HolidayDay day = new HolidayDay();
            day.setDate(holiday.getHolidayDate());
            day.setType(holiday.getType());
            day.setName(holiday.getName());
            return day;
        }).toList());
		return result;
	}

	@Override
	public CityBenchmarksResult cityBenchmarks(String knownVersion) {
		// 1. 查询全部城市基准，排序：平均月薪从高到低，生活成本从低到高
		List<BeatCityBenchmark> list = cityMapper.selectList(new LambdaQueryWrapper<BeatCityBenchmark>()
				.orderByDesc(BeatCityBenchmark::getAvgMonthlySalaryCents)
				.orderByAsc(BeatCityBenchmark::getLivingCostCents));
		// 2. 无数据直接视为服务不可用
		if (list == null || list.isEmpty()) throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
		// 3. 以第一行的版本号作为整体版本，同时取最大的更新时间
		String dataVersion = list.get(0).getDataVersion();
		Long updatedAt = list.get(0).getUpdatedAt();
		for (int i = 0; i < list.size(); i++) {
			if (i == 0) continue;
			String version = list.get(i).getDataVersion();
			if (version == null) throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
			if (!version.equals(dataVersion)) throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
			updatedAt = Math.max(updatedAt, list.get(i).getUpdatedAt());
		}
		// 4. 客户端版本已是最新，返回 null 由控制器转 304
		if (knownVersion != null && knownVersion.equals(dataVersion)) return null;
		// 5. 逐行转成 VO 列表
		CityBenchmarksResult result = new CityBenchmarksResult();
		List<CityBenchmarkVO> clities = list.stream().map(city -> {
			CityBenchmarkVO vo = new CityBenchmarkVO();
			vo.setCityCode(city.getCityCode());
			vo.setCityName(city.getCityName());
			vo.setAvgMonthlySalaryCents(city.getAvgMonthlySalaryCents());
			vo.setLivingCostCents(city.getLivingCostCents());
			return vo;
		}).toList();
		// 6. 组装最终结果：城市列表、更新时间、数据版本
		result.setCities(clities);
		result.setUpdatedAt(updatedAt);
		result.setDataVersion(dataVersion);
		return result;
	}
}
