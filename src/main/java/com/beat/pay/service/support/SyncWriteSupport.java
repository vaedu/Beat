package com.beat.pay.service.support;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ChangeRejectedException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.converter.WorkRecordConverter;
import com.beat.pay.dto.record.*;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.entity.*;
import com.beat.pay.enums.SyncOp;
import com.beat.pay.enums.WorkSource;
import com.beat.pay.mapper.*;
import com.beat.pay.model.EntityCounts;
import com.beat.pay.model.PayRule;
import com.beat.pay.util.IdUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * 同步写入公共支撑：云同步（SyncServiceImpl）与数据迁移（MigrationServiceImpl）共用的
 * 写库、变更日志、快照转换等方法集中于此，避免两边复制。
 * 不包含 push 专属的「较新者生效」决策逻辑（decide / applyXxx / keepServerResult /
 * softDeleteLww / saveReceipt 等），那些仍留在 SyncServiceImpl。
 */
@Component
@AllArgsConstructor
public class SyncWriteSupport {

	private final BeatSyncChangeMapper syncChangeMapper;
	private final BeatUserSettingsMapper settingsMapper;
	private final BeatWorkRecordMapper recordMapper;
	private final BeatWorkSegmentMapper segmentMapper;
	private final BeatGoalMapper goalMapper;
	private final BeatScheduleMapper scheduleMapper;
	private final BeatPayrollMapper payrollMapper;
	private final BeatNotificationMapper notificationMapper;
	private final SysUserDeviceMapper deviceMapper;
	private final ObjectMapper objectMapper;
	private final SysUserMapper userMapper;
	/**
	 * 为新建实体统一填充同步元数据：version=1、非墓碑、客户端修改时间、来源设备、服务端创建/更新时间。
	 *
	 * @param entity          待填充的新实体
	 * @param clientUpdatedAt 客户端修改时间
	 * @param deviceId        来源设备 ID
	 * @param now             服务端当前时间戳
	 */
	public void fillSyncMeta(SyncEntity entity, Long clientUpdatedAt, String deviceId, long now) {
		entity.setVersion(1);
		entity.setDeleted(false);
		entity.setClientUpdatedAt(clientUpdatedAt);
		entity.setOriginDeviceId(deviceId);
		entity.setCreatedAt(now);
		entity.setUpdatedAt(now);
	}

	/**
	 * 保存变更日志到 beat_sync_change 表，用于客户端的增量拉取。
	 * 日志包含变更的完整快照（UPSERT）或空快照（DELETE）。
	 *
	 * @param userId   用户 ID
	 * @param change   同步变更对象
	 * @param op       操作类型（UPSERT 或 DELETE）
	 * @param version  变更后的版本号
	 * @param deviceId 发起变更的设备 ID
	 * @param snapshot 实体完整快照（WorkRecordDTO/SettingsDTO 等），DELETE 操作传 null
	 */
	public void saveChangeLog(Long userId, SyncChange change, SyncOp op, Integer version,
	                          String deviceId, Object snapshot) {
		saveChangeLog(userId, change, change.getEntityId(), op, version, deviceId, snapshot);
	}

	/**
	 * 保存变更日志（支持自定义实体 ID，用于冲突副本场景）。
	 *
	 * @param userId   用户 ID
	 * @param change   同步变更对象
	 * @param entityId 实体 ID（可能是原 ID 或新生成的冲突副本 ID）
	 * @param op       操作类型
	 * @param version  版本号
	 * @param deviceId 设备 ID
	 * @param snapshot 实体快照
	 */
	public void saveChangeLog(Long userId, SyncChange change, String entityId, SyncOp op, Integer version,
	                          String deviceId, Object snapshot) {
		BeatSyncChange log = new BeatSyncChange();
		log.setUserId(userId);
		log.setEntityType(change.getEntityType());
		log.setEntityId(entityId);
		log.setOp(op);
		log.setVersion(version);
		log.setOriginDeviceId(deviceId);
		try {
			// 序列化失败属于服务端异常，直接抛 IllegalStateException 让整条写操作回滚
			log.setPayload(snapshot != null ? objectMapper.writeValueAsString(snapshot) : null);
		} catch (JacksonException e) {
			throw new IllegalStateException("变更日志序列化失败 changeId=" + change.getChangeId(), e);
		}
		syncChangeMapper.insert(log);
	}

	/**
	 * 转换并插入工作分段，返回插入的实体列表用于生成快照。
	 *
	 * @param userId   用户 ID
	 * @param recordId 记录 ID
	 * @param segments 待插入的分段数据列表
	 * @param newIds   是否为分段生成新 UUID（冲突副本场景需要为 true，避免 ID 冲突）
	 * @return 已插入的分段实体列表
	 */
	public List<BeatWorkSegment> insertSegments(Long userId, String recordId,
	                                            List<WorkSegmentDTO> segments, boolean newIds) {
		List<BeatWorkSegment> segs = segments.stream().map(seg -> {
			BeatWorkSegment s = toSegmentEntity(userId, recordId, seg);
			// 冲突副本场景下需要为分段生成新 UUID，防止与原记录的分段 ID 冲突
			if (newIds) {
				s.setId(IdUtils.uuid());
			}
			return s;
		}).toList();
		for (BeatWorkSegment seg : segs) {
			segmentMapper.insert(seg);
		}
		return segs;
	}

	/**
	 * 将工作分段 DTO 转换为实体对象。
	 * 分段 ID 使用客户端生成的 UUID（主键策略为 IdType.INPUT，不自动生成），
	 * parts 字段由实体上的 Jackson3TypeHandler 自动序列化为 JSON 存储。
	 *
	 * @param userId   用户 ID
	 * @param recordId 所属记录 ID
	 * @param seg      分段 DTO
	 * @return 分段实体对象
	 */
	private BeatWorkSegment toSegmentEntity(Long userId, String recordId, WorkSegmentDTO seg) {
		BeatWorkSegment s = new BeatWorkSegment();
		s.setId(seg.getId());
		s.setUserId(userId);
		s.setRecordId(recordId);
		s.setSegmentNo(seg.getSegmentNo());
		s.setStartAt(seg.getStartAt());
		s.setEndAt(seg.getEndAt());
		s.setDurationMs(seg.getDurationMs());
		s.setEarnCents(seg.getEarnCents());
		s.setParts(seg.getParts());  // Jackson3TypeHandler 自动转 JSON
		return s;
	}

	/**
	 * 分段 ID 预检：确保分段 ID 的合法性，防止 ID 冲突和重复。
	 * 检查两个条件：
	 * 1. 同一记录内分段 ID 不能重复
	 * 2. 分段 ID 不能被其他用户或其他记录占用
	 * 该方法必须在任何写库操作之前调用，校验不通过会抛出 ChangeRejectedException。
	 *
	 * @param userId   用户 ID
	 * @param recordId 记录 ID
	 * @param segments 待检查的分段列表
	 * @throws ChangeRejectedException 当分段 ID 重复或已被占用时抛出
	 */
	public void checkSegmentIds(Long userId, String recordId, List<WorkSegmentDTO> segments) {
		List<String> segIds = segments.stream().map(WorkSegmentDTO::getId).toList();
		if (segIds.isEmpty()) {
			return;
		}
		// 检查同一批次内是否有重复的分段 ID
		if (segIds.stream().distinct().count() != segIds.size()) {
			throw new ChangeRejectedException(
					ErrorCode.INVALID_PARAM,
					"同一工时记录内存在重复的分段 ID"
			);
		}
		// 检查这些 ID 是否被其他用户或其他记录占用
		Long conflict = segmentMapper.selectCount(new LambdaQueryWrapper<BeatWorkSegment>()
				.in(BeatWorkSegment::getId, segIds)
				.and(w -> w.ne(BeatWorkSegment::getUserId, userId)
						.or().ne(BeatWorkSegment::getRecordId, recordId)));
		if (conflict > 0) {
			throw new ChangeRejectedException(
					ErrorCode.INVALID_PARAM,
					"分段 ID 已被其他工时记录占用"
			);
		}
	}

	/**
	 * 生成工作记录的完整快照，包含记录本身和所有关联分段。
	 * 快照用于在冲突场景下向客户端返回服务端的当前状态。
	 *
	 * @param userId 用户 ID
	 * @param record 工作记录实体
	 * @return 包含记录和分段的 JSON 树节点
	 */
	public JsonNode snapshotOf(Long userId, BeatWorkRecord record) {
		// 查询该记录的所有分段，按序号升序排列
		List<BeatWorkSegment> segs = segmentMapper.selectList(new LambdaQueryWrapper<BeatWorkSegment>()
				.eq(BeatWorkSegment::getUserId, userId)
				.eq(BeatWorkSegment::getRecordId, record.getId())
				.orderByAsc(BeatWorkSegment::getSegmentNo));
		return objectMapper.valueToTree(WorkRecordConverter.toDto(record, segs));
	}

	/**
	 * 根据设置 DTO 构建设置实体。
	 *
	 * @param dto 设置数据
	 * @return 设置实体
	 */
	public BeatUserSettings buildSettings(SettingsDTO dto) {
		PayRule payRule = dto.getPayRule();
		BeatUserSettings newSettings = new BeatUserSettings();
		newSettings.setPayMode(payRule.getPayMode());
		newSettings.setBaseRateCents(payRule.getBaseRateCents());
		newSettings.setOvertimeThresholdMinutes(payRule.getOvertimeThresholdMinutes());
		newSettings.setCustomRates(payRule.getCustomRates());
		newSettings.setSwitches(dto.getSwitches());
		newSettings.setTimerReminderMinutes(dto.getTimerReminderMinutes());
		newSettings.setMotivationSource(dto.getMotivationSource());
		newSettings.setCustomMotivations(dto.getCustomMotivations());
		newSettings.setTheme(dto.getTheme());
		newSettings.setOnboarded(dto.getOnboarded());
		newSettings.setToolsOrder(dto.getToolsOrder());
		newSettings.setToolsHidden(dto.getToolsHidden());
		newSettings.setFieldUpdatedAt(dto.getFieldUpdatedAt());
		return newSettings;
	}

	/**
	 * 将设置实体转换为 SettingsDTO（用于变更日志快照和冲突响应）。
	 * payRule 由 4 个独立列组装回一个整体。
	 */
	public SettingsDTO toSettingsDto(BeatUserSettings s) {
		SettingsDTO dto = new SettingsDTO();
		BeanUtil.copyProperties(s, dto);
		PayRule rule = new PayRule();
		rule.setPayMode(s.getPayMode());
		rule.setBaseRateCents(s.getBaseRateCents());
		rule.setOvertimeThresholdMinutes(s.getOvertimeThresholdMinutes());
		rule.setCustomRates(s.getCustomRates());
		dto.setPayRule(rule);
		return dto;
	}

	/**
	 * 重新读一遍目标当前行（用于生成写入后的快照）。
	 */
	public BeatGoal reload(Long userId, String goalId) {
		return goalMapper.selectOne(new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getUserId, userId)
				.eq(BeatGoal::getId, goalId));
	}

	/**
	 * 目标实体转 GoalDTO（用于变更日志快照和 serverPayload）。
	 */
	public GoalDTO toGoalDto(BeatGoal g) {
		GoalDTO d = new GoalDTO();
		d.setId(g.getId());
		d.setVersion(g.getVersion());
		d.setUpdatedAt(g.getUpdatedAt());
		d.setDeleted(Boolean.TRUE.equals(g.getDeleted()));
		d.setName(g.getName());
		d.setTargetAmountCents(g.getTargetAmountCents());
		d.setTargetDate(g.getTargetDate());
		d.setRewardText(g.getRewardText());
		d.setAchievedAt(g.getAchievedAt());
		return d;
	}

	/**
	 * 重新读一遍排班当前行（用于生成写入后的快照）。
	 */
	public BeatSchedule reloadSchedule(Long userId, LocalDate scheduleDate) {
		return scheduleMapper.selectOne(new LambdaQueryWrapper<BeatSchedule>()
				.eq(BeatSchedule::getUserId, userId)
				.eq(BeatSchedule::getScheduleDate, scheduleDate));
	}

	/**
	 * 排班实体转 ScheduleDTO（用于变更日志快照和 serverPayload）；同步实体 ID = 日期字符串。
	 */
	public ScheduleDTO toScheduleDto(BeatSchedule s) {
		ScheduleDTO d = new ScheduleDTO();
		d.setId(s.getScheduleDate().toString());
		d.setVersion(s.getVersion());
		d.setUpdatedAt(s.getUpdatedAt());
		d.setDeleted(Boolean.TRUE.equals(s.getDeleted()));
		d.setDate(s.getScheduleDate());
		d.setShift(s.getShift());
		return d;
	}

	/**
	 * 重新读一遍台账当前行（用于生成写入后的快照）。
	 */
	public BeatPayroll reloadPayroll(Long userId, String payrollId) {
		return payrollMapper.selectOne(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getId, payrollId));
	}

	/**
	 * 台账实体转 PayrollDTO（用于变更日志快照和 serverPayload）。
	 * received 列 NOT NULL，null 按 false（未到账）处理。
	 */
	public PayrollDTO toPayrollDto(BeatPayroll p) {
		PayrollDTO d = new PayrollDTO();
		d.setId(p.getId());
		d.setVersion(p.getVersion());
		d.setUpdatedAt(p.getUpdatedAt());
		d.setDeleted(Boolean.TRUE.equals(p.getDeleted()));
		d.setPayMonth(p.getPayMonth());
		d.setPayDate(p.getPayDate());
		d.setGrossCents(p.getGrossCents());
		d.setNetCents(p.getNetCents());
		d.setReceived(Boolean.TRUE.equals(p.getReceived()));
		d.setNote(p.getNote());
		return d;
	}

	/**
	 * 重新读一遍通知当前行（用于生成写入后的快照）。
	 */
	public BeatNotification reloadNotification(Long userId, String notificationId) {
		return notificationMapper.selectOne(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId)
				.eq(BeatNotification::getId, notificationId));
	}

	/**
	 * 通知实体转 NotificationDTO（用于变更日志快照和 serverPayload）；
	 * 实体的 isRead/occurredAt 对应 DTO 的 read/createdAt。
	 */
	public NotificationDTO toNotificationDto(BeatNotification n) {
		NotificationDTO d = new NotificationDTO();
		d.setId(n.getId());
		d.setVersion(n.getVersion());
		d.setUpdatedAt(n.getUpdatedAt());
		d.setDeleted(Boolean.TRUE.equals(n.getDeleted()));
		d.setType(n.getType());
		d.setTitle(n.getTitle());
		d.setContent(n.getContent());
		d.setGoalId(n.getGoalId());
		d.setRead(Boolean.TRUE.equals(n.getIsRead()));
		d.setCreatedAt(n.getOccurredAt());
		return d;
	}

	/**
	 * 校验设备已绑定到当前用户，并返回设备记录（云同步 push/pull 与数据迁移共用）。
	 *
	 * @param userId   用户 ID
	 * @param deviceId 设备 ID
	 * @return 设备实体
	 * @throws BizException 设备不属于该用户时抛出 FORBIDDEN
	 */
	public SysUserDevice chkDevice(Long userId, String deviceId) {
		SysUserDevice userDevice = deviceMapper.selectOne(new LambdaQueryWrapper<SysUserDevice>()
				.eq(SysUserDevice::getUserId, userId)
				.eq(SysUserDevice::getDeviceId, deviceId));
		if (userDevice == null) {
			throw new BizException(ErrorCode.FORBIDDEN);
		}
		return userDevice;
	}

	/**
	 * 统计指定用户当前有效的 7 类业务实体数量（带软删除标记的表仅统计未删除行）。
	 *
	 * @param userId 用户 ID
	 * @return 7 类实体数量
	 */
	public EntityCounts countEntities(Long userId) {
		EntityCounts c = new EntityCounts();
		c.setSettings(settingsMapper.selectCount(new LambdaQueryWrapper<BeatUserSettings>()
				.eq(BeatUserSettings::getUserId, userId)).intValue());
		c.setWorkRecords(recordMapper.selectCount(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getDeleted, false)).intValue());
		c.setSegments(segmentMapper.selectCount(new LambdaQueryWrapper<BeatWorkSegment>()
				.eq(BeatWorkSegment::getUserId, userId)).intValue());
		c.setGoals(goalMapper.selectCount(new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getUserId, userId)
				.eq(BeatGoal::getDeleted, false)).intValue());
		c.setSchedules(scheduleMapper.selectCount(new LambdaQueryWrapper<BeatSchedule>()
				.eq(BeatSchedule::getUserId, userId)
				.eq(BeatSchedule::getDeleted, false)).intValue());
		c.setPayrolls(payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getDeleted, false)).intValue());
		c.setNotifications(notificationMapper.selectCount(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId)
				.eq(BeatNotification::getDeleted, false)).intValue());
		return c;
	}

	/**
	 * 获取指定用户在 beat_sync_change 表中的最大日志 ID 作为同步游标；无日志时返回 "0"。
	 *
	 * @param userId 用户 ID
	 * @return 同步游标字符串
	 */
	public String maxCursor(Long userId) {
		BeatSyncChange last = syncChangeMapper.selectOne(new LambdaQueryWrapper<BeatSyncChange>()
				.eq(BeatSyncChange::getUserId, userId)
				.orderByDesc(BeatSyncChange::getId)
				.last("LIMIT 1"));
		return last != null ? String.valueOf(last.getId()) : "0";
	}
	public void lockUser(Long userId) {
		userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
				.eq(SysUser::getId, userId)
				.last("FOR UPDATE"));
	}
	/**
	 * 根据同步变更创建工作记录，并写入对应的工作分段与变更日志。
	 * 在创建前会校验记录 ID 是否已被其他用户占用，以及分段 ID 是否合法。
	 * 创建成功后返回接受结果；如果并发插入导致主键冲突，则返回拒绝结果。
	 *
	 * @param userId   当前用户 ID
	 * @param deviceId 发起同步的设备 ID
	 * @param change   客户端提交的同步变更信息
	 * @param dto      待创建的工作记录数据
	 * @return 同步推送处理结果，包含接受、拒绝及版本等信息
	 */
	public WorkRecordDTO insertWorkRecord(Long userId, String deviceId, SyncChange change,
	                                      WorkRecordDTO dto, WorkSource forcedSource) {
		// 预检1：记录 id 是否被其他用户占用
		Long other = recordMapper.selectCount(new LambdaQueryWrapper<BeatWorkRecord>()
				.ne(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getId, change.getEntityId()));
		if (other > 0) {
			throw new ChangeRejectedException(ErrorCode.INVALID_PARAM);
		}
		// 预检2：分段 id
		checkSegmentIds(userId, change.getEntityId(), dto.getSegments());

		BeatWorkRecord record = BeanUtil.copyProperties(dto, BeatWorkRecord.class,
				"updatedAt", "conflictOf", "version", "deleted");
		record.setId(change.getEntityId());
		record.setUserId(userId);
		record.setVersion(1);
		record.setDeleted(false);
		record.setClientUpdatedAt(change.getClientUpdatedAt());
		record.setOriginDeviceId(deviceId);
		if (record.getCrossDay() == null) record.setCrossDay(false);
		if (forcedSource != null) {                       // 改动 1：可强制来源
			record.setSource(forcedSource);
		} else if (record.getSource() == null) {
			record.setSource(WorkSource.TIMER);
		}
		try {
			recordMapper.insert(record);
		} catch (DuplicateKeyException e) {               // 改动 2：不再返回 rejected，改抛异常
			throw new ChangeRejectedException(ErrorCode.INVALID_PARAM);
		}
		List<BeatWorkSegment> segs = insertSegments(userId, change.getEntityId(), dto.getSegments(), false);
		WorkRecordDTO snapshot = WorkRecordConverter.toDto(record, segs);
		saveChangeLog(userId, change, SyncOp.UPSERT, 1, deviceId, snapshot);
		return snapshot;                                  // 改动 3：返回快照 DTO
	}


}
