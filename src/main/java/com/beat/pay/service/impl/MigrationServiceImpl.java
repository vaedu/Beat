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
		// 1. 对用户行加锁，防止同一用户的并发互相干扰（特别是版本冲突检测）
		syncWriteSupport.lockUser(userId);
		// 2. 校验设备是否已绑定到当前用户，未绑定则拒绝
		syncWriteSupport.chkDevice(userId, req.getDeviceId());
		long now = System.currentTimeMillis();
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, MigrationTaskVO.class, () -> {
			// 3. 幂等重试：该迁移任务已存在则直接返回已有任务
			BeatMigrationTask migrationTask = findTask(userId, req.getMigrationId());
			if (migrationTask != null) {
				return BeanUtil.copyProperties(migrationTask, MigrationTaskVO.class);
			}
			// 4. 同一用户同一时间只允许有一个未完成的迁移任务
			Long count = migrationTaskMapper.selectCount(new LambdaQueryWrapper<BeatMigrationTask>()
					.eq(BeatMigrationTask::getUserId, userId)
					.ne(BeatMigrationTask::getMigrationId, req.getMigrationId())
					.in(BeatMigrationTask::getStatus, MigrationStatus.CREATED, MigrationStatus.UPLOADING)
					.gt(BeatMigrationTask::getExpiresAt, now)
			);
			if (count > 0) {
				throw new BizException(ErrorCode.MIGRATION_STATE_INVALID);
			}
			// 5. 校验并规整客户端上报的预期实体数量
			EntityCounts expectedCounts = req.getExpectedCounts();
			if (expectedCounts == null) {
				throw new BizException(ErrorCode.INVALID_PARAM);
			}
			EntityCounts entityCounts = normalizeCounts(expectedCounts);
			// 6. 构造迁移任务：状态 CREATED，接收数初始为 0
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
				// 7. 插入任务；唯一键冲突说明该 migrationId 已被占用
				migrationTaskMapper.insert(mig);
			} catch (DuplicateKeyException e) {
				throw new BizException(ErrorCode.INVALID_PARAM, "任务 id 不可用");
			}
			// 8. 回查数据库中的任务并转成 VO 返回
			BeatMigrationTask task = migrationTaskMapper.selectOne(new LambdaQueryWrapper<BeatMigrationTask>()
					.eq(BeatMigrationTask::getMigrationId, mig.getMigrationId())
					.eq(BeatMigrationTask::getUserId, userId)
			);
			return BeanUtil.copyProperties(task, MigrationTaskVO.class);
		});
	}

	private BeatMigrationTask findTask(Long userId, String migrationId) {
		// 按 用户 + 迁移任务 ID 查询，保证只能操作自己的任务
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
		// 1. null 按 0 处理，负数或超过上限都视为非法
		int n = v == null ? 0 : v;
		int MAX_COUNT = 100000;
		if (n < 0 || n > MAX_COUNT) {
			throw new BizException(ErrorCode.INVALID_PARAM, "数量超出范围");
		}
		return n;
	}

	private static EntityCounts emptyCounts() {
		// 7 类实体数量全部置 0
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
		// 1. 单批条数不能超过配置上限
		int max = bizProps.getMigration().getBatchMaxItems();
		if (req.getItems().size() > max) {          // 字段名以 MigrationBatchRequest 为准
			throw new BizException(ErrorCode.PAYLOAD_TOO_LARGE);
		}
		long now = System.currentTimeMillis();
		// 2. 对用户行加锁，串行化同一用户的并发批次上传
		syncWriteSupport.lockUser(userId);
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, MigrationBatchResult.class, () -> {
			// 3. 加载任务，不存在或已过期返回 MIGRATION_NOT_FOUND
			BeatMigrationTask task = findTask(userId, migrationId);
			if (task == null || task.getExpiresAt() <= now) {
				throw new BizException(ErrorCode.MIGRATION_NOT_FOUND);
			}
			// 4. 只有 CREATED / UPLOADING 状态可以继续上传
			if (task.getStatus() != MigrationStatus.CREATED && task.getStatus() != MigrationStatus.UPLOADING) {
				throw new BizException(ErrorCode.MIGRATION_STATE_INVALID);
			}
			// 5. 本批条目必须非空且不超过固定上限
			if (req.getItems().isEmpty() || req.getItems().size() > BATCH_MAX_ITEMS) {
				throw new BizException(ErrorCode.INVALID_PARAM);
			}
			// 6. 批次号必须严格递增，防止跳批或重复上传
			if (!Objects.equals(req.getBatchNo(), task.getLastBatchNo() + 1)) {
				throw new BizException(ErrorCode.MIGRATION_STATE_INVALID);
			}
			// 7. 逐条处理本批数据并累计统计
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
						default -> throw new ChangeRejectedException(ErrorCode.INVALID_PARAM, "暂不支持的实体类型：" + change.getEntityType());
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
			// 8. 把本批统计累加到任务的累计计数上，并推进批次号与状态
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
			// 更新行数不为 1 属于异常状态，回滚本批
			if (rows != 1) {
				throw new IllegalStateException("更新迁移任务失败 migrationId=" + migrationId);
			}
			// 9. 回查最新任务，组装并返回本批处理结果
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

		// 2. 查同用户同 id 的记录（墓碑也要查出来，用于判重）
		BeatWorkRecord current = recordMapper.selectOne(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getId, id));
		if (current != null) {
			// 2.1 已是墓碑，或内容指纹完全相同：视为重复，直接跳过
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

		// 3. id 不同但内容指纹相同：同样视为重复
		if (recordMapper.selectCount(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getDeleted, false)
				.eq(BeatWorkRecord::getWorkDate, dto.getWorkDate())
				.eq(BeatWorkRecord::getStartAt, dto.getStartAt())
				.eq(BeatWorkRecord::getEndAt, dto.getEndAt())
				.eq(BeatWorkRecord::getDurationMs, dto.getDurationMs())) > 0) {
			return Outcome.DEDUPED;
		}

		// 4. 新增：先预检分段 id 是否被非法占用，再写主记录、分段和变更日志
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
		// 1. 拷贝 DTO 字段，同步元数据（版本/删除标记等）由服务端生成
		BeatWorkRecord r = BeanUtil.copyProperties(dto, BeatWorkRecord.class,
				"updatedAt", "conflictOf", "version", "deleted");
		// 2. 主键、归属用户、来源统一由服务端指定
		r.setId(recordId);
		r.setUserId(userId);
		r.setSource(WorkSource.MIGRATION);
		// 3. 跨天标记为空时默认 false
		if (r.getCrossDay() == null) r.setCrossDay(false);
		// 4. 填充同步元数据（客户端更新时间、来源设备、服务端更新时间）
		syncWriteSupport.fillSyncMeta(r, change.getClientUpdatedAt(), task.getDeviceId(), now);
		return r;
	}

	private Outcome migrateSettings(Long userId, BeatMigrationTask task, SyncChange change,
	                                SettingsDTO dto, long now) {
		// 1. 云端已有设置则以云端为准，忽略迁移上来的设置
		if (settingsMapper.selectById(userId) != null) {
			return Outcome.DEDUPED;                      // 云端优先
		}
		// 2. 构造设置实体并补齐归属与同步元数据
		BeatUserSettings s = syncWriteSupport.buildSettings(dto);
		s.setUserId(userId);
		s.setVersion(1);
		s.setClientUpdatedAt(change.getClientUpdatedAt() != null ? change.getClientUpdatedAt() : now);
		s.setOriginDeviceId(task.getDeviceId());
		// 3. 插入设置并记录变更日志
		settingsMapper.insert(s);
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1,
				task.getDeviceId(), syncWriteSupport.toSettingsDto(s));
		return Outcome.ACCEPTED;
	}

	private Outcome migrateNotification(Long userId, BeatMigrationTask task, SyncChange change,
	                                    NotificationDTO dto, long now) {
		String id = change.getEntityId();
		// 1. 同用户同 id 已存在：视为重复
		if (notificationMapper.selectCount(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId)
				.eq(BeatNotification::getId, id)) > 0) {
			return Outcome.DEDUPED;
		}
		// 2. 目标达成通知按 goalId 去重：同一目标只保留一条未删除的通知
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
		// 3. 构造通知实体并填充同步元数据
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
		// 4. 插入通知并记录变更日志（回查后写入日志内容）
		notificationMapper.insert(n);
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1, task.getDeviceId(),
				syncWriteSupport.toNotificationDto(syncWriteSupport.reloadNotification(userId, id)));
		return Outcome.ACCEPTED;
	}

	// 工作日期、开始、结束、时长四者全等即视为同一条记录
	private boolean sameFingerprint(BeatWorkRecord r, WorkRecordDTO d) {
		return Objects.equals(r.getWorkDate(), d.getWorkDate())
				&& Objects.equals(r.getStartAt(), d.getStartAt())
				&& Objects.equals(r.getEndAt(), d.getEndAt())
				&& Objects.equals(r.getDurationMs(), d.getDurationMs());
	}

	private Outcome migratePayroll(Long userId, BeatMigrationTask task, SyncChange change,
	                               PayrollDTO dto, long now) {
		String id = change.getEntityId();
		// 1. 同用户同 id 已存在：视为重复
		if (payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getId, id)) > 0) {
			return Outcome.DEDUPED;
		}
		// 2. 同一工资月份已有未删除台账：视为重复，避免一个月两条
		if (payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getPayMonth, dto.getPayMonth())
				.eq(BeatPayroll::getDeleted, false)) > 0) {
			return Outcome.DEDUPED;
		}
		// 3. 自己名下没有这个 id，但库里存在：说明被其他用户占用，拒绝
		if (payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getId, id)) > 0) {
			throw new ChangeRejectedException(ErrorCode.INVALID_PARAM, "实体 id 不可用");
		}
		// 4. 构造台账实体并填充同步元数据
		BeatPayroll p = new BeatPayroll();
		BeanUtil.copyProperties(dto, p,"received","id","userId");
		p.setId(id);
		p.setUserId(userId);
		p.setReceived(Boolean.TRUE.equals(dto.getReceived()));
		syncWriteSupport.fillSyncMeta(p, change.getClientUpdatedAt(), task.getDeviceId(), now);   // 必须在 insert 之前
		// 5. 插入台账并记录变更日志
		payrollMapper.insert(p);
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1, task.getDeviceId(),
				syncWriteSupport.toPayrollDto(syncWriteSupport.reloadPayroll(userId, id)));
		return Outcome.ACCEPTED;
	}


	private SyncChange toChange(MigrationItem item) {
		// 把迁移条目包装成一条临时同步变更，以便复用同步的校验与日志逻辑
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
		// 1. 按处理结果累加 接受/去重/冲突副本 计数
		switch (o) {
			case ACCEPTED -> s.accepted++;
			case DEDUPED -> s.deduplicated++;
			case CONFLICT_COPY -> s.conflictCopies++;
		}
		// 2. 按实体类型累加接收数；工时记录还要额外累加分段数、时长与金额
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
		// 1. 同一用户同一天的排班已存在：视为重复
		Long count = scheduleMapper.selectCount(new LambdaQueryWrapper<BeatSchedule>()
				.eq(BeatSchedule::getScheduleDate, date)
				.eq(BeatSchedule::getUserId, userId));
		if (count > 0) {
			return Outcome.DEDUPED;
		}
		// 2. 构造排班实体（唯一键为 用户 + 日期）并填充同步元数据
		BeatSchedule schedule = new BeatSchedule();
		schedule.setUserId(userId);
		schedule.setScheduleDate(dto.getDate());
		schedule.setShift(dto.getShift());
		syncWriteSupport.fillSyncMeta(schedule, change.getClientUpdatedAt(), task.getDeviceId(), now);
		// 3. 插入排班并记录变更日志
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
		// 已过期的未完成任务不可再查询（已完成的任务仍然可以查看）
		if (task.getExpiresAt() <= System.currentTimeMillis()
				&& task.getStatus() != MigrationStatus.COMPLETED) {
			throw new BizException(ErrorCode.MIGRATION_NOT_FOUND);
		}
		return BeanUtil.copyProperties(task, MigrationTaskVO.class);
	}

	@Override
	@Transactional(rollbackFor = Exception.class)
	public MigrationCommitResult commit(Long userId, String idemKey, String migrationId, MigrationCommitRequest req) {
		syncWriteSupport.lockUser(userId);
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, MigrationCommitResult.class,
				() -> {
			// 1. 加载任务并校验存在性与有效期
			BeatMigrationTask task = findTask(userId, migrationId);
			long now = System.currentTimeMillis();
			if (task == null || (task.getExpiresAt() <= now && task.getStatus() != MigrationStatus.COMPLETED)) {
				throw new BizException(ErrorCode.MIGRATION_NOT_FOUND);
			}
			// 2. 已提交过的任务直接返回提交结果（幂等）
			if (task.getStatus() == MigrationStatus.COMPLETED) {
				return buildCompletedResult(userId, task);
			}
			// 3. 只有 CREATED / UPLOADING 状态可以提交
			if (task.getStatus() != MigrationStatus.CREATED && task.getStatus() != MigrationStatus.UPLOADING) {
				throw new BizException(ErrorCode.MIGRATION_STATE_INVALID);
			}

			// 4. 逐类比对"客户端预期数量"与"服务端实际接收数量"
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

			// 5. 若客户端上报了总量，再比对总时长与总金额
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

			// 6. 存在不一致：把任务置为 FAILED，记录失败原因（截断到 500 字）并返回差异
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

			// 7. 数量全部一致：任务置为 COMPLETED，返回完成结果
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
		// 组装完成结果：任务信息 + 服务端最终数量 + 当前同步游标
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
		final List<RejectedItem> rejected = new ArrayList<>();
		final EntityCounts received = emptyCounts();   // 本批各类型收到的条数（含去重、冲突副本）
		long durationMs, earnCents;              // 本批工时记录的游客总和
	}

	private EntityCounts addCounts(EntityCounts a, EntityCounts b) {
		// 7 类实体数量逐项相加，null 一律按 0 处理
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
		// 预期与实际数量不一致时，把差异描述追加到结果列表
		if (!Objects.equals(n(expected), n(received))) {
			out.add(name + "：预期 " + n(expected) + "，实际收到 " + n(received));
		}
	}
}
