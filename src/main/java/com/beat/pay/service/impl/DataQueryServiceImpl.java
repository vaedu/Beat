package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.common.PageResult;
import com.beat.pay.converter.WorkRecordConverter;
import com.beat.pay.dto.query.GoalQuery;
import com.beat.pay.dto.query.NotificationQuery;
import com.beat.pay.dto.query.PayrollQuery;
import com.beat.pay.dto.query.WorkRecordQuery;
import com.beat.pay.dto.record.GoalDTO;
import com.beat.pay.dto.record.NotificationDTO;
import com.beat.pay.dto.record.PayrollDTO;
import com.beat.pay.dto.record.ScheduleDTO;
import com.beat.pay.dto.record.SettingsDTO;
import com.beat.pay.dto.record.WorkRecordDTO;
import com.beat.pay.entity.BeatGoal;
import com.beat.pay.entity.BeatNotification;
import com.beat.pay.entity.BeatPayroll;
import com.beat.pay.entity.BeatSchedule;
import com.beat.pay.entity.BeatUserSettings;
import com.beat.pay.entity.BeatWorkRecord;
import com.beat.pay.entity.BeatWorkSegment;
import com.beat.pay.mapper.BeatGoalMapper;
import com.beat.pay.mapper.BeatNotificationMapper;
import com.beat.pay.mapper.BeatPayrollMapper;
import com.beat.pay.mapper.BeatScheduleMapper;
import com.beat.pay.mapper.BeatUserSettingsMapper;
import com.beat.pay.mapper.BeatWorkRecordMapper;
import com.beat.pay.mapper.BeatWorkSegmentMapper;
import com.beat.pay.service.DataQueryService;
import com.beat.pay.service.support.SyncWriteSupport;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@AllArgsConstructor
public class DataQueryServiceImpl implements DataQueryService {
	/** 分步耗时打点阈值（毫秒），未超过时不输出日志。 */
	private static final long SLOW_STEP_MS = 5L;

	private final BeatUserSettingsMapper settingsMapper;
	private final BeatWorkRecordMapper workRecordMapper;
	private final BeatWorkSegmentMapper workSegmentMapper;
	private final BeatGoalMapper goalMapper;
	private final BeatScheduleMapper scheduleMapper;
	private final BeatPayrollMapper payrollMapper;
	private final BeatNotificationMapper notificationMapper;
	private final SyncWriteSupport syncWriteSupport;

	@Override
	public SettingsDTO getSettings(Long userId) {
		// 1. 设置表以 userId 为主键，直接按主键查询
		BeatUserSettings settings = settingsMapper.selectById(userId);   // 主键就是 userId
		// 2. 没有设置行说明用户还没初始化过设置，返回 null
		if (settings == null) {
			return null;      // 没有设置行时怎么处理，见下
		}
		// 3. 实体转 DTO 返回
		return syncWriteSupport.toSettingsDto(settings);
	}

	/**
	 * 分页查询用户的工作记录列表。
	 * 支持按日期范围、标签、班次、关键字等条件筛选，支持自定义排序。
	 * 查询结果包含每条记录关联的工作时段（segments）信息。
	 *
	 * @param userId 用户 ID，用于数据权限隔离
	 * @param query  查询条件对象，包含分页参数、筛选条件和排序规则
	 * @return 分页结果对象，包含记录列表、当前页码、每页大小和总记录数
	 * @throws BizException 当日期范围参数不合法时抛出
	 */
	@Override
	public PageResult<WorkRecordDTO> listWorkRecords(Long userId, WorkRecordQuery query) {
		long start = System.currentTimeMillis();
		// 1. 校验日期范围参数（起始日期不晚于结束日期，且跨度不超过 366 天）
		validateDateRange(query.getDateFrom(), query.getDateTo());
		logStep("校验完毕", start);
		// 2. 构建基础查询条件：用户 ID、日期范围、是否包含已删除记录
		LambdaQueryWrapper<BeatWorkRecord> wrapper = new LambdaQueryWrapper<BeatWorkRecord>()
				// 2.1 限定用户 ID（数据权限隔离）
				.eq(BeatWorkRecord::getUserId, userId)
				// 2.2 大于等于起始日期（当起始日期不为空时生效）
				.ge(query.getDateFrom() != null, BeatWorkRecord::getWorkDate, query.getDateFrom())
				// 2.3 小于等于结束日期（当结束日期不为空时生效）
				.le(query.getDateTo() != null, BeatWorkRecord::getWorkDate, query.getDateTo())
				// 2.4 默认不查询已删除记录（除非 includeDeleted 显式为 true）
				.eq(!Boolean.TRUE.equals(query.getIncludeDeleted()), BeatWorkRecord::getDeleted, false);
		logStep("查询条件构建完毕", start);
		// 3. 处理标签筛选（tags 字段为 JSON 数组，支持多标签 OR 匹配）
		if (query.getTag() != null && !query.getTag().isEmpty()) {
			wrapper.and(w -> {
				// 遍历所有指定的标签，构造 OR 条件
				for (int i = 0; i < query.getTag().size(); i++) {
					String tag = query.getTag().get(i);
					if (i == 0) {
						// 第一个标签：使用 JSON_CONTAINS 判断 tags 数组是否包含该标签
						w.apply("JSON_CONTAINS(tags, JSON_ARRAY({0}))", tag);
					} else {
						// 后续标签：使用 OR 连接
						w.or().apply("JSON_CONTAINS(tags, JSON_ARRAY({0}))", tag);
					}
				}
			});
		}
		logStep("标签筛选完毕", start);
		// 4. 处理全文关键字搜索（q 参数）
		if (query.getQ() != null && !query.getQ().isEmpty()) {
			// 4.1 转义 LIKE 通配符（防止用户输入 % 或 _ 造成查询范围过大）
			String like = "%" + escapeLike(query.getQ().trim()) + "%";
			// 4.2 在备注、标签、工作日期三个字段中进行模糊匹配（OR 关系）
			wrapper.and(w -> w.like(BeatWorkRecord::getNote, like)
					.or().apply("CAST(tags AS CHAR) LIKE {0}", "%" + like + "%")
					.or().apply("CAST(work_date AS CHAR) LIKE {0}", "%" + like + "%"));
		}
		logStep("全文关键字搜索构建完毕", start);
		// 5. 处理班次筛选（当 shift 参数不为空时生效）
		wrapper.eq(query.getShift() != null,
				BeatWorkRecord::getShift, query.getShift());
		logStep("班次条件构建完毕", start);
		// 6. 应用排序规则（根据 query.getSort() 解析排序字段和方向）
		applySort(wrapper, query.getSort());
		logStep("应用排序规则条件构建完毕", start);
		// 7. 添加 ID 升序作为次要排序（保证结果顺序稳定）
		wrapper.orderByAsc(BeatWorkRecord::getId);
		logStep("次要排序条件构建完毕", start);
		// 8. 执行分页查询（使用 MyBatis-Plus 的 Page 对象）
		Page<BeatWorkRecord> result = workRecordMapper.selectPage(
				Page.of(query.getPage(), query.getSize()), wrapper);
		logStep("分页查询完毕", start);
		// 9. 获取本页的工作记录列表
		List<BeatWorkRecord> records = result.getRecords();
		logStep("获取工时记录列表完毕", start);
		// 10. 批量查询关联的工作时段（segments），避免 N+1 查询问题
		Map<String, List<BeatWorkSegment>> segMap = records.isEmpty() ? Map.of()
				// 10.1 当记录列表不为空时，查询所有记录关联的 segments
				: workSegmentMapper.selectList(new LambdaQueryWrapper<BeatWorkSegment>()
						// 限定用户 ID（数据权限）
						.eq(BeatWorkSegment::getUserId, userId)
						// 限定记录 ID 范围（使用 IN 批量查询）
						.in(BeatWorkSegment::getRecordId, records.stream().map(BeatWorkRecord::getId).toList())
						// 按时段序号升序排列
						.orderByAsc(BeatWorkSegment::getSegmentNo))
				// 10.2 按 recordId 分组，构造 Map<recordId, List<segment>> 结构
				.stream().collect(Collectors.groupingBy(BeatWorkSegment::getRecordId));
		logStep("查询工作时段完毕", start);
		// 11. 组装 DTO 对象（将实体对象和关联的 segments 转换为前端需要的 DTO）
		List<WorkRecordDTO> items = records.stream()
				.map(r -> WorkRecordConverter.toDto(r, segMap.getOrDefault(r.getId(), List.of())))
				.toList();
		logStep("组装dto完毕", start);
		// 12. 返回分页结果（包含数据列表、当前页码、每页大小、总记录数）
		return PageResult.of(items, result.getCurrent(), result.getSize(), result.getTotal());
	}

	/**
	 * 分步耗时打点：仅当自 {@code start} 起的累计耗时超过 {@value #SLOW_STEP_MS}ms 时输出，
	 * 避免高频日志 I/O 干扰压测结果。
	 *
	 * @param step  步骤名称
	 * @param start 请求起始时间戳（毫秒）
	 */
	private void logStep(String step, long start) {
		long cost = System.currentTimeMillis() - start;
		if (cost > SLOW_STEP_MS) {
			log.debug("{}，耗时{}ms（线程{}）", step, cost, Thread.currentThread().getName());
		}
	}



	/**
	 * 查询单条工时记录（含分段）。
	 * 按记录 ID 精确查找，必须属于当前用户，否则统一返回 404（不泄露他人记录是否存在）。
	 * 墓碑记录（软删除）同样返回，deleted 标记随响应透出，供对账/恢复场景使用。
	 *
	 * @param userId   用户 ID，用于数据权限隔离
	 * @param recordId 记录 ID（客户端生成的 UUID）
	 * @return 工时记录 DTO，含全部分段
	 * @throws BizException 记录不存在或不属于当前用户时抛出 30002
	 */
	@Override
	public WorkRecordDTO getWorkRecord(Long userId, String recordId) {
		// 1. 按 ID + 用户 ID 查询记录（user_id 条件防止越权读取他人记录）
		BeatWorkRecord record = workRecordMapper.selectOne(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getId, recordId));
		if (record == null) {
			throw new BizException(ErrorCode.NOT_FOUND, "记录不存在或不属于当前用户");
		}

		// 2. 查询该记录的所有分段，按分段序号升序排列
		List<BeatWorkSegment> segments = workSegmentMapper.selectList(new LambdaQueryWrapper<BeatWorkSegment>()
				.eq(BeatWorkSegment::getUserId, userId)
				.eq(BeatWorkSegment::getRecordId, recordId)
				.orderByAsc(BeatWorkSegment::getSegmentNo));

		// 3. 组装记录 + 分段的完整 DTO
		return WorkRecordConverter.toDto(record, segments);
	}

	/**
	 * 分页查询存钱目标。
	 * 默认排除墓碑（软删除）记录，includeDeleted=true 时包含。
	 * 按最后修改时间倒序排列（最新变更在前），ID 升序保证分页顺序稳定。
	 *
	 * @param userId 用户 ID，用于数据权限隔离
	 * @param query  分页与 includeDeleted 查询参数
	 * @return 分页结果
	 */
	@Override
	public PageResult<GoalDTO> listGoals(Long userId, GoalQuery query) {
		LambdaQueryWrapper<BeatGoal> wrapper = new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getUserId, userId)
				// 默认排除墓碑，除非显式要求包含
				.eq(!Boolean.TRUE.equals(query.getIncludeDeleted()), BeatGoal::getDeleted, false)
				.orderByDesc(BeatGoal::getUpdatedAt)
				.orderByAsc(BeatGoal::getId);

		Page<BeatGoal> result = goalMapper.selectPage(Page.of(query.getPage(), query.getSize()), wrapper);
		List<GoalDTO> items = result.getRecords().stream()
				.map(syncWriteSupport::toGoalDto)
				.toList();
		return PageResult.of(items, result.getCurrent(), result.getSize(), result.getTotal());
	}

	/**
	 * 按日期范围（闭区间）查询排班。
	 * 日期范围非法（起始晚于结束）或超过 366 天时返回 10001。
	 * 默认排除墓碑记录（被删除的排班在日历上等价于无排班）。
	 *
	 * @param userId   用户 ID，用于数据权限隔离
	 * @param dateFrom 起始日期（含）
	 * @param dateTo   结束日期（含）
	 * @return 排班列表，按日期升序
	 * @throws BizException 日期范围非法或过大时抛出 10001
	 */
	@Override
	public List<ScheduleDTO> listSchedules(Long userId, LocalDate dateFrom, LocalDate dateTo) {
		// 1. 校验日期范围（起始不晚于结束、跨度不超过 366 天）
		validateDateRange(dateFrom, dateTo);

		// 2. 查询范围内的排班（排除墓碑），按日期升序
		List<BeatSchedule> schedules = scheduleMapper.selectList(new LambdaQueryWrapper<BeatSchedule>()
				.eq(BeatSchedule::getUserId, userId)
				.eq(BeatSchedule::getDeleted, false)
				.ge(BeatSchedule::getScheduleDate, dateFrom)
				.le(BeatSchedule::getScheduleDate, dateTo)
				.orderByAsc(BeatSchedule::getScheduleDate));

		return schedules.stream()
				.map(syncWriteSupport::toScheduleDto)
				.toList();
	}

	/**
	 * 分页查询薪资台账。
	 * 支持按工资月份范围（YYYY-MM，字符串比较）、到账状态筛选，支持自定义排序（默认 payMonth,desc）。
	 * 默认排除墓碑记录。
	 *
	 * @param userId 用户 ID，用于数据权限隔离
	 * @param query  分页、月份范围、到账状态与排序参数
	 * @return 分页结果
	 * @throws BizException 月份格式非法、范围非法或排序参数不合法时抛出 10001
	 */
	@Override
	public PageResult<PayrollDTO> listPayrolls(Long userId, PayrollQuery query) {
		// 1. 校验并归一化月份参数（格式 YYYY-MM；空值跳过）
		String monthFrom = normalizeMonth(query.getMonthFrom());
		String monthTo = normalizeMonth(query.getMonthTo());
		if (monthFrom != null && monthTo != null && monthFrom.compareTo(monthTo) > 0) {
			throw new BizException(ErrorCode.INVALID_PARAM, "monthFrom 不能晚于 monthTo");
		}

		// 2. 构建查询条件：用户隔离 + 排除墓碑 + 月份范围 + 到账状态
		LambdaQueryWrapper<BeatPayroll> wrapper = new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getDeleted, false)
				.ge(monthFrom != null, BeatPayroll::getPayMonth, monthFrom)
				.le(monthTo != null, BeatPayroll::getPayMonth, monthTo)
				.eq(query.getReceived() != null, BeatPayroll::getReceived, query.getReceived());

		// 3. 应用排序规则（默认 payMonth,desc），再以 ID 升序保证分页稳定
		applyPayrollSort(wrapper, query.getSort());
		wrapper.orderByAsc(BeatPayroll::getId);

		Page<BeatPayroll> result = payrollMapper.selectPage(Page.of(query.getPage(), query.getSize()), wrapper);
		List<PayrollDTO> items = result.getRecords().stream()
				.map(syncWriteSupport::toPayrollDto)
				.toList();
		return PageResult.of(items, result.getCurrent(), result.getSize(), result.getTotal());
	}

	/**
	 * 分页查询通知。
	 * 支持按已读状态筛选；默认排除墓碑记录。
	 * 按产生时间倒序排列（最新通知在前），ID 升序保证分页顺序稳定。
	 *
	 * @param userId 用户 ID，用于数据权限隔离
	 * @param query  分页与已读状态筛选参数
	 * @return 分页结果
	 */
	@Override
	public PageResult<NotificationDTO> listNotifications(Long userId, NotificationQuery query) {
		LambdaQueryWrapper<BeatNotification> wrapper = new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId)
				.eq(BeatNotification::getDeleted, false)
				// 实体的 isRead 对应查询参数 read
				.eq(query.getRead() != null, BeatNotification::getIsRead, query.getRead())
				// 实体的 occurredAt 对应 DTO 的 createdAt（通知产生时间）
				.orderByDesc(BeatNotification::getOccurredAt)
				.orderByAsc(BeatNotification::getId);

		Page<BeatNotification> result = notificationMapper.selectPage(
				Page.of(query.getPage(), query.getSize()), wrapper);
		List<NotificationDTO> items = result.getRecords().stream()
				.map(syncWriteSupport::toNotificationDto)
				.toList();
		return PageResult.of(items, result.getCurrent(), result.getSize(), result.getTotal());
	}

	/**
	 * 校验日期范围参数的合法性。
	 * 当起始日期和结束日期均不为空时，要求起始日期不能晚于结束日期，
	 * 且日期跨度不能超过 366 天；任一日期为空时不进行范围校验。
	 *
	 * @param from 起始日期，可为空
	 * @param to   结束日期，可为空
	 * @throws BizException 当起始日期晚于结束日期，或日期范围超过 366 天时抛出
	 */
	private void validateDateRange(LocalDate from, LocalDate to) {
		if (from != null && to != null) {
			if (from.isAfter(to)) throw new BizException(ErrorCode.INVALID_PARAM, "dateFrom 不能晚于 dateTo");
			if (ChronoUnit.DAYS.between(from, to) > 366)
				throw new BizException(ErrorCode.INVALID_PARAM, "日期范围不能超过 366 天");
		}
	}

	/**
	 * 转义 LIKE 通配符，避免用户输入 % 或 _ 查出所有数据
	 */
	private String escapeLike(String s) {
		return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}

	/**
	 * 校验并归一化工资月份参数。
	 * 格式必须为 YYYY-MM（如 2026-10），解析失败说明格式非法，返回 10001；
	 * 参数为空或空白时返回 null（表示不参与筛选）。
	 *
	 * @param month 月份字符串，可为空
	 * @return 归一化后的月份字符串，参数为空时返回 null
	 * @throws BizException 月份格式非法时抛出
	 */
	private String normalizeMonth(String month) {
		if (month == null || month.isBlank()) {
			return null;
		}
		try {
			// YearMonth 严格解析：2026-1、2026-13 等都会抛 DateTimeParseException
			return YearMonth.parse(month.trim()).toString();
		} catch (DateTimeParseException e) {
			throw new BizException(ErrorCode.INVALID_PARAM, "月份格式应为 YYYY-MM");
		}
	}

	/**
	 * 排序参数解析结果：排序字段名 + 是否升序
	 */
	private record SortSpec(String field, boolean asc) {
	}

	/**
	 * 解析排序参数字符串（格式：字段名,asc|desc）。
	 * 各查询接口的排序字段白名单不同，但解析与校验规则一致，统一在此处理。
	 *
	 * @param sort 排序参数字符串，非空
	 * @return 解析结果
	 * @throws BizException 当排序参数格式错误时抛出 10001
	 */
	private SortSpec parseSort(String sort) {
		// 1. 解析排序参数（格式：字段名,asc|desc）
		String[] parts = sort.split(",");
		if (parts.length != 2) {
			throw new BizException(ErrorCode.INVALID_PARAM, "排序参数格式错误，应为 字段,asc|desc");
		}

		// 2. 判断是否为升序排序（不区分大小写）
		return new SortSpec(parts[0], "asc".equalsIgnoreCase(parts[1]));
	}

	/**
	 * 应用台账排序规则到查询条件构造器。
	 * 排序参数格式为 "字段名,方向"，例如 "payMonth,desc"；未指定时默认按工资月份降序（最新月份在前）。
	 * 支持的排序字段：payMonth、payDate、grossCents、netCents、updatedAt。
	 *
	 * @param wrapper 查询条件构造器
	 * @param sort    排序参数字符串，可为空
	 * @throws BizException 当排序参数格式错误或字段名不支持时抛出
	 */
	private void applyPayrollSort(LambdaQueryWrapper<BeatPayroll> wrapper, String sort) {
		// 1. 未指定排序参数时，默认按工资月份降序
		if (sort == null || sort.isBlank()) {
			wrapper.orderByDesc(BeatPayroll::getPayMonth);
			return;
		}

		// 2. 解析排序参数并按字段名应用排序规则
		SortSpec spec = parseSort(sort);
		switch (spec.field()) {
			case "payMonth" -> wrapper.orderBy(true, spec.asc(), BeatPayroll::getPayMonth);
			case "payDate" -> wrapper.orderBy(true, spec.asc(), BeatPayroll::getPayDate);
			case "grossCents" -> wrapper.orderBy(true, spec.asc(), BeatPayroll::getGrossCents);
			case "netCents" -> wrapper.orderBy(true, spec.asc(), BeatPayroll::getNetCents);
			case "updatedAt" -> wrapper.orderBy(true, spec.asc(), BeatPayroll::getUpdatedAt);
			default -> throw new BizException(ErrorCode.INVALID_PARAM, "不支持的排序字段");
		}
	}

	/**
	 * 应用排序规则到查询条件构造器。
	 * 排序参数格式为 "字段名,方向"，例如 "workDate,desc" 或 "totalEarnCents,asc"。
	 * 支持的排序字段包括：workDate、startAt、totalEarnCents、updatedAt。
	 *
	 * @param wrapper 查询条件构造器，用于添加排序规则
	 * @param sort    排序参数字符串，格式为 "字段名,asc|desc"，可为空
	 * @throws BizException 当排序参数格式错误或字段名不支持时抛出
	 */
	private void applySort(LambdaQueryWrapper<BeatWorkRecord> wrapper, String sort) {
		// 1. 未指定排序参数时，默认按工作日期降序排列（最新的记录在前）
		if (sort == null || sort.isBlank()) {
			wrapper.orderByDesc(BeatWorkRecord::getWorkDate);
			return;
		}

		// 2. 解析排序参数并按字段名应用排序规则
		SortSpec spec = parseSort(sort);
		switch (spec.field()) {
			case "workDate" -> wrapper.orderBy(true, spec.asc(), BeatWorkRecord::getWorkDate);             // 按工作日期排序
			case "startAt" -> wrapper.orderBy(true, spec.asc(), BeatWorkRecord::getStartAt);               // 按开始时间排序
			case "totalEarnCents" -> wrapper.orderBy(true, spec.asc(), BeatWorkRecord::getTotalEarnCents); // 按总收入排序
			case "updatedAt" -> wrapper.orderBy(true, spec.asc(), BeatWorkRecord::getUpdatedAt);           // 按更新时间排序
			default -> throw new BizException(ErrorCode.INVALID_PARAM, "不支持的排序字段");                  // 不支持的字段名
		}
	}
}
