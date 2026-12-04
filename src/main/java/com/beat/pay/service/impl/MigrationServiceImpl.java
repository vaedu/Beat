package com.beat.pay.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ChangeRejectedException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.converter.WorkRecordConverter;
import com.beat.pay.dto.migration.*;
import com.beat.pay.dto.record.*;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.entity.*;
import com.beat.pay.enums.*;
import com.beat.pay.mapper.*;
import com.beat.pay.model.EntityCounts;
import com.beat.pay.service.MigrationService;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.util.IdUtils;
import com.beat.pay.util.IdempotencyHelper;
import com.beat.pay.validator.SyncPayloadValidator;
import lombok.AllArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Service
@AllArgsConstructor
public class MigrationServiceImpl implements MigrationService {
	private BeatMigrationTaskMapper migrationTaskMapper;
	private SyncPayloadValidator payloadValidator;
	private SysUserMapper userMapper;
	private final IdempotencyHelper idempotencyHelper;
	private final BizProperties bizProps;
	private final SyncWriteSupport syncWriteSupport;
	private final BeatGoalMapper goalMapper;
	private final int BATCH_MAX_ITEMS = 100;
	private final BeatScheduleMapper scheduleMapper;
	private final BeatWorkRecordMapper recordMapper;
	private final BeatUserSettingsMapper settingsMapper;
	private final BeatNotificationMapper notificationMapper;
	private final BeatPayrollMapper payrollMapper;
	@Override
	@Transactional(rollbackFor = Exception.class)
	public MigrationTaskVO create(Long userId, String idemKey, MigrationCreateRequest req) {
		// 1. 校验设备是否已绑定到当前用户，未绑定则拒绝
		syncWriteSupport.chkDevice(userId, req.getDeviceId());
		// 2. 对用户行加锁，防止同一用户的并发互相干扰（特别是版本冲突检测）
		lockUser(userId);
		long now = System.currentTimeMillis();
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, MigrationTaskVO.class, () -> {
			BeatMigrationTask migrationTask = findTask(userId, req.getMigrationId());
			if (migrationTask != null) {
				return BeanUtil.copyProperties(migrationTask, MigrationTaskVO.class);
			}
			Long count = migrationTaskMapper.selectCount(new LambdaQueryWrapper<BeatMigrationTask>()
					.eq(BeatMigrationTask::getUserId, userId)
					.ne(BeatMigrationTask::getMigrationId, req.getMigrationId())
					.in(BeatMigrationTask::getStatus, MigrationStatus.CREATED, MigrationStatus.UPLOADING)
					.gt(BeatMigrationTask::getExpiresAt, now)
			);
			if (count > 0) {
				throw new BizException(ErrorCode.MIGRATION_STATE_INVALID);
			}
			EntityCounts expectedCounts = req.getExpectedCounts();
			if (expectedCounts == null) {
				throw new BizException(ErrorCode.INVALID_PARAM);
			}
			EntityCounts entityCounts = normalizeCounts(expectedCounts);
			BeatMigrationTask mig = new BeatMigrationTask();
			mig.setMigrationId(req.getMigrationId());
			mig.setUserId(userId);
			mig.setDeviceId(req.getDeviceId());
			mig.setAppVersion(req.getAppVersion());
			mig.setSchemaVersion(req.getSchemaVersion());
			mig.setStatus(MigrationStatus.CREATED);
			mig.setExpectedCounts(entityCounts);
			mig.setReceivedCounts(emptyCounts());
			mig.setAcceptedCount(0);
			mig.setDedupedCount(0);
			mig.setConflictCopyCount(0);
			mig.setLastBatchNo(0);
			mig.setTotalDurationMs(0L);
			mig.setTotalEarnCents(0L);
			mig.setExpiresAt(now + Duration.ofDays(bizProps.getMigration().getTaskTtlDays()).toMillis());
			try {
				migrationTaskMapper.insert(mig);
			} catch (DuplicateKeyException e) {
				throw new BizException(ErrorCode.INVALID_PARAM, "任务 id 不可用");
			}
			BeatMigrationTask task = migrationTaskMapper.selectOne(new LambdaQueryWrapper<BeatMigrationTask>()
					.eq(BeatMigrationTask::getMigrationId, mig.getMigrationId())
					.eq(BeatMigrationTask::getUserId, userId)
			);
			return BeanUtil.copyProperties(task, MigrationTaskVO.class);
		});
	}

	private void lockUser(Long userId) {
		userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
				.eq(SysUser::getId, userId)
				.last("FOR UPDATE"));
	}

	private BeatMigrationTask findTask(Long userId, String migrationId) {
		return migrationTaskMapper.selectOne(new LambdaQueryWrapper<BeatMigrationTask>()
				.eq(BeatMigrationTask::getUserId, userId)
				.eq(BeatMigrationTask::getMigrationId, migrationId));
	}

	/**
	 * 规整并校验预期数量：只取前 7 项，null 按 0，负数或超上限就拒绝
	 */
	private EntityCounts normalizeCounts(EntityCounts src) {
		if (src == null) {
			throw new BizException(ErrorCode.INVALID_PARAM, "expectedCounts 不能为空");
		}
		EntityCounts r = new EntityCounts();
		r.setSettings(check(src.getSettings()));
		r.setWorkRecords(check(src.getWorkRecords()));
		r.setSegments(check(src.getSegments()));
		r.setGoals(check(src.getGoals()));
		r.setSchedules(check(src.getSchedules()));
		r.setPayrolls(check(src.getPayrolls()));
		r.setNotifications(check(src.getNotifications()));
		return r;
	}

	private int check(Integer v) {
		int n = v == null ? 0 : v;
		int MAX_COUNT = 100000;
		if (n < 0 || n > MAX_COUNT) {
			throw new BizException(ErrorCode.INVALID_PARAM, "数量超出范围");
		}
		return n;
	}

	private static EntityCounts emptyCounts() {
		EntityCounts received = new EntityCounts();
		received.setSettings(0);
		received.setWorkRecords(0);
		received.setSegments(0);
		received.setGoals(0);
		received.setSchedules(0);
		received.setPayrolls(0);
		received.setNotifications(0);
		return received;
	}

	@Override
	@Transactional(rollbackFor = Exception.class)
	public MigrationBatchResult submitBatch(Long userId, String idemKey, String migrationId,
	                                        MigrationBatchRequest req) {
		long now = System.currentTimeMillis();
		lockUser(userId);
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, MigrationBatchResult.class, () -> {
			BeatMigrationTask task = findTask(userId, migrationId);
			if (task == null || task.getExpiresAt() <= now) {
				throw new BizException(ErrorCode.MIGRATION_NOT_FOUND);
			}
			if (task.getStatus() != MigrationStatus.CREATED && task.getStatus() != MigrationStatus.UPLOADING) {
				throw new BizException(ErrorCode.MIGRATION_STATE_INVALID);
			}
			if (req.getItems().isEmpty() || req.getItems().size() > BATCH_MAX_ITEMS) {
				throw new BizException(ErrorCode.INVALID_PARAM);
			}
			if (!Objects.equals(req.getBatchNo(), task.getLastBatchNo() + 1)) {
				throw new BizException(ErrorCode.MIGRATION_STATE_INVALID);
			}
			BatchStats stats = new BatchStats();
			for (MigrationItem item : req.getItems()) {
				SyncChange change = toChange(item);           // 包装成临时 SyncChange
				try {
					Object parsed = payloadValidator.validateAndParse(change);   // 第 1 步：校验
					Outcome outcome = switch (item.getEntityType()) {            // 第 2 步：分发
						case GOAL -> migrateGoal(userId, task, change, (GoalDTO) parsed, now);
						case SCHEDULE -> migrateSchedule(userId, task, change, (ScheduleDTO) parsed, now);
						case PAYROLL -> migratePayroll(userId, task, change, (PayrollDTO) parsed, now);
						case NOTIFICATION -> migrateNotification(userId, task, change, (NotificationDTO) parsed, now);
						case SETTINGS -> migrateSettings(userId, task, change, (SettingsDTO) parsed, now);
						case WORK_RECORD -> migrateWorkRecord(userId, task, change, (WorkRecordDTO) parsed, now);
					};
					if (outcome != null) {
						tally(stats, item, parsed, outcome);                         // 第 3 步：计数
					}
				} catch (ChangeRejectedException e) {                            // 第 4 步：单条拒绝
					RejectedItem r = new RejectedItem();
					r.setEntityId(item.getEntityId());
					r.setReason(e.getMessage());
					stats.rejected.add(r);
				}
			}
			BeatMigrationTask upd = new BeatMigrationTask();
			upd.setReceivedCounts(addCounts(task.getReceivedCounts(), stats.received));
			upd.setAcceptedCount(task.getAcceptedCount() + stats.accepted);
			upd.setDedupedCount(task.getDedupedCount() + stats.deduplicated);
			upd.setConflictCopyCount(task.getConflictCopyCount() + stats.conflictCopies);
			upd.setTotalDurationMs(task.getTotalDurationMs() + stats.durationMs);
			upd.setTotalEarnCents(task.getTotalEarnCents() + stats.earnCents);
			upd.setLastBatchNo(req.getBatchNo());
			upd.setStatus(MigrationStatus.UPLOADING);

			int rows = migrationTaskMapper.update(upd, new LambdaUpdateWrapper<BeatMigrationTask>()
					.eq(BeatMigrationTask::getMigrationId, migrationId)
					.eq(BeatMigrationTask::getUserId, userId));
			if (rows != 1) {
				throw new IllegalStateException("更新迁移任务失败 migrationId=" + migrationId);
			}
			BeatMigrationTask newTask = findTask(userId, migrationId);
			MigrationBatchResult result = new MigrationBatchResult();
			result.setBatchNo(req.getBatchNo());
			result.setAccepted(stats.accepted);
			result.setDeduplicated(stats.deduplicated);
			result.setConflictCopies(stats.conflictCopies);
			result.setRejected(stats.rejected);
			result.setTask(BeanUtil.copyProperties(newTask, MigrationTaskVO.class));
			return result;

		});
	}

	private Outcome migrateWorkRecord(Long userId, BeatMigrationTask task, SyncChange change,
	                                  WorkRecordDTO dto, long now) {
		String id = change.getEntityId();

		// 1. id 被别的用户占用：拒绝（必须最先做，且只找别人的行）
		if (recordMapper.selectCount(new LambdaQueryWrapper<BeatWorkRecord>()
				.ne(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getId, id)) > 0) {
			throw new ChangeRejectedException(ErrorCode.INVALID_PARAM, "实体 id 不可用");
		}

		// 2. 同用户同 id（含墓碑）
		BeatWorkRecord current = recordMapper.selectOne(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getId, id));
		if (current != null) {
			if (Boolean.TRUE.equals(current.getDeleted()) || sameFingerprint(current, dto)) {
				return Outcome.DEDUPED;
			}
			// 内容不同：保留双方，生成冲突副本（分段换新 id，所以不需要 checkSegmentIds）
			String copyId = IdUtils.uuid();
			BeatWorkRecord copy = buildRecord(userId, task, change, dto, copyId, now);
			copy.setConflictOf(id);
			recordMapper.insert(copy);
			List<BeatWorkSegment> segs = syncWriteSupport.insertSegments(userId, copyId, dto.getSegments(), true);
			// 日志 entityId 是副本的新 id
			syncWriteSupport.saveChangeLog(userId, change, copyId, SyncOp.UPSERT, 1,
					task.getDeviceId(), WorkRecordConverter.toDto(copy, segs));
			return Outcome.CONFLICT_COPY;
		}

		// 3. id 不同但指纹相同
		if (recordMapper.selectCount(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getDeleted, false)
				.eq(BeatWorkRecord::getWorkDate, dto.getWorkDate())
				.eq(BeatWorkRecord::getStartAt, dto.getStartAt())
				.eq(BeatWorkRecord::getEndAt, dto.getEndAt())
				.eq(BeatWorkRecord::getDurationMs, dto.getDurationMs())) > 0) {
			return Outcome.DEDUPED;
		}

		// 4. 新增：先预检分段 id，再写库
		syncWriteSupport.checkSegmentIds(userId, id, dto.getSegments());
		BeatWorkRecord record = buildRecord(userId, task, change, dto, id, now);
		recordMapper.insert(record);
		List<BeatWorkSegment> segs = syncWriteSupport.insertSegments(userId, id, dto.getSegments(), false);
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1,
				task.getDeviceId(), WorkRecordConverter.toDto(record, segs));
		return Outcome.ACCEPTED;
	}

	/**
	 * 新增和冲突副本共用的实体构造
	 */
	private BeatWorkRecord buildRecord(Long userId, BeatMigrationTask task, SyncChange change,
	                                   WorkRecordDTO dto, String recordId, long now) {
		BeatWorkRecord r = BeanUtil.copyProperties(dto, BeatWorkRecord.class,
				"updatedAt", "conflictOf", "version", "deleted");
		r.setId(recordId);
		r.setUserId(userId);
		r.setSource(WorkSource.MIGRATION);
		if (r.getCrossDay() == null) r.setCrossDay(false);
		syncWriteSupport.fillSyncMeta(r, change.getClientUpdatedAt(), task.getDeviceId(), now);
		return r;
	}

	private Outcome migrateSettings(Long userId, BeatMigrationTask task, SyncChange change,
	                                SettingsDTO dto, long now) {
		if (settingsMapper.selectById(userId) != null) {
			return Outcome.DEDUPED;                      // 云端优先
		}
		BeatUserSettings s = syncWriteSupport.buildSettings(dto);
		s.setUserId(userId);
		s.setVersion(1);
		s.setClientUpdatedAt(change.getClientUpdatedAt() != null ? change.getClientUpdatedAt() : now);
		s.setOriginDeviceId(task.getDeviceId());
		settingsMapper.insert(s);
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1,
				task.getDeviceId(), syncWriteSupport.toSettingsDto(s));
		return Outcome.ACCEPTED;
	}

	private Outcome migrateNotification(Long userId, BeatMigrationTask task, SyncChange change,
	                                    NotificationDTO dto, long now) {
		String id = change.getEntityId();
		if (notificationMapper.selectCount(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId)
				.eq(BeatNotification::getId, id)) > 0) {
			return Outcome.DEDUPED;
		}
		if (NotificationType.GOAL_ACHIEVED == dto.getType() && dto.getGoalId() != null) {
			if (notificationMapper.selectCount(new LambdaQueryWrapper<BeatNotification>()
					.eq(BeatNotification::getUserId, userId)
					.eq(BeatNotification::getGoalId, dto.getGoalId())
					.eq(BeatNotification::getType, NotificationType.GOAL_ACHIEVED)
					.eq(BeatNotification::getDeleted, false)) > 0) {
				return Outcome.DEDUPED;
			}
		}
		// 走到这里自己名下没有这个 id，库里还有就一定是别人的
		if (notificationMapper.selectById(id) != null) {
			throw new ChangeRejectedException(ErrorCode.INVALID_PARAM, "实体 id 不可用");
		}
		BeatNotification n = new BeatNotification();
		n.setId(id);
		n.setUserId(userId);
		n.setType(dto.getType());
		n.setTitle(dto.getTitle());
		n.setContent(dto.getContent());
		n.setGoalId(dto.getGoalId());
		n.setOccurredAt(dto.getCreatedAt());
		n.setIsRead(Boolean.TRUE.equals(dto.getRead()));
		syncWriteSupport.fillSyncMeta(n, change.getClientUpdatedAt(), task.getDeviceId(), now);
		notificationMapper.insert(n);
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1, task.getDeviceId(),
				syncWriteSupport.toNotificationDto(syncWriteSupport.reloadNotification(userId, id)));
		return Outcome.ACCEPTED;
	}

	private boolean sameFingerprint(BeatWorkRecord r, WorkRecordDTO d) {
		return Objects.equals(r.getWorkDate(), d.getWorkDate())
				&& Objects.equals(r.getStartAt(), d.getStartAt())
				&& Objects.equals(r.getEndAt(), d.getEndAt())
				&& Objects.equals(r.getDurationMs(), d.getDurationMs());
	}

	private Outcome migratePayroll(Long userId, BeatMigrationTask task, SyncChange change,
	                               PayrollDTO dto, long now) {
		String id = change.getEntityId();
		if (payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getId, id)) > 0) {
			return Outcome.DEDUPED;
		}
		if (payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getPayMonth, dto.getPayMonth())
				.eq(BeatPayroll::getDeleted, false)) > 0) {
			return Outcome.DEDUPED;
		}
		if (payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getId, id)) > 0) {
			throw new ChangeRejectedException(ErrorCode.INVALID_PARAM, "实体 id 不可用");
		}
		BeatPayroll p = new BeatPayroll();
		p.setId(id);
		p.setUserId(userId);
		p.setPayMonth(dto.getPayMonth());
		p.setPayDate(dto.getPayDate());
		p.setGrossCents(dto.getGrossCents());
		p.setNetCents(dto.getNetCents());
		p.setReceived(Boolean.TRUE.equals(dto.getReceived()));
		p.setNote(dto.getNote());
		syncWriteSupport.fillSyncMeta(p, change.getClientUpdatedAt(), task.getDeviceId(), now);   // 必须在 insert 之前
		payrollMapper.insert(p);
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1, task.getDeviceId(),
				syncWriteSupport.toPayrollDto(syncWriteSupport.reloadPayroll(userId, id)));
		return Outcome.ACCEPTED;
	}


	private SyncChange toChange(MigrationItem item) {
		SyncChange c = new SyncChange();
		c.setChangeId(IdUtils.uuid());            // 迁移不使用，仅异常信息会用到
		c.setEntityType(item.getEntityType());
		c.setEntityId(item.getEntityId());
		c.setOp(SyncOp.UPSERT);
		c.setBaseVersion(0);
		c.setClientUpdatedAt(item.getClientUpdatedAt());
		c.setPayload(item.getPayload());
		return c;
	}

	private void tally(BatchStats s, MigrationItem item, Object parsed, Outcome o) {
		switch (o) {
			case ACCEPTED -> s.accepted++;
			case DEDUPED -> s.deduplicated++;
			case CONFLICT_COPY -> s.conflictCopies++;
		}
		switch (item.getEntityType()) {          // 按类型累加 received
			case SETTINGS -> s.received.setSettings(s.received.getSettings() + 1);
			case GOAL -> s.received.setGoals(s.received.getGoals() + 1);
			case SCHEDULE -> s.received.setSchedules(s.received.getSchedules() + 1);
			case PAYROLL -> s.received.setPayrolls(s.received.getPayrolls() + 1);
			case NOTIFICATION -> s.received.setNotifications(s.received.getNotifications() + 1);
			case WORK_RECORD -> {
				WorkRecordDTO w = (WorkRecordDTO) parsed;
				s.received.setWorkRecords(s.received.getWorkRecords() + 1);
				s.received.setSegments(s.received.getSegments() + w.getSegments().size());
				s.durationMs += w.getDurationMs();
				s.earnCents += w.getTotalEarnCents();
			}
		}
	}

	private Outcome migrateGoal(Long userId, BeatMigrationTask task, SyncChange change,
	                            GoalDTO dto, long now) {
		String id = change.getEntityId();

		//  同用户同 id（含墓碑）：跳过
		if (goalMapper.selectCount(new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getUserId, userId).eq(BeatGoal::getId, id)) > 0) {
			return Outcome.DEDUPED;
		}
		//  指纹相同（未删除）：跳过。targetDate 为空要用 isNull
		LambdaQueryWrapper<BeatGoal> fp = new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getUserId, userId)
				.eq(BeatGoal::getDeleted, false)
				.eq(BeatGoal::getName, dto.getName())
				.eq(BeatGoal::getTargetAmountCents, dto.getTargetAmountCents());
		if (dto.getTargetDate() == null) fp.isNull(BeatGoal::getTargetDate);
		else fp.eq(BeatGoal::getTargetDate, dto.getTargetDate());
		if (goalMapper.selectCount(fp) > 0) return Outcome.DEDUPED;

		// id 被别的用户占用：拒绝（文案和 push 一致，不透露归属）
		if (goalMapper.selectCount(new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getId, id)) > 0) {
			throw new ChangeRejectedException(ErrorCode.INVALID_PARAM, "实体 id 不可用");
		}
		// 插入并写日志
		BeatGoal goal = BeanUtil.copyProperties(dto, BeatGoal.class, "updatedAt", "version", "deleted");
		goal.setId(id);                                  // 以 entityId 为准
		goal.setUserId(userId);
		syncWriteSupport.fillSyncMeta(goal, change.getClientUpdatedAt(), task.getDeviceId(), now);
		goalMapper.insert(goal);
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1, task.getDeviceId(),
				syncWriteSupport.toGoalDto(syncWriteSupport.reload(userId, id)));
		return Outcome.ACCEPTED;
	}

	private Outcome migrateSchedule(Long userId, BeatMigrationTask task, SyncChange change, ScheduleDTO dto,
	                                long now) {
		LocalDate date = dto.getDate();
		Long count = scheduleMapper.selectCount(new LambdaQueryWrapper<BeatSchedule>()
				.eq(BeatSchedule::getScheduleDate, date)
				.eq(BeatSchedule::getUserId, userId));
		if (count > 0) {
			return Outcome.DEDUPED;
		}
		BeatSchedule schedule = new BeatSchedule();
		schedule.setUserId(userId);
		schedule.setScheduleDate(dto.getDate());
		schedule.setShift(dto.getShift());
		syncWriteSupport.fillSyncMeta(schedule, change.getClientUpdatedAt(), task.getDeviceId(), now);
		scheduleMapper.insert(schedule);
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1, task.getDeviceId(),
				syncWriteSupport.toScheduleDto(syncWriteSupport.reloadSchedule(userId, date)));
		return Outcome.ACCEPTED;
	}

	@Override
	public MigrationTaskVO get(Long userId, String migrationId) {
		BeatMigrationTask task = findTask(userId, migrationId);   // 按 user_id + migration_id 查
		if (task == null) {
			throw new BizException(ErrorCode.MIGRATION_NOT_FOUND);
		}
		if (task.getExpiresAt() <= System.currentTimeMillis()
				&& task.getStatus() != MigrationStatus.COMPLETED) {
			throw new BizException(ErrorCode.MIGRATION_NOT_FOUND);
		}
		return BeanUtil.copyProperties(task, MigrationTaskVO.class);
	}

	@Override
	@Transactional(rollbackFor = Exception.class)
	public MigrationCommitResult commit(Long userId, String idemKey, String migrationId, MigrationCommitRequest req) {
		lockUser(userId);
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, MigrationCommitResult.class,
				() -> {
			BeatMigrationTask task = findTask(userId, migrationId);
			long now = System.currentTimeMillis();
			if (task == null || (task.getExpiresAt() <= now && task.getStatus() != MigrationStatus.COMPLETED)) {
				throw new BizException(ErrorCode.MIGRATION_NOT_FOUND);
			}
			if (task.getStatus() == MigrationStatus.COMPLETED) {
				return buildCompletedResult(userId, task);
			}
			if (task.getStatus() != MigrationStatus.CREATED && task.getStatus() != MigrationStatus.UPLOADING) {
				throw new BizException(ErrorCode.MIGRATION_STATE_INVALID);
			}

			EntityCounts expected = normalizeCounts(req.getExpectedCounts());
			EntityCounts received = task.getReceivedCounts() != null ? task.getReceivedCounts() : emptyCounts();
			List<String> mismatches = new ArrayList<>();
			diff(mismatches, "设置", expected.getSettings(), received.getSettings());
			diff(mismatches, "工时记录", expected.getWorkRecords(), received.getWorkRecords());
			diff(mismatches, "分段", expected.getSegments(), received.getSegments());
			diff(mismatches, "目标", expected.getGoals(), received.getGoals());
			diff(mismatches, "排班", expected.getSchedules(), received.getSchedules());
			diff(mismatches, "台账", expected.getPayrolls(), received.getPayrolls());
			diff(mismatches, "通知", expected.getNotifications(), received.getNotifications());

			Totals totals = req.getTotals();
			if (totals != null) {
				if (totals.getTotalDurationMs() != null) {
					long actualDuration = task.getTotalDurationMs() != null ? task.getTotalDurationMs() : 0L;
					if (!Objects.equals(totals.getTotalDurationMs(), actualDuration)) {
						mismatches.add("记录总时长：预期 " + totals.getTotalDurationMs() + "，实际收到 " + actualDuration);
					}
				}
				if (totals.getTotalEarnCents() != null) {
					long actualEarn = task.getTotalEarnCents() != null ? task.getTotalEarnCents() : 0L;
					if (!Objects.equals(totals.getTotalEarnCents(), actualEarn)) {
						mismatches.add("记录总金额：预期 " + totals.getTotalEarnCents() + "，实际收到 " + actualEarn);
					}
				}
			}

			if (!mismatches.isEmpty()) {
				String reason = String.join("；", mismatches);
				if (reason.length() > 500) {
					reason = reason.substring(0, 500);
				}
				BeatMigrationTask upd = new BeatMigrationTask();
				upd.setStatus(MigrationStatus.FAILED);
				upd.setFailureReason(reason);
				int rows = migrationTaskMapper.update(upd, new LambdaUpdateWrapper<BeatMigrationTask>()
						.eq(BeatMigrationTask::getMigrationId, migrationId)
						.eq(BeatMigrationTask::getUserId, userId));
				if (rows != 1) {
					throw new IllegalStateException("更新迁移任务失败 migrationId=" + migrationId);
				}
				BeatMigrationTask failedTask = findTask(userId, migrationId);
				MigrationCommitResult result = new MigrationCommitResult();
				result.setStatus(MigrationStatus.FAILED);
				result.setTask(BeanUtil.copyProperties(failedTask, MigrationTaskVO.class));
				result.setMismatches(mismatches);
				return result;
			}

			BeatMigrationTask upd = new BeatMigrationTask();
			upd.setStatus(MigrationStatus.COMPLETED);
			int rows = migrationTaskMapper.update(upd, new LambdaUpdateWrapper<BeatMigrationTask>()
					.eq(BeatMigrationTask::getMigrationId, migrationId)
					.eq(BeatMigrationTask::getUserId, userId));
			if (rows != 1) {
				throw new IllegalStateException("更新迁移任务失败 migrationId=" + migrationId);
			}
			return buildCompletedResult(userId, findTask(userId, migrationId));
		});
	}

	private MigrationCommitResult buildCompletedResult(Long userId, BeatMigrationTask task) {
		MigrationCommitResult result = new MigrationCommitResult();
		result.setStatus(MigrationStatus.COMPLETED);
		result.setTask(BeanUtil.copyProperties(task, MigrationTaskVO.class));
		result.setServerCounts(syncWriteSupport.countEntities(userId));
		result.setMismatches(new ArrayList<>());
		result.setSyncCursor(syncWriteSupport.maxCursor(userId));
		return result;
	}

	private static class BatchStats {
		int accepted, deduplicated, conflictCopies;
		List<RejectedItem> rejected = new ArrayList<>();
		EntityCounts received = emptyCounts();   // 本批各类型收到的条数（含去重、冲突副本）
		long durationMs, earnCents;              // 本批工时记录的游客总和
	}

	private EntityCounts addCounts(EntityCounts a, EntityCounts b) {
		EntityCounts r = new EntityCounts();
		r.setSettings(n(a == null ? null : a.getSettings()) + n(b.getSettings()));
		r.setWorkRecords(n(a == null ? null : a.getWorkRecords()) + n(b.getWorkRecords()));
		r.setSegments(n(a == null ? null : a.getSegments()) + n(b.getSegments()));
		r.setGoals(n(a == null ? null : a.getGoals()) + n(b.getGoals()));
		r.setSchedules(n(a == null ? null : a.getSchedules()) + n(b.getSchedules()));
		r.setPayrolls(n(a == null ? null : a.getPayrolls()) + n(b.getPayrolls()));
		r.setNotifications(n(a == null ? null : a.getNotifications()) + n(b.getNotifications()));
		return r;
	}

	/**
	 * 将给定的整数对象转换为基本类型整数值。
	 * 如果参数为 null，则返回 0。
	 *
	 * @param v 要转换的整数对象，可以为 null
	 * @return 参数对应的整数值；如果参数为 null，则返回 0
	 */
	private int n(Integer v) {
		return v == null ? 0 : v;
	}

	private void diff(List<String> out, String name, Integer expected, Integer received) {
		if (!Objects.equals(n(expected), n(received))) {
			out.add(name + "：预期 " + n(expected) + "，实际收到 " + n(received));
		}
	}
}
