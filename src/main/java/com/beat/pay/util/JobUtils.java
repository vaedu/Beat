package com.beat.pay.util;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.beat.pay.entity.*;
import com.beat.pay.enums.EntityType;
import com.beat.pay.enums.UserStatus;
import com.beat.pay.mapper.*;
import com.beat.pay.model.EntityCounts;
import com.beat.pay.service.sync.SyncEntityHandler;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

@Slf4j
@Component
@AllArgsConstructor
public class JobUtils {
	private final BeatWorkRecordMapper recordMapper;
	private final BeatGoalMapper goalMapper;
	private final BeatScheduleMapper scheduleMapper;
	private final BeatPayrollMapper payrollMapper;
	private final BeatNotificationMapper notificationMapper;
	private final BeatMigrationTaskMapper migrationTaskMapper;
	private final BeatSyncChangeMapper changeMapper;
	private final BeatWorkSegmentMapper segmentMapper;
	private final BeatSyncReceiptMapper receiptMapper;
	private final BeatUserSettingsMapper settingsMapper;
	private final BeatTimerSessionMapper timerSessionMapper;
	private final SysUserMapper userMapper;
	private final SysUserSessionMapper sessionMapper;
	private final SysUserDeviceMapper deviceMapper;
	private final SysUserIdentityMapper identityMapper;
	private final TransactionTemplate transactionTemplate;
	private final List<SyncEntityHandler<?>> syncEntityHandlers;
	// 全局唯一的各个表的删除日志结果，后续所有产生的删除日志结果统一写到此处供最后一步进行返回
	final WorkRecordResult workRecordResult = new WorkRecordResult();
	final GoalResult goalResult = new GoalResult();
	final ScheduleResult scheduleResult = new ScheduleResult();
	final PayrollResult payrollResult = new PayrollResult();
	final NotificationResult notificationResult = new NotificationResult();
	final jobResult result = new jobResult();

	public void purgeTombstoneBatch(EntityType type, long cutoff) {
		if (type == EntityType.WORK_RECORD) {
			WorkRecordResult workRecord = deletWorkRecord(cutoff);
			workRecordResult.Tablecount = workRecord.Tablecount;
			workRecordResult.changeCount = workRecord.changeCount;
		} else if (type == EntityType.GOAL) {
			GoalResult goal = deletGoal(cutoff);
			goalResult.Tablecount = goal.Tablecount;
			goalResult.changeCount = goal.changeCount;
		} else if (type == EntityType.SCHEDULE) {
			ScheduleResult schedule = deletSchedule(cutoff);
			scheduleResult.Tablecount = schedule.Tablecount;
			scheduleResult.changeCount = schedule.changeCount;
		} else if (type == EntityType.PAYROLL) {
			PayrollResult payroll = deletPayroll(cutoff);
			payrollResult.Tablecount = payroll.Tablecount;
			payrollResult.changeCount = payroll.changeCount;
		} else if (type == EntityType.NOTIFICATION) {
			NotificationResult notification = deletNotification(cutoff);
			notificationResult.Tablecount = notification.Tablecount;
			notificationResult.changeCount = notification.changeCount;
		}
	}

	private GoalResult deletGoal(long cutoff) {
		GoalResult result = new GoalResult();
		int TableCount = 0;
		int changeCount = 0;
		while (true) {
			List<BeatGoal> goalList = goalMapper.selectList(null, new LambdaQueryWrapper<BeatGoal>()
					.select(BeatGoal::getId)
					.eq(BeatGoal::getDeleted, 1)
					.lt(BeatGoal::getUpdatedAt, cutoff)
					.last("limit 500")
			);
			if (goalList.isEmpty()) {
				break;
			}
			List<String> ids = goalList.stream()
					.map(BeatGoal::getId)
					.toList();
			int[] batch = transactionTemplate.execute(status -> {
				int changeDeleted = changeMapper.delete(new LambdaQueryWrapper<BeatSyncChange>()
						.eq(BeatSyncChange::getEntityType, EntityType.GOAL)
						.in(BeatSyncChange::getEntityId, ids)
						.lt(BeatSyncChange::getCreatedAt, cutoff));
				int deleted = goalMapper.delete(new LambdaQueryWrapper<BeatGoal>()
						.in(BeatGoal::getId, ids)
						.eq(BeatGoal::getDeleted, 1)
						.lt(BeatGoal::getUpdatedAt, cutoff));
				return new int[]{changeDeleted, deleted};
			});
			if (batch == null) {
				break;
			}
			changeCount += batch[0];
			// 防御死循环：本批一行都没删到（极端并发被别的事务抢先）就退出
			if (batch[1] == 0) {
				break;
			}
			TableCount += batch[1];
		}
		result.Tablecount = TableCount;
		result.changeCount = changeCount;
		return result;
	}

	private ScheduleResult deletSchedule(long cutoff) {
		ScheduleResult result = new ScheduleResult();
		int TableCount = 0;
		int changeCount = 0;
		while (true) {
			List<BeatSchedule> goalList = scheduleMapper.selectList(null, new LambdaQueryWrapper<BeatSchedule>()
					.select(BeatSchedule::getId)
					.eq(BeatSchedule::getDeleted, 1)
					.lt(BeatSchedule::getUpdatedAt, cutoff)
					.last("limit 500")
			);
			if (goalList.isEmpty()) {
				break;
			}
			List<Long> ids = goalList.stream()
					.map(BeatSchedule::getId)
					.toList();
			// entity_id 是字符串列，删日志时必须转成字符串，避免 MySQL 隐式类型转换
			List<String> idStrings = ids.stream()
					.map(String::valueOf)
					.toList();
			int[] batch = transactionTemplate.execute(status -> {
				int changeDeleted = changeMapper.delete(new LambdaQueryWrapper<BeatSyncChange>()
						.eq(BeatSyncChange::getEntityType, EntityType.SCHEDULE)
						.in(BeatSyncChange::getEntityId, idStrings)
						.lt(BeatSyncChange::getCreatedAt, cutoff));
				int deleted = scheduleMapper.delete(new LambdaQueryWrapper<BeatSchedule>()
						.in(BeatSchedule::getId, ids)
						.eq(BeatSchedule::getDeleted, 1)
						.lt(BeatSchedule::getUpdatedAt, cutoff));
				return new int[]{changeDeleted, deleted};
			});
			if (batch == null) {
				break;
			}
			changeCount += batch[0];
			if (batch[1] == 0) {
				break;
			}
			TableCount += batch[1];
		}
		result.Tablecount = TableCount;
		result.changeCount = changeCount;
		return result;
	}

	/**
	 * 清理工时记录墓碑：删除对应的 beat_sync_change、beat_work_segment（子表）与墓碑行本身。
	 */
	private WorkRecordResult deletWorkRecord(long cutoff) {
		WorkRecordResult result = new WorkRecordResult();
		int TableCount = 0;
		int changeCount = 0;
		while (true) {
			List<BeatWorkRecord> recordList = recordMapper.selectList(null, new LambdaQueryWrapper<BeatWorkRecord>()
					.select(BeatWorkRecord::getId)
					.eq(BeatWorkRecord::getDeleted, 1)
					.lt(BeatWorkRecord::getUpdatedAt, cutoff)
					.last("limit 500")
			);
			if (recordList.isEmpty()) {
				break;
			}
			List<String> ids = recordList.stream()
					.map(BeatWorkRecord::getId)
					.toList();
			int[] batch = transactionTemplate.execute(status -> {
				int changeDeleted = changeMapper.delete(new LambdaQueryWrapper<BeatSyncChange>()
						.eq(BeatSyncChange::getEntityType, EntityType.WORK_RECORD)
						.in(BeatSyncChange::getEntityId, ids)
						.lt(BeatSyncChange::getCreatedAt, cutoff));
				segmentMapper.delete(new LambdaQueryWrapper<BeatWorkSegment>()
						.in(BeatWorkSegment::getRecordId, ids));
				int deleted = recordMapper.delete(new LambdaQueryWrapper<BeatWorkRecord>()
						.in(BeatWorkRecord::getId, ids)
						.eq(BeatWorkRecord::getDeleted, 1)
						.lt(BeatWorkRecord::getUpdatedAt, cutoff));
				return new int[]{changeDeleted, deleted};
			});
			if (batch == null) {
				break;
			}
			changeCount += batch[0];
			if (batch[1] == 0) {
				break;
			}
			TableCount += batch[1];
		}
		result.Tablecount = TableCount;
		result.changeCount = changeCount;
		return result;
	}

	/**
	 * 清理工资单墓碑：删除对应的 beat_sync_change 与墓碑行本身（无子表）。
	 */
	private PayrollResult deletPayroll(long cutoff) {
		PayrollResult result = new PayrollResult();
		int TableCount = 0;
		int changeCount = 0;
		while (true) {
			List<BeatPayroll> payrollList = payrollMapper.selectList(null, new LambdaQueryWrapper<BeatPayroll>()
					.select(BeatPayroll::getId)
					.eq(BeatPayroll::getDeleted, 1)
					.lt(BeatPayroll::getUpdatedAt, cutoff)
					.last("limit 500")
			);
			if (payrollList.isEmpty()) {
				break;
			}
			List<String> ids = payrollList.stream()
					.map(BeatPayroll::getId)
					.toList();
			int[] batch = transactionTemplate.execute(status -> {
				int changeDeleted = changeMapper.delete(new LambdaQueryWrapper<BeatSyncChange>()
						.eq(BeatSyncChange::getEntityType, EntityType.PAYROLL)
						.in(BeatSyncChange::getEntityId, ids)
						.lt(BeatSyncChange::getCreatedAt, cutoff));
				int deleted = payrollMapper.delete(new LambdaQueryWrapper<BeatPayroll>()
						.in(BeatPayroll::getId, ids)
						.eq(BeatPayroll::getDeleted, 1)
						.lt(BeatPayroll::getUpdatedAt, cutoff));
				return new int[]{changeDeleted, deleted};
			});
			if (batch == null) {
				break;
			}
			changeCount += batch[0];
			if (batch[1] == 0) {
				break;
			}
			TableCount += batch[1];
		}
		result.Tablecount = TableCount;
		result.changeCount = changeCount;
		return result;
	}

	/**
	 * 清理通知墓碑：删除对应的 beat_sync_change 与墓碑行本身（无子表）。
	 */
	private NotificationResult deletNotification(long cutoff) {
		NotificationResult result = new NotificationResult();
		int TableCount = 0;
		int changeCount = 0;
		while (true) {
			List<BeatNotification> notificationList = notificationMapper.selectList(null,
					new LambdaQueryWrapper<BeatNotification>()
							.select(BeatNotification::getId)
							.eq(BeatNotification::getDeleted, 1)
							.lt(BeatNotification::getUpdatedAt, cutoff)
							.last("limit 500")
			);
			if (notificationList.isEmpty()) {
				break;
			}
			List<String> ids = notificationList.stream()
					.map(BeatNotification::getId)
					.toList();
			int[] batch = transactionTemplate.execute(status -> {
				int changeDeleted = changeMapper.delete(new LambdaQueryWrapper<BeatSyncChange>()
						.eq(BeatSyncChange::getEntityType, EntityType.NOTIFICATION)
						.in(BeatSyncChange::getEntityId, ids)
						.lt(BeatSyncChange::getCreatedAt, cutoff));
				int deleted = notificationMapper.delete(new LambdaQueryWrapper<BeatNotification>()
						.in(BeatNotification::getId, ids)
						.eq(BeatNotification::getDeleted, 1)
						.lt(BeatNotification::getUpdatedAt, cutoff));
				return new int[]{changeDeleted, deleted};
			});
			if (batch == null) {
				break;
			}
			changeCount += batch[0];
			if (batch[1] == 0) {
				break;
			}
			TableCount += batch[1];
		}
		result.Tablecount = TableCount;
		result.changeCount = changeCount;
		return result;
	}

	public void purgeExpiredReceiptBatch(long now) {
		int deletedReceipts = 0;
		int n;
		do {
			Integer batch =
					transactionTemplate.execute(status -> receiptMapper.delete(new LambdaQueryWrapper<BeatSyncReceipt>()
					.lt(BeatSyncReceipt::getExpiresAt, now)
					.last("LIMIT 1000")));
			n = batch == null ? 0 : batch;
			deletedReceipts += n;
		} while (n == 1000);
		result.receipt = deletedReceipts;
	}

	public void purgeExpiredMigrationTaskBatch(long now) {
		int deletedMigrationTasks = 0;
		int n;
		do {
			Integer batch =
					transactionTemplate.execute(status -> migrationTaskMapper.delete(new LambdaQueryWrapper<BeatMigrationTask>()
					.lt(BeatMigrationTask::getExpiresAt, now)
					.last("LIMIT 500")));
			n = batch == null ? 0 : batch;
			deletedMigrationTasks += n;
		} while (n == 500);
		result.deletedMigrationTasks = deletedMigrationTasks;
	}

	/**
	 * 物理删除用户的全部云端业务与同步数据（11 张表，全部按 user_id 限定）。
	 * 注销清理（purgeUser）与清除云端数据（clearCloudData）共用，新增表时只需改这一处。
	 */
	public EntityCounts deleteUserCloudData(Long userId) {
		EntityCounts deleted = new EntityCounts();
		// purge 为物理删除，删除行数等于当前行数；先统计，实体业务数据统一交给各处理器清理
		deleted.setSegments(count(segmentMapper.selectCount(new LambdaQueryWrapper<BeatWorkSegment>()
				.eq(BeatWorkSegment::getUserId, userId))));
		deleted.setWorkRecords(count(recordMapper.selectCount(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId))));
		deleted.setGoals(count(goalMapper.selectCount(new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getUserId, userId))));
		deleted.setSchedules(count(scheduleMapper.selectCount(new LambdaQueryWrapper<BeatSchedule>()
				.eq(BeatSchedule::getUserId, userId))));
		deleted.setPayrolls(count(payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId))));
		deleted.setNotifications(count(notificationMapper.selectCount(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId))));
		deleted.setSettings(count(settingsMapper.selectCount(new LambdaQueryWrapper<BeatUserSettings>()
				.eq(BeatUserSettings::getUserId, userId))));
		// 遍历处理器清理业务数据；WorkRecord 处理器内部先删分段再删记录，保留原有依赖顺序
		for (SyncEntityHandler<?> handler : syncEntityHandlers) {
			handler.purge(userId);
		}
		deleted.setTimerSessions(timerSessionMapper.delete(new LambdaQueryWrapper<BeatTimerSession>()
				.eq(BeatTimerSession::getUserId, userId)));
		deleted.setSyncChanges(changeMapper.delete(new LambdaQueryWrapper<BeatSyncChange>()
				.eq(BeatSyncChange::getUserId, userId)));
		deleted.setReceipts(receiptMapper.delete(new LambdaQueryWrapper<BeatSyncReceipt>()
				.eq(BeatSyncReceipt::getUserId, userId)));
		deleted.setMigrationTasks(migrationTaskMapper.delete(new LambdaQueryWrapper<BeatMigrationTask>()
				.eq(BeatMigrationTask::getUserId, userId)));
		return deleted;
	}

	private int count(Long value) {
		return value == null ? 0 : value.intValue();
	}

	/**
	 * 注销清理单个用户：对用户行加锁并重新校验后，一个用户一个事务，
	 * 物理删除其云端业务数据、账号相关表与用户本身。
	 *
	 * @param userId 用户 ID
	 * @param now    本次任务的开始时间（毫秒），用于到期判断
	 * @return true 已清理；false 跳过（用户不存在 / 已恢复 ACTIVE / 未到期）
	 */
	public boolean purgeUser(Long userId, long now) {
		PurgeDetail detail = transactionTemplate.execute(status -> {
			// 1. 加锁并重新校验：用户可能已在冷静期内交互式登录恢复了账号；
			//    行锁同时让清理与该用户的 Push 互相排队，避免清理到一半有写入
			SysUser user = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
					.eq(SysUser::getId, userId)
					.last("FOR UPDATE"));
			if (user == null
					|| user.getStatus() != UserStatus.PENDING_DELETION
					|| user.getDeletionScheduledAt() == null
					|| user.getDeletionScheduledAt() > now) {
				return null;
			}
			// 2. 删业务与同步数据（与 clearCloudData 共用同一份删除逻辑）
			PurgeDetail d = new PurgeDetail();
			d.cloud = deleteUserCloudData(userId);
			// 3. 删账号相关表
			d.sessions = sessionMapper.delete(new LambdaQueryWrapper<SysUserSession>()
					.eq(SysUserSession::getUserId, userId));
			d.devices = deviceMapper.delete(new LambdaQueryWrapper<SysUserDevice>()
					.eq(SysUserDevice::getUserId, userId));
			d.identities = identityMapper.delete(new LambdaQueryWrapper<SysUserIdentity>()
					.eq(SysUserIdentity::getUserId, userId));
			// 4. 最后删用户本身，条件里再带一次状态作为第二道保险
			int rows = userMapper.delete(new LambdaQueryWrapper<SysUser>()
					.eq(SysUser::getId, userId)
					.eq(SysUser::getStatus, UserStatus.PENDING_DELETION));
			if (rows != 1) {
				throw new IllegalStateException("注销清理删除用户失败 userId=" + userId);
			}
			return d;
		});
		if (detail == null) {
			return false;
		}
		// 5. 事务提交后记日志：只记 userId 与各表删除行数，不记昵称、设备信息等个人信息
		EntityCounts c = detail.cloud;
		log.info("注销清理完成 userId={}, segments={}, workRecords={}, goals={}, schedules={}, payrolls={}, "
						+ "notifications={}, settings={}, timerSessions={}, syncChanges={}, receipts={}, " +
						"migrationTasks={}, "
						+ "sessions={}, devices={}, identities={}",
				userId, c.getSegments(), c.getWorkRecords(), c.getGoals(), c.getSchedules(),
				c.getPayrolls(), c.getNotifications(), c.getSettings(), c.getTimerSessions(),
				c.getSyncChanges(), c.getReceipts(), c.getMigrationTasks(),
				detail.sessions, detail.devices, detail.identities);
		return true;
	}

	public void logs(long end) {
		log.info("墓碑：Goal表删除{}个，WorkRecord表删除{}个，Schedule表删除{}个，Payroll表删除{}个，Notification表删除{}个",
				goalResult.Tablecount, workRecordResult.Tablecount, scheduleResult.Tablecount,
				payrollResult.Tablecount, notificationResult.Tablecount);
		log.info("日志：Goal表删除{}个，WorkRecord表删除{}个，Schedule表删除{}个，Payroll表删除{}个，Notification表删除{}个",
				goalResult.changeCount, workRecordResult.changeCount, scheduleResult.changeCount,
				payrollResult.changeCount, notificationResult.changeCount);
		log.info("receipt删除{}个", result.receipt);
		log.info("迁移任务：删除{}个", result.deletedMigrationTasks);
		log.info("总耗时{}", System.currentTimeMillis() - end);
	}

	static class jobResult {
		int Tablecount;
		int changeCount;
		int receipt;
		int deletedMigrationTasks;
	}

	static class GoalResult extends jobResult {
	}

	static class ScheduleResult extends jobResult {
	}

	static class WorkRecordResult extends jobResult {
	}

	static class PayrollResult extends jobResult {
	}

	static class NotificationResult extends jobResult {
	}

	// JobUtils 里新增
	public void reset() {
		workRecordResult.Tablecount = 0;
		workRecordResult.changeCount = 0;
		goalResult.Tablecount = 0;
		goalResult.changeCount = 0;
		scheduleResult.Tablecount = 0;
		scheduleResult.changeCount = 0;
		payrollResult.Tablecount = 0;
		payrollResult.changeCount = 0;
		notificationResult.Tablecount = 0;
		notificationResult.changeCount = 0;
		result.receipt = 0;
		result.deletedMigrationTasks = 0;
	}

	/**
	 * 单个用户注销清理的各表删除行数
	 */
	private static class PurgeDetail {
		EntityCounts cloud;
		int sessions;
		int devices;
		int identities;
	}
}
