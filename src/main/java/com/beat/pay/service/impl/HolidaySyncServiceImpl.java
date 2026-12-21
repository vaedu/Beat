package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.dto.config.upstream.HolidayCnFile;
import com.beat.pay.entity.BeatHoliday;
import com.beat.pay.enums.HolidayType;
import com.beat.pay.mapper.BeatHolidayMapper;
import com.beat.pay.service.HolidaySyncService;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;

import com.beat.pay.util.HashUtil;
import com.beat.pay.util.HuaweiOBSOperator;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Service
@AllArgsConstructor
public class HolidaySyncServiceImpl implements HolidaySyncService {
	private final HuaweiOBSOperator obsOperator;
	private final BeatHolidayMapper holidayMapper;
	private final ObjectMapper objectMapper;
	private final BizProperties biz;

	@Override
	@Transactional(rollbackFor = Exception.class)
	public List<Integer> syncFromObs() {
		// 1. 确定今年/明年，并拼出两个年度在 OBS 上的文件 key
		int thisYear = Integer.parseInt(LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy")));
		int nextYear = thisYear + 1;
		String keyPrefix = biz.getHoliday().getObsKeyPrefix();
		String thisYearKey = keyPrefix + thisYear + ".json";
		String nextYearKey = keyPrefix + nextYear + ".json";
		// 2. 从 OBS 读取今年和明年的节假日 JSON
		Optional<byte[]> thisYearObj = obsOperator.getObject(thisYearKey);
		Optional<byte[]> nextYearObj = obsOperator.getObject(nextYearKey);
		// 今年文件是必须的，缺失或读取失败直接报服务不可用
		if (thisYearObj.isEmpty()) {
			log.warn("OBS读取失败或今年的文件不存在");
			throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
		}
		// 3. 反序列化为节假日文件对象；明年文件未发布时允许为空
		HolidayCnFile thisYearHoliday = objectMapper.readValue(thisYearObj.get(), HolidayCnFile.class);
		HolidayCnFile nextYearHoliday = null;
		if (nextYearObj.isPresent()) {
			nextYearHoliday = objectMapper.readValue(nextYearObj.get(), HolidayCnFile.class);
		} else {
			log.warn("OBS 明年节假日文件尚未发布，year={}", nextYear);
		}
		// 4. 校验文件结构与每个日期条目的字段合法性
		validate(thisYearHoliday, thisYear);
		if (nextYearHoliday != null) validate(nextYearHoliday, nextYear);

		// 5. 按日期本身的年份归并，而不是按 JSON 文件名归属：
		// 目标 thisYear 收集今年和明年文件里的今年日期；目标 nextYear 收集明年文件里的明年日期。
		Map<Integer, List<HolidayCnFile.Day>> daysByTargetYear = groupByDateYear(
				thisYear, nextYear, thisYearHoliday, nextYearHoliday);
		log.info("节假日日期归并完成 thisYearCount={} nextYearAvailable={} nextYearCount={}",
				daysByTargetYear.get(thisYear).size(), daysByTargetYear.containsKey(nextYear),
				daysByTargetYear.getOrDefault(nextYear, List.of()).size());
		// 6. 分年度比对版本并落库，只记录真正发生变化的年份
		List<Integer> updatedYears = new ArrayList<>();
		syncYear(thisYear, buildHolidayRows(daysByTargetYear, thisYear), updatedYears);
		if (daysByTargetYear.containsKey(nextYear)) {
			syncYear(nextYear, buildHolidayRows(daysByTargetYear, nextYear), updatedYears);
		}
		return updatedYears;
	}

	/** 版本未变化则跳过；变化时在当前事务中替换该年的全部记录。 */
	private void syncYear(int year, List<BeatHoliday> newRows, List<Integer> updatedYears) {
		if (newRows == null || newRows.isEmpty()) {
			// 空集合不能当成有效年度数据，否则会把库里的有效数据清空。
			throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
		}

		// 1. 取本次数据版本，并查出数据库中该年份的现有记录
		String newVersion = newRows.get(0).getDataVersion();
		List<BeatHoliday> oldRows = holidayMapper.selectList(
				new LambdaQueryWrapper<BeatHoliday>().eq(BeatHoliday::getYear, year));
		if (oldRows != null && !oldRows.isEmpty()) {
			String oldVersion = oldRows.get(0).getDataVersion();
			boolean consistent = oldVersion != null && oldRows.stream()
					.allMatch(row -> Objects.equals(row.getDataVersion(), oldVersion));
			if (!consistent) {
				log.error("数据库节假日版本不一致 year={}", year);
				throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
			}
			// 2. 版本一致说明数据没变，跳过本次更新
			if (Objects.equals(oldVersion, newVersion)) {
				log.info("节假日数据未变化，跳过 year={} dataVersion={}", year, newVersion);
				return;
			}
		}

		// 3. 版本变化：先清空该年份旧数据，再逐条写入新数据
		holidayMapper.delete(new LambdaQueryWrapper<BeatHoliday>().eq(BeatHoliday::getYear, year));
		for (BeatHoliday row : newRows) {
			holidayMapper.insert(row);
		}
		updatedYears.add(year);
		log.info("节假日数据已更新 year={} dataVersion={} count={}", year, newVersion, newRows.size());
	}

	private List<BeatHoliday> buildHolidayRows(Map<Integer, List<HolidayCnFile.Day>> daysByTargetYear,
	                                           int year) {
		// 1. 取出归并到该年份的日期条目，空集合不能当成有效数据
		List<HolidayCnFile.Day> days = daysByTargetYear.get(year);
		if (days == null || days.isEmpty()) {
			throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
		}
		// 2. 逐条转成实体：放假日记为 HOLIDAY，补班日记为 MAKEUP_WORKDAY
		List<BeatHoliday> rows = new ArrayList<>(days.stream().map(day -> {
			BeatHoliday holiday = new BeatHoliday();
			holiday.setType(day.isOffDay() ? HolidayType.HOLIDAY : HolidayType.MAKEUP_WORKDAY);
			holiday.setName(day.name());
			holiday.setHolidayDate(LocalDate.parse(day.date()));
			holiday.setYear(year);
			return holiday;
		}).toList());
		// 3. 按日期排序，保证同样的内容能算出同样的版本号
		rows.sort(Comparator.comparing(BeatHoliday::getHolidayDate));
		// 4. 用 日期|类型|名称 拼接出内容指纹，取 SHA-256 前 12 位作为数据版本号
		String canonical = rows.stream()
				.map(row -> row.getHolidayDate() + "|" + row.getType().name() + "|" + row.getName())
				.collect(Collectors.joining("\n"));

		String dataVersion = HashUtil.sha256Hex(canonical).substring(0, 12);
		rows.forEach(row -> row.setDataVersion(dataVersion));
		return rows;
	}

	/**
	 * 按日期实际所属年份归并节假日条目。
	 * 目标年份为今年时，会同时收集今年文件和明年文件中日期年份等于今年的条目，
	 * 用于补齐可能出现在明年文件中的跨年日期。
	 * 当明年文件存在时，同时为明年建立分组，并收集明年文件中日期年份等于明年的条目；
	 * 当明年文件不存在时，仅返回今年分组。
	 *
	 * @param thisYear     当前同步的今年年份
	 * @param nextYear     当前同步的明年年份
	 * @param thisYearFile 今年对应的节假日文件
	 * @param nextYearFile 明年对应的节假日文件，未发布或不存在时可为 null
	 * @return 按目标年份分组后的节假日条目映射，键为年份，值为该年份实际日期对应的节假日条目列表
	 */
	private static Map<Integer, List<HolidayCnFile.Day>> groupByDateYear(
			int thisYear, int nextYear, HolidayCnFile thisYearFile, HolidayCnFile nextYearFile) {
		Map<Integer, List<HolidayCnFile.Day>> grouped = new HashMap<>();
		grouped.put(thisYear, new ArrayList<>());
		addDatesBelongingTo(grouped.get(thisYear), thisYear, thisYearFile);
		if (nextYearFile != null) {
			// 今年目标还需要检查明年文件中的跨年日期。
			addDatesBelongingTo(grouped.get(thisYear), thisYear, nextYearFile);

			// 明年目标目前只有明年文件；等下一次年度同步拿到后年文件时再补齐。
			grouped.put(nextYear, new ArrayList<>());
			addDatesBelongingTo(grouped.get(nextYear), nextYear, nextYearFile);
		}
		return grouped;
	}

	/**
	 * 将源节假日文件中日期所属年份等于目标年份的日期条目追加到目标列表。
	 * 根据每个条目的 date 字段解析出的实际年份进行筛选，而不是依据源文件声明的年份归属，
	 * 用于处理跨年节假日数据中日期可能出现在相邻年份文件内的情况。
	 *
	 * @param target     用于接收筛选结果的目标列表，符合目标年份的日期条目会被追加到该列表
	 * @param targetYear 需要归集的目标年份
	 * @param sourceFile 待筛选的源节假日文件
	 */
	private static void addDatesBelongingTo(
			List<HolidayCnFile.Day> target, int targetYear, HolidayCnFile sourceFile) {
		for (HolidayCnFile.Day day : sourceFile.days()) {
			if (LocalDate.parse(day.date()).getYear() == targetYear) {
				target.add(day);
			}
		}
	}

	private static void validate(HolidayCnFile holiday, int year) {
		// 1. 文件本身、声明年份和日期列表都必须齐全，且年份要与目标年份一致
		if (holiday == null || holiday.year() == null || holiday.year() != year
				|| holiday.days() == null || holiday.days().isEmpty()) {
			throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
		}
		// 2. 逐条检查日期、名称、是否放假等必填字段
		for (HolidayCnFile.Day day : holiday.days()) {
			if (day == null || day.date() == null || day.date().isBlank()
					|| day.name() == null || day.name().isBlank() || day.isOffDay() == null) {
				throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
			}
			try {
				// 3. 日期必须能被严格解析为 yyyy-MM-dd
				LocalDate.parse(day.date());
			} catch (DateTimeParseException e) {
				throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
			}
		}
	}
}
