package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.stats.StatsSummaryVO;
import com.beat.pay.entity.BeatWorkRecord;
import com.beat.pay.mapper.BeatWorkRecordMapper;
import com.beat.pay.service.StatsService;

import java.time.LocalDate;
import java.util.*;

import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@AllArgsConstructor
public class StatsServiceImpl implements StatsService {
	private final BeatWorkRecordMapper recordMapper;
	private static final long STAND_WORK_MILLIS = 8 * 60 * 60 * 1000L;

	@Override
	public StatsSummaryVO summary(Long userId, LocalDate dateFrom, LocalDate dateTo, String tag) {
		// 1. 日期合法性校验：起始不晚于结束、不得晚于今天、跨度不超过一年
		if (dateFrom.isAfter(dateTo)) throw new BizException(ErrorCode.TIMER_TIME_INVALID, "开始时间不能晚于结束时间");
		if (dateFrom.isAfter(LocalDate.now()))
			throw new BizException(ErrorCode.TIMER_TIME_INVALID, "开始时间不能晚于当前时间");
		if (dateTo.isAfter(LocalDate.now()))
			throw new BizException(ErrorCode.TIMER_TIME_INVALID, "结束时间不能晚于当前时间");
		if (dateFrom.isAfter(dateTo)
				|| !dateTo.isBefore(dateFrom.plusYears(1))) {
			throw new BizException(ErrorCode.INVALID_PARAM, "查询日期范围不能超过一年");
		}
		// 2. 查询区间内该用户未删除、非冲突副本的记录；tag 非空时用 JSON_CONTAINS 过滤标签
		List<BeatWorkRecord> recordList = recordMapper.selectList(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getDeleted, false)
				.isNull(BeatWorkRecord::getConflictOf)
				.ge(BeatWorkRecord::getWorkDate, dateFrom)
				.le(BeatWorkRecord::getWorkDate, dateTo)
				.apply(tag != null && !tag.isBlank(), "JSON_CONTAINS(tags, JSON_QUOTE({0}))", tag)
		);
		// 3. 遍历记录累加总时长、总收入，并收集工作日期与每天的时长
		long totalDurationMs = 0L;
		Long totalEarnCents = 0L;
		Set<LocalDate> workDates = new HashSet<>();
		Map<LocalDate, Long> durationByDate = new HashMap<>();
		for (BeatWorkRecord record : recordList) {
			totalDurationMs += record.getDurationMs();
			totalEarnCents += record.getTotalEarnCents();
			workDates.add(record.getWorkDate());
			durationByDate.merge(
					record.getWorkDate(),
					record.getDurationMs(),
					Long::sum
			);
		}
		// 4. 加班时长：按天计算，每天超过 8 小时标准工时的部分累加
		long overtimeMs = durationByDate.values().stream()
				.mapToLong(dailyDuration -> Math.max(0L, dailyDuration - STAND_WORK_MILLIS))
				.sum();
		// 5. 组装汇总结果：总时长、记录数、工作天数、总收入、加班时长
		StatsSummaryVO vo = new StatsSummaryVO();
		vo.setTotalDurationMs(totalDurationMs);
		vo.setRecordCount(recordList.size());
		vo.setWorkDays(workDates.size());
		vo.setTotalEarnCents(totalEarnCents);
		vo.setOvertimeMs(overtimeMs);
		return vo;
	}
}
