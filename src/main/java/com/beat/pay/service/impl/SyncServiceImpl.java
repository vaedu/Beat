package com.beat.pay.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.beat.pay.dto.record.GoalDTO;
import com.beat.pay.dto.record.NotificationDTO;
import com.beat.pay.dto.record.PayrollDTO;
import com.beat.pay.dto.record.ScheduleDTO;
import com.beat.pay.validator.SyncPayloadValidator;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ChangeRejectedException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.converter.WorkRecordConverter;
import com.beat.pay.dto.record.SettingsDTO;
import com.beat.pay.dto.record.WorkRecordDTO;
import com.beat.pay.dto.record.WorkSegmentDTO;
import com.beat.pay.dto.sync.*;
import com.beat.pay.entity.*;
import com.beat.pay.enums.*;
import com.beat.pay.mapper.*;
import com.beat.pay.model.EntityCounts;
import com.beat.pay.model.PayRule;
import com.beat.pay.service.SyncService;
import com.beat.pay.util.IdUtils;
import com.beat.pay.util.IdempotencyHelper;
import com.beat.pay.util.JobUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Service
@Slf4j
@AllArgsConstructor
public class SyncServiceImpl implements SyncService {
	private final SysUserDeviceMapper deviceMapper;
	private final SysUserMapper userMapper;
	private final IdempotencyHelper idempotencyHelper;
	private final SyncPayloadValidator payloadValidator;
	private final ObjectMapper objectMapper;
	private final BizProperties bizProps;
	private final BeatWorkRecordMapper recordMapper;
	private final BeatWorkSegmentMapper segmentMapper;
	private final BeatUserSettingsMapper settingsMapper;
	private final BeatSyncChangeMapper syncChangeMapper;
	private final BeatSyncReceiptMapper receiptMapper;
	private final BeatGoalMapper goalMapper;
	private final BeatScheduleMapper scheduleMapper;
	private final BeatPayrollMapper payrollMapper;
	private final BeatNotificationMapper notificationMapper;
	private final BeatTimerSessionMapper timerSessionMapper;
	//	private final BeatMigrationTaskMapper migrationTaskMapper;
	private final JobUtils jobUtils;

	/**
	 * 设置字段级合并的合并单位。
	 * payRule 对应 4 列（payMode / baseRateCents / overtimeThresholdMinutes / customRates），作为一个整体比较时间戳。
	 */
	private static final List<String> SETTINGS_MERGE_UNITS = List.of(
			"payRule", "switches", "timerReminderMinutes", "motivationSource",
			"customMotivations", "theme", "onboarded", "toolsOrder", "toolsHidden");

	/**
	 * 处理客户端的同步推送请求，将多个数据变更应用到服务端。
	 * 执行过程包括设备校验、幂等性检查、逐条变更应用及游标更新。
	 *
	 * @param userId  当前用户 ID
	 * @param idemKey 请求级幂等键，用于防止同一批变更被重复执行
	 * @param req     同步推送请求体，包含设备 ID 和待应用的变更列表
	 * @return 同步推送结果，包含各变更条目的处理状态、服务端游标和时间戳
	 * @throws BizException 当设备未授权时抛出
	 */
	@Override
	@Transactional(rollbackFor = Exception.class)
	public SyncPushResult push(Long userId, String idemKey, SyncPushRequest req) {
		// 1. 校验设备是否已绑定到当前用户，未绑定则拒绝推送
		chkDevice(userId, req.getDeviceId());
		// 2. 对用户行加锁，防止同一用户的并发推送互相干扰（特别是版本冲突检测）
		userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
				.eq(SysUser::getId, userId)
				.last("FOR UPDATE"));
		// 3. 请求级幂等：同一 idemKey 只执行一次，重复请求直接返回之前的结果
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, SyncPushResult.class, () -> {
			List<SyncPushItemResult> results = new ArrayList<>();
			// 逐条处理变更，确保单条失败不影响其他变更的处理
			for (SyncChange change : req.getChanges()) {
				try {
					// 先校验并解析 payload，不合格会抛出 ChangeRejectedException
					Object parsed = payloadValidator.validateAndParse(change);
					results.add(applyChange(userId, req.getDeviceId(), change, parsed));
				} catch (ChangeRejectedException e) {
					// 单条变更被拒绝时记录日志并标记为 REJECTED，不影响其他变更
					log.warn("变更被拒绝 changeId={} entityType={} entityId={} code={} msg={}",
							change.getChangeId(), change.getEntityType(), change.getEntityId(),
							e.getErrorCode().getCode(), e.getMessage());
					results.add(rejected(change, e.getErrorCode(), e.getMessage()));
				}
			}
			// 计算服务端游标：取该用户在 beat_sync_change 表中的最大 ID，用于客户端下次拉取
			BeatSyncChange lastChange = syncChangeMapper.selectOne(new LambdaQueryWrapper<BeatSyncChange>()
					.eq(BeatSyncChange::getUserId, userId)
					.orderByDesc(BeatSyncChange::getId)
					.last("LIMIT 1"));
			// 更新设备的最后同步时间，用于追踪设备活跃状态
			// 注意：LambdaUpdateWrapper 不会自动填充 updatedAt，需手动设置
			long now = System.currentTimeMillis();
			updateDevice(userId, req.getDeviceId(), now);
			SyncPushResult result = new SyncPushResult();
			result.setRequestId(req.getRequestId());
			result.setResults(results);
			result.setServerCursor(lastChange != null ? String.valueOf(lastChange.getId()) : "0");
			result.setServerTime(System.currentTimeMillis());
			return result;
		});
	}

	/**
	 * 应用单个数据变更到服务端，包含变更级幂等检查、实体类型分发及幂等记录保存。
	 * 如果变更已被处理过，则直接返回之前的结果（标记为 DUPLICATE）；
	 * 否则根据实体类型分发到对应的处理逻辑，并在成功后保存幂等记录。
	 *
	 * @param userId   当前用户 ID
	 * @param deviceId 发起变更的设备 ID
	 * @param change   同步变更对象，包含操作类型、实体信息及版本信息
	 * @param parsed   已校验并解析的 payload 对象（WorkRecordDTO 或 SettingsDTO）
	 * @return 该变更的处理结果，包含状态、新版本及冲突解决信息
	 */
	private SyncPushItemResult applyChange(Long userId, String deviceId, SyncChange change, Object parsed) {
		// 变更级幂等检查：通过 changeId 判断此变更是否已被处理过
		BeatSyncReceipt receipt = receiptMapper.selectOne(new LambdaQueryWrapper<BeatSyncReceipt>()
				.eq(BeatSyncReceipt::getUserId, userId)
				.eq(BeatSyncReceipt::getReceiptType, ReceiptType.CHANGE)
				.eq(BeatSyncReceipt::getIdemKey, change.getChangeId()));
		// 如果已处理，反序列化之前的结果并标记为 DUPLICATE 后直接返回，不再重复执行
		if (receipt != null) {
			try {
				SyncPushItemResult result = objectMapper.readValue(receipt.getResponseBody(),
						SyncPushItemResult.class);
				result.setStatus(PushStatus.DUPLICATE);
				return result;
			} catch (JsonProcessingException e) {
				throw new IllegalStateException("变更幂等记录反序列化失败 changeId=" + change.getChangeId(), e);
			}
		}
		long now = System.currentTimeMillis();
		// 根据实体类型分发到对应的处理方法
		SyncPushItemResult result = switch (change.getEntityType()) {
			case WORK_RECORD -> applyWorkRecord(userId, deviceId, change, (WorkRecordDTO) parsed, now);
			case SETTINGS -> applySettings(userId, deviceId, change, (SettingsDTO) parsed, now);
			case GOAL -> applyGoal(userId, deviceId, change, (GoalDTO) parsed, now);
			case SCHEDULE -> applySchedule(userId, deviceId, change, (ScheduleDTO) parsed, now);
			case PAYROLL -> applyPayroll(userId, deviceId, change, (PayrollDTO) parsed, now);
			case NOTIFICATION -> applyNotification(userId, deviceId, change, (NotificationDTO) parsed, now);
//			default -> rejected(change, ErrorCode.INVALID_PARAM, "暂不支持的实体类型");
		};
		// 保存变更级幂等记录，仅记录成功处理的变更（ACCEPTED 或 CONFLICT）
		// REJECTED 的不保存幂等，因为客户端可能修复后重试；DUPLICATE 已提前返回
		if (result != null && result.getStatus() != PushStatus.REJECTED) {
			saveReceipt(userId, change.getChangeId(), result, now);
		}
		return result;
	}


	// 二、Push · 工时记录（WORK_RECORD）：A 新建 / B 墓碑恢复 / C 更新 / D 冲突副本 / E 删除


	/**
	 * 应用工作记录的同步变更，根据操作类型和当前记录状态决定处理策略。
	 * 支持 DELETE（删除）、CREATE（创建）和 UPDATE（更新/恢复）三种场景，
	 * 并处理版本冲突、墓碑记录恢复、冲突副本创建等复杂逻辑。
	 *
	 * @param userId   用户 ID
	 * @param deviceId 设备 ID
	 * @param change   同步变更信息
	 * @param dto      解析后的工作记录数据
	 * @param now      当前时间戳
	 * @return 该变更的处理结果
	 */
	private SyncPushItemResult applyWorkRecord(Long userId, String deviceId, SyncChange change,
	                                           WorkRecordDTO dto, long now) {
		// 查询当前记录状态（包括已删除的记录）
		BeatWorkRecord current = recordMapper.selectOne(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getId, change.getEntityId()));

		// E：客户端删除操作
		if (change.getOp() == SyncOp.DELETE) {
			// E1：记录不存在或已是墓碑状态，直接接受（幂等）
			if (current == null || Boolean.TRUE.equals(current.getDeleted())) {
				int version = current == null ? 0 : current.getVersion();
				return accepted(change, version, Resolution.NONE);
			}
			// E2：版本匹配，执行删除（逻辑删除，标记为墓碑）
			if (change.getBaseVersion().equals(current.getVersion())) {
				int newVersion = current.getVersion() + 1;
				// 乐观锁更新：标记为已删除并递增版本号
				int rows = recordMapper.update(null, new LambdaUpdateWrapper<BeatWorkRecord>()
						.eq(BeatWorkRecord::getId, change.getEntityId())
						.eq(BeatWorkRecord::getUserId, userId)
						.eq(BeatWorkRecord::getVersion, current.getVersion())
						.set(BeatWorkRecord::getDeleted, true)
						.set(BeatWorkRecord::getVersion, newVersion)
						.set(BeatWorkRecord::getClientUpdatedAt, change.getClientUpdatedAt())
						.set(BeatWorkRecord::getOriginDeviceId, deviceId)
						.set(BeatWorkRecord::getUpdatedAt, now));
				if (rows != 1) {
					throw new IllegalStateException("删除工时记录失败 entityId=" + change.getEntityId());
				}
				// 删除关联的所有工作分段
				segmentMapper.delete(new LambdaQueryWrapper<BeatWorkSegment>()
						.eq(BeatWorkSegment::getUserId, userId)
						.eq(BeatWorkSegment::getRecordId, change.getEntityId()));
				// DELETE 操作的变更日志无需保存快照（payload = null）
				saveChangeLog(userId, change, SyncOp.DELETE, newVersion, deviceId, null);
				return accepted(change, newVersion, Resolution.NONE);
			}
			// E3：版本不匹配，拒绝删除并返回服务端当前状态
			SyncPushItemResult result = accepted(change, current.getVersion(), Resolution.SERVER_KEPT);
			result.setStatus(PushStatus.CONFLICT);
			result.setServerPayload(snapshotOf(userId, current));
			return result;
		}

		// A：记录不存在，创建新记录
		if (current == null) {
			return createRecord(userId, deviceId, change, dto);
		}

		// B/C/D：记录已存在，判断是墓碑恢复还是正常更新
		boolean tombstone = Boolean.TRUE.equals(current.getDeleted());
		// D：非墓碑且版本不匹配，创建冲突副本（新 UUID）
		if (!tombstone && !change.getBaseVersion().equals(current.getVersion())) {
			// 生成新的 UUID 作为冲突副本的 ID
			String uuid = IdUtils.uuid();
			BeatWorkRecord record = BeanUtil.copyProperties(dto, BeatWorkRecord.class,
					"id", "updatedAt", "conflictOf", "version", "deleted");
			record.setId(uuid);
			record.setUserId(userId);
			record.setVersion(1);
			record.setDeleted(false);
			record.setConflictOf(current.getId());  // 标记冲突来源
			record.setClientUpdatedAt(change.getClientUpdatedAt());
			record.setOriginDeviceId(deviceId);
			if (record.getCrossDay() == null) {
				record.setCrossDay(false);
			}
			if (record.getSource() == null) {
				record.setSource(WorkSource.TIMER);
			}
			recordMapper.insert(record);
			// 冲突副本的分段也需要换新 UUID，避免与原记录的分段冲突
			List<BeatWorkSegment> segs = insertSegments(userId, uuid, dto.getSegments(), true);
			// 变更日志中记录新的 UUID 和冲突副本数据
			saveChangeLog(userId, change, uuid, SyncOp.UPSERT, 1, deviceId, WorkRecordConverter.toDto(record, segs));
			// 返回冲突结果，包含服务端当前记录和新创建的冲突副本
			SyncPushItemResult result = accepted(change, current.getVersion(), Resolution.CONFLICT_COPY_CREATED);
			result.setStatus(PushStatus.CONFLICT);
			result.setServerPayload(snapshotOf(userId, current));  // 服务端的原记录
			result.setConflictCopy(objectMapper.valueToTree(WorkRecordConverter.toDto(record, segs)));  // 新建的副本
			return result;
		}

		// B/C：覆盖更新原记录
		// B：墓碑记录被更新，标记为恢复（Resolution.RESTORED_BY_UPDATE）
		// C：正常更新且版本匹配（Resolution.NONE）
		return overwriteRecord(userId, deviceId, change, dto, current, now,
				tombstone ? Resolution.RESTORED_BY_UPDATE : Resolution.NONE);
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
	private SyncPushItemResult createRecord(Long userId, String deviceId, SyncChange change,
	                                        WorkRecordDTO dto) {
		// 预检1：记录 ID 是否被其他用户占用（记录主键是全局唯一的 UUID）
		Long other = recordMapper.selectCount(new LambdaQueryWrapper<BeatWorkRecord>()
				.ne(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getId, change.getEntityId()));
		if (other > 0) {
			throw new ChangeRejectedException(ErrorCode.INVALID_PARAM);
		}
		// 预检2：分段 ID 是否合法且未被占用
		checkSegmentIds(userId, change.getEntityId(), dto.getSegments());

		BeatWorkRecord record = BeanUtil.copyProperties(dto, BeatWorkRecord.class,
				"updatedAt", "conflictOf", "version", "deleted");
		record.setId(change.getEntityId());
		record.setUserId(userId);
		record.setVersion(1);  // 新建记录初始版本为 1
		record.setDeleted(false);
		record.setClientUpdatedAt(change.getClientUpdatedAt());
		record.setOriginDeviceId(deviceId);
		// 设置默认值
		if (record.getCrossDay() == null) {
			record.setCrossDay(false);
		}
		if (record.getSource() == null) {
			record.setSource(WorkSource.TIMER);
		}
		try {
			recordMapper.insert(record);
		} catch (DuplicateKeyException e) {
			// 并发场景：预检通过后，其他请求抢先插入了相同 ID
			// 此时尚未写入分段和变更日志，可以安全拒绝
			return rejected(change, ErrorCode.INVALID_PARAM, null);
		}
		// 插入分段，使用客户端提供的原始 ID
		List<BeatWorkSegment> segs = insertSegments(userId, change.getEntityId(), dto.getSegments(), false);
		// 记录变更日志，包含完整的新建记录快照
		saveChangeLog(userId, change, SyncOp.UPSERT, 1, deviceId, WorkRecordConverter.toDto(record, segs));
		return accepted(change, 1, Resolution.NONE);
	}

	/**
	 * 覆盖更新指定工时记录，并同步替换其分段数据。
	 * 该方法会先校验待写入的分段 ID，随后基于当前记录版本执行乐观锁更新。
	 * 更新成功后删除原有分段并插入新的分段数据，最后重新读取记录、保存变更日志，
	 * 并返回本次同步推送的处理结果。
	 *
	 * @param userId     用户 ID
	 * @param deviceId   发起同步的设备 ID
	 * @param change     同步变更信息，包含实体 ID、客户端更新时间等数据
	 * @param dto        待覆盖写入的工时记录数据
	 * @param current    当前数据库中的工时记录，用于获取当前版本并进行乐观锁更新
	 * @param now        服务端当前时间戳，用于更新记录的更新时间
	 * @param resolution 本次同步冲突处理或合并决策结果
	 * @return 覆盖更新成功后的同步推送处理结果
	 * @throws IllegalStateException 当记录更新失败或乐观锁条件不匹配时抛出
	 */
	private SyncPushItemResult overwriteRecord(Long userId, String deviceId, SyncChange change,
	                                           WorkRecordDTO dto, BeatWorkRecord current,
	                                           long now, Resolution resolution) {
		// 预检分段 ID，必须在任何写库之前调用，防止分段 ID 冲突导致部分写入成功
		checkSegmentIds(userId, change.getEntityId(), dto.getSegments());

		int newVersion = current.getVersion() + 1;
		// 使用乐观锁更新记录，基于当前版本号进行条件更新
		int rows = recordMapper.update(null, new LambdaUpdateWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getId, change.getEntityId())
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getVersion, current.getVersion())
				.set(BeatWorkRecord::getVersion, newVersion)
				.set(BeatWorkRecord::getDeleted, false)
				.set(BeatWorkRecord::getClientUpdatedAt, change.getClientUpdatedAt())
				.set(BeatWorkRecord::getUpdatedAt, now)
				.set(BeatWorkRecord::getOriginDeviceId, deviceId)
				.set(BeatWorkRecord::getWorkDate, dto.getWorkDate())
				.set(BeatWorkRecord::getStartAt, dto.getStartAt())
				.set(BeatWorkRecord::getEndAt, dto.getEndAt())
				.set(BeatWorkRecord::getDurationMs, dto.getDurationMs())
				.set(BeatWorkRecord::getTotalEarnCents, dto.getTotalEarnCents())
				.set(BeatWorkRecord::getShift, dto.getShift())
				.set(BeatWorkRecord::getNote, dto.getNote())
				.set(BeatWorkRecord::getCrossDay, Boolean.TRUE.equals(dto.getCrossDay()))
				.set(BeatWorkRecord::getSource, dto.getSource() != null ? dto.getSource() : WorkSource.TIMER)
				.set(BeatWorkRecord::getTags, dto.getTags() == null ? null : toJson(dto.getTags()))
				.set(BeatWorkRecord::getRuleSnapshot,
						dto.getRuleSnapshot() == null ? null : toJson(dto.getRuleSnapshot())));
		if (rows != 1) {
			throw new IllegalStateException("更新工时记录失败 entityId=" + change.getEntityId());
		}
		// 删除原有分段（墓碑记录的分段通常已删，这里删除操作是幂等的）
		segmentMapper.delete(new LambdaQueryWrapper<BeatWorkSegment>()
				.eq(BeatWorkSegment::getUserId, userId)
				.eq(BeatWorkSegment::getRecordId, change.getEntityId()));
		// 插入新分段，使用原始 ID（不生成新 UUID）
		List<BeatWorkSegment> segs = insertSegments(userId, change.getEntityId(), dto.getSegments(), false);
		// 重新查询记录以获取完整的更新后状态（此时版本已是 newVersion）
		BeatWorkRecord record = recordMapper.selectOne(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getId, change.getEntityId())
				.eq(BeatWorkRecord::getUserId, userId));
		// 保存变更日志，记录完整的更新后快照
		saveChangeLog(userId, change, SyncOp.UPSERT, newVersion, deviceId, WorkRecordConverter.toDto(record, segs));
		return accepted(change, newVersion, resolution);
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
	private List<BeatWorkSegment> insertSegments(Long userId, String recordId,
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
	 * parts 字段由实体上的 JacksonTypeHandler 自动序列化为 JSON 存储。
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
		s.setParts(seg.getParts());  // JacksonTypeHandler 自动转 JSON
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
	private void checkSegmentIds(Long userId, String recordId, List<WorkSegmentDTO> segments) {
		List<String> segIds = segments.stream().map(WorkSegmentDTO::getId).toList();
		if (segIds.isEmpty()) {
			return;
		}
		// 检查同一批次内是否有重复的分段 ID
		if (segIds.stream().distinct().count() != segIds.size()) {
			throw new ChangeRejectedException(ErrorCode.INVALID_PARAM);
		}
		// 检查这些 ID 是否被其他用户或其他记录占用
		Long conflict = segmentMapper.selectCount(new LambdaQueryWrapper<BeatWorkSegment>()
				.in(BeatWorkSegment::getId, segIds)
				.and(w -> w.ne(BeatWorkSegment::getUserId, userId)
						.or().ne(BeatWorkSegment::getRecordId, recordId)));
		if (conflict > 0) {
			throw new ChangeRejectedException(ErrorCode.INVALID_PARAM);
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
	private JsonNode snapshotOf(Long userId, BeatWorkRecord record) {
		// 查询该记录的所有分段，按序号升序排列
		List<BeatWorkSegment> segs = segmentMapper.selectList(new LambdaQueryWrapper<BeatWorkSegment>()
				.eq(BeatWorkSegment::getUserId, userId)
				.eq(BeatWorkSegment::getRecordId, record.getId())
				.orderByAsc(BeatWorkSegment::getSegmentNo));
		return objectMapper.valueToTree(WorkRecordConverter.toDto(record, segs));
	}


	// 三、Push · 设置（SETTINGS）：F 新建 / G 直接更新 / H 字段级合并


	/**
	 * 应用设置类实体的同步变更。
	 * F：记录不存在，直接创建（version=1）；
	 * G：baseVersion == 当前 version，客户端数据整体接受；
	 * H：版本冲突，按字段级时间戳合并（需求 5.9）。
	 *
	 * @param userId   用户 ID
	 * @param deviceId 设备 ID
	 * @param change   同步变更对象
	 * @param dto      设置数据
	 * @param now      当前时间戳
	 * @return 变更处理结果
	 */
	private SyncPushItemResult applySettings(Long userId, String deviceId, SyncChange change, SettingsDTO dto,
	                                         long now) {
		// 设置每个用户只有一条，主键即 userId
		BeatUserSettings current = settingsMapper.selectById(userId);
		// F：记录不存在，直接创建
		if (current == null) {
			BeatUserSettings created = buildSettings(dto);
			created.setUserId(userId);
			created.setVersion(1);
			created.setClientUpdatedAt(change.getClientUpdatedAt() != null ? change.getClientUpdatedAt() : now);
			created.setOriginDeviceId(deviceId);
			settingsMapper.insert(created);
			saveChangeLog(userId, change, SyncOp.UPSERT, 1, deviceId, toSettingsDto(created));
			return accepted(change, 1, Resolution.NONE);
		}
		// G 整体接受；H 先做字段级合并，得到目标状态
		boolean fastPath = change.getBaseVersion().equals(current.getVersion());
		BeatUserSettings target = fastPath ? buildSettings(dto) : mergeSettings(current, dto, change);
		int newVersion = current.getVersion() + 1;
		// 为防止某些字段在客户端不传的时候为null导致服务器错误
		if (target.getTimerReminderMinutes() == null) target.setTimerReminderMinutes(current.getTimerReminderMinutes());
		if (target.getMotivationSource() == null) target.setMotivationSource(current.getMotivationSource());
		if (target.getOnboarded() == null) target.setOnboarded(current.getOnboarded());
		// fastPath：客户端的字段时间和服务端已有的合并，客户端没传的不要丢
		if (fastPath) {
			Map<String, Long> times = new HashMap<>();
			if (current.getFieldUpdatedAt() != null) {
				times.putAll(current.getFieldUpdatedAt());
			}
			if (dto.getFieldUpdatedAt() != null) {
				times.putAll(dto.getFieldUpdatedAt());
			}
			target.setFieldUpdatedAt(times.isEmpty() ? null : times);
		}
		// 乐观锁更新：version 匹配才生效
		int rows = settingsMapper.update(null, setAllSettingsFields(new LambdaUpdateWrapper<BeatUserSettings>()
				.eq(BeatUserSettings::getUserId, userId)
				.eq(BeatUserSettings::getVersion, current.getVersion()), target)
				.set(BeatUserSettings::getVersion, newVersion)
				.set(BeatUserSettings::getClientUpdatedAt, change.getClientUpdatedAt())
				.set(BeatUserSettings::getOriginDeviceId, deviceId)
				.set(BeatUserSettings::getUpdatedAt, now));
		if (rows != 1) {
			throw new IllegalStateException("更新用户设置失败 userId=" + userId);
		}
		// 用更新后的真实落库状态做变更日志快照，供其他设备 Pull 到合并结果
		SettingsDTO snapshot = toSettingsDto(settingsMapper.selectById(userId));
		saveChangeLog(userId, change, SyncOp.UPSERT, newVersion, deviceId, snapshot);
		if (fastPath) {
			return accepted(change, newVersion, Resolution.NONE);
		}
		// H：冲突已按字段级合并，返回 CONFLICT + 合并后的权威内容，客户端据此对齐本地
		SyncPushItemResult result = accepted(change, newVersion, Resolution.FIELD_MERGED);
		result.setStatus(PushStatus.CONFLICT);
		result.setServerPayload(objectMapper.valueToTree(snapshot));
		return result;
	}

	/**
	 * 版本冲突时的字段级合并（需求 5.9 规则 H）：
	 * 对每个合并单位，clientTime = dto.fieldUpdatedAt[该项]（缺省 change.clientUpdatedAt），
	 * serverTime = current.fieldUpdatedAt[该项]（缺省 current.clientUpdatedAt，再缺省 0）；
	 * clientTime > serverTime 才采用客户端值和时间，否则（含相等）保留服务端。
	 *
	 * @param current 服务端当前设置
	 * @param dto     客户端推送的设置
	 * @param change  同步变更对象
	 * @return 合并后的设置实体（同步元数据由调用方更新）
	 */
	private BeatUserSettings mergeSettings(BeatUserSettings current, SettingsDTO dto, SyncChange change) {
		// 先整体保留服务端值，客户端胜出的合并单位再逐个覆盖
		BeatUserSettings merged = BeanUtil.copyProperties(current, BeatUserSettings.class);
		Map<String, Long> mergedTimes = new HashMap<>();
		if (current.getFieldUpdatedAt() != null) {
			mergedTimes.putAll(current.getFieldUpdatedAt());
		}
		for (String unit : SETTINGS_MERGE_UNITS) {
			long clientTime = fieldTime(dto.getFieldUpdatedAt(), unit, change.getClientUpdatedAt());
			long serverTime = fieldTime(current.getFieldUpdatedAt(), unit, current.getClientUpdatedAt());
			if (clientTime > serverTime) {
				mergedTimes.put(unit, clientTime);
				applyClientUnit(merged, dto, unit);
			}
		}
		merged.setFieldUpdatedAt(mergedTimes);
		return merged;
	}

	/**
	 * 读取某个合并单位的最后修改时间：
	 * 优先取字段级时间戳，没有则回退整体时间戳，再没有为 0。
	 *
	 * @param fieldUpdatedAt 字段级时间戳（可能为 null）
	 * @param unit           合并单位名
	 * @param fallback       整体修改时间（可能为 null）
	 * @return 该单位的最后修改时间
	 */
	private long fieldTime(Map<String, Long> fieldUpdatedAt, String unit, Long fallback) {
		Long time = fieldUpdatedAt != null ? fieldUpdatedAt.get(unit) : null;
		if (time == null) {
			time = fallback;
		}
		return time != null ? time : 0L;
	}

	/**
	 * 把客户端胜出的合并单位的值覆盖到合并结果上（payRule 四个字段整体覆盖）。
	 *
	 * @param merged 合并结果实体
	 * @param dto    客户端设置
	 * @param unit   合并单位名
	 */
	private void applyClientUnit(BeatUserSettings merged, SettingsDTO dto, String unit) {
		switch (unit) {
			case "payRule" -> {
				PayRule payRule = dto.getPayRule();
				merged.setPayMode(payRule.getPayMode());
				merged.setBaseRateCents(payRule.getBaseRateCents());
				merged.setOvertimeThresholdMinutes(payRule.getOvertimeThresholdMinutes());
				merged.setCustomRates(payRule.getCustomRates());
			}
			case "switches" -> merged.setSwitches(dto.getSwitches());
			case "timerReminderMinutes" -> merged.setTimerReminderMinutes(dto.getTimerReminderMinutes());
			case "motivationSource" -> merged.setMotivationSource(dto.getMotivationSource());
			case "customMotivations" -> merged.setCustomMotivations(dto.getCustomMotivations());
			case "theme" -> merged.setTheme(dto.getTheme());
			case "onboarded" -> merged.setOnboarded(dto.getOnboarded());
			case "toolsOrder" -> merged.setToolsOrder(dto.getToolsOrder());
			case "toolsHidden" -> merged.setToolsHidden(dto.getToolsHidden());
			default -> { /* 未知合并单位不处理 */ }
		}
	}

	/**
	 * 为更新语句显式设置所有设置字段（包括置 null，避免实体更新跳过 null 值导致旧值残留）。
	 *
	 * @param wrapper 更新条件构造器
	 * @param s       目标设置状态
	 * @return 追加了全部字段 SET 子句的更新条件构造器
	 */
	private LambdaUpdateWrapper<BeatUserSettings> setAllSettingsFields(LambdaUpdateWrapper<BeatUserSettings> wrapper,
	                                                                   BeatUserSettings s) {
		return wrapper
				.set(BeatUserSettings::getPayMode, s.getPayMode())
				.set(BeatUserSettings::getBaseRateCents, s.getBaseRateCents())
				.set(BeatUserSettings::getOvertimeThresholdMinutes, s.getOvertimeThresholdMinutes())
				.set(BeatUserSettings::getCustomRates, jsonOrNull(s.getCustomRates()))
				.set(BeatUserSettings::getSwitches, jsonOrNull(s.getSwitches()))
				.set(BeatUserSettings::getTimerReminderMinutes, s.getTimerReminderMinutes())
				.set(BeatUserSettings::getMotivationSource, s.getMotivationSource())
				.set(BeatUserSettings::getCustomMotivations, jsonOrNull(s.getCustomMotivations()))
				.set(BeatUserSettings::getTheme, jsonOrNull(s.getTheme()))
				.set(BeatUserSettings::getOnboarded, s.getOnboarded())
				.set(BeatUserSettings::getToolsOrder, jsonOrNull(s.getToolsOrder()))
				.set(BeatUserSettings::getToolsHidden, jsonOrNull(s.getToolsHidden()))
				.set(BeatUserSettings::getFieldUpdatedAt, jsonOrNull(s.getFieldUpdatedAt()));
	}

	/**
	 * 根据设置 DTO 构建设置实体。
	 *
	 * @param dto 设置数据
	 * @return 设置实体
	 */
	private BeatUserSettings buildSettings(SettingsDTO dto) {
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
	private SettingsDTO toSettingsDto(BeatUserSettings s) {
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
	 * 根据已接受的同步变更创建推送结果，并填充变更标识、实体信息、状态、新版本号及冲突解决结果。
	 *
	 * @param change     已接受的同步变更对象，用于获取变更标识、实体类型和实体标识
	 * @param newVersion 变更被接受后生成的新版本号
	 * @param resolution 本次变更对应的解决结果
	 * @return 表示该同步变更已被接受的推送结果
	 */
	private SyncPushItemResult accepted(SyncChange change, int newVersion, Resolution resolution) {
		SyncPushItemResult r = new SyncPushItemResult();
		r.setChangeId(change.getChangeId());
		r.setEntityType(change.getEntityType());
		r.setEntityId(change.getEntityId());
		r.setStatus(PushStatus.ACCEPTED);
		r.setNewVersion(newVersion);
		r.setResolution(resolution);
		return r;
	}

	/**
	 * 构建表示同步变更被拒绝的单条推送结果。
	 *
	 * @param change  被拒绝的同步变更项，用于填充变更 ID、实体类型和实体 ID
	 * @param code    拒绝原因对应的业务错误码
	 * @param message 自定义错误说明；为空时使用错误码默认说明
	 * @return 状态为拒绝的同步推送单条结果
	 */
	private SyncPushItemResult rejected(SyncChange change, ErrorCode code, String message) {
		SyncPushItemResult r = new SyncPushItemResult();
		r.setChangeId(change.getChangeId());
		r.setEntityType(change.getEntityType());
		r.setEntityId(change.getEntityId());
		r.setStatus(PushStatus.REJECTED);
		r.setErrorCode(code.getCode());
		r.setErrorMessage(message != null ? message : code.getMessage());
		return r;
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
	 * @param snapshot 实体完整快照（WorkRecordDTO/SettingsDTO），DELETE 操作传 null
	 */
	private void saveChangeLog(Long userId, SyncChange change, SyncOp op, Integer version,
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
	private void saveChangeLog(Long userId, SyncChange change, String entityId, SyncOp op, Integer version,
	                           String deviceId, Object snapshot) {
		BeatSyncChange log = new BeatSyncChange();
		log.setUserId(userId);
		log.setEntityType(change.getEntityType());
		log.setEntityId(entityId);
		log.setOp(op);
		log.setVersion(version);
		log.setOriginDeviceId(deviceId);
		try {
			// 序列化失败属于服务端异常，直接抛 IllegalStateException 让整条 push 回滚
			log.setPayload(snapshot != null ? objectMapper.writeValueAsString(snapshot) : null);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("变更日志序列化失败 changeId=" + change.getChangeId(), e);
		}
		syncChangeMapper.insert(log);
	}

	/**
	 * 保存变更级幂等记录，用于防止同一变更被重复执行。
	 * 记录包含变更 ID、处理结果和过期时间，客户端重试时可直接返回缓存的结果。
	 *
	 * @param userId   用户 ID
	 * @param changeId 变更 ID（幂等键）
	 * @param result   变更处理结果
	 * @param now      当前时间戳
	 * @throws IllegalStateException 当结果序列化失败时抛出
	 */
	private void saveReceipt(Long userId, String changeId, SyncPushItemResult result, long now) {
		BeatSyncReceipt r = new BeatSyncReceipt();
		r.setUserId(userId);
		r.setReceiptType(ReceiptType.CHANGE);
		r.setIdemKey(changeId);
		try {
			r.setResponseBody(objectMapper.writeValueAsString(result));
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("变更幂等记录序列化失败 changeId=" + changeId, e);
		}
		r.setHttpStatus(200);
		// 设置过期时间，过期后幂等记录可被清理
		r.setExpiresAt(now + Duration.ofDays(bizProps.getIdempotency().getRetentionDays()).toMillis());
		receiptMapper.insert(r);
	}

	/**
	 * 拉取服务端的增量变更，客户端通过游标定位起始位置。
	 *
	 * @param userId   用户 ID
	 * @param cursor   客户端上次拉取的游标位置
	 * @param limit    本次拉取的最大变更数量
	 * @param deviceId 设备 ID
	 * @return 增量变更列表和新的游标
	 */
	@Override
	public SyncPullResult pull(Long userId, String cursor, Integer limit, String deviceId) {
		chkDevice(userId, deviceId);
		int maxLimit = bizProps.getSync().getPullMaxLimit();
		int pageLimit = limit == null
				? bizProps.getSync().getPullDefaultLimit()
				: Math.max(1, Math.min(limit, maxLimit));
		long cursorId = 0;
		if (cursor != null && !cursor.isBlank()) {
			try {
				cursorId = Long.parseLong(cursor.trim());
			} catch (NumberFormatException e) {
				cursorId = -1;   // 标记为无效
			}
		}
		long now = System.currentTimeMillis();
		if (cursorId < 0) {
			// 游标不是数字或者是负数：返回 fullSyncRequired = true
			return toPullResult(new ArrayList<>(), false, "0", true, now);
		}
		// 校验游标是否还是有效
		if (cursorId > 0) {
			// 根据用户id和日志id来查一条以判断是否有效
			BeatSyncChange change = syncChangeMapper.selectOne(new LambdaQueryWrapper<BeatSyncChange>()
					.eq(BeatSyncChange::getUserId, userId)
					.eq(BeatSyncChange::getId, cursorId));
			// 没查到，无效，让前端重新拉取从0开始
			if (change == null) {
				return toPullResult(new ArrayList<>(), false, "0", true, now);
			}
			long days = TimeUnit.MILLISECONDS.toDays(now - change.getCreatedAt());
			long tombstoneRetentionDays = bizProps.getSync().getTombstoneRetentionDays();
			// 创建时间早于墓碑保留天数，无效，让前端重新拉取从0开始
			if (days >= tombstoneRetentionDays) {
				return toPullResult(new ArrayList<>(), false, "0", true, now);
			}
		}
		List<BeatSyncChange> rows = syncChangeMapper.selectList(new LambdaQueryWrapper<BeatSyncChange>()
				.eq(BeatSyncChange::getUserId, userId)
				.gt(BeatSyncChange::getId, cursorId)
				.orderByAsc(BeatSyncChange::getId)
				.last("LIMIT " + (pageLimit + 1)));
		boolean hasMore = rows.size() > pageLimit;
		int pageSize = Math.min(rows.size(), pageLimit);
		List<SyncServerChange> changes = new ArrayList<>();
		for (int i = 0; i < pageSize; i++) {
			changes.add(toServerChange(rows.get(i)));
		}
		// 最后一条返回的变更的 id；本页没有数据时，游标保持不变
		String nextCursor = pageSize > 0 ? String.valueOf(rows.get(pageSize - 1).getId()) : String.valueOf(cursorId);
		updateDevice(userId, deviceId, now);
		return toPullResult(changes, hasMore, nextCursor, false, now);

	}

	/**
	 * 将变更日志行转换为 Pull 返回的条目。
	 * seq 为日志 id 的字符串形式；DELETE 的 payload 为 null，不能解析。
	 *
	 * @throws IllegalStateException 快照 JSON 解析失败（服务端数据损坏）
	 */
	private SyncServerChange toServerChange(BeatSyncChange change) {
		SyncServerChange serverChange = new SyncServerChange();
		serverChange.setSeq(String.valueOf(change.getId()));
		serverChange.setEntityId(change.getEntityId());
		serverChange.setEntityType(change.getEntityType());
		serverChange.setOp(change.getOp());
		serverChange.setVersion(change.getVersion());
		serverChange.setOriginDeviceId(change.getOriginDeviceId());
		serverChange.setUpdatedAt(change.getCreatedAt());
		// DELETE 的 payload 为空，保持 null
		if (change.getOp() == SyncOp.UPSERT && change.getPayload() != null) {
			try {
				serverChange.setPayload(objectMapper.readTree(change.getPayload()));
			} catch (JsonProcessingException e) {
				throw new IllegalStateException(
						"变更日志快照解析失败 seq=" + change.getId()
								+ " entityType=" + change.getEntityType()
								+ " entityId=" + change.getEntityId(), e);
			}
		}
		return serverChange;
	}

	/**
	 * 构建 Pull 响应。
	 *
	 * @param changes          本页变更列表
	 * @param hasMore          是否还有更多
	 * @param nextCursor       客户端下次拉取使用的游标
	 * @param fullSyncRequired 游标失效、客户端需从 0 全量拉取
	 * @param now              服务端当前时间
	 */
	private SyncPullResult toPullResult(List<SyncServerChange> changes, Boolean hasMore, String nextCursor,
	                                    Boolean fullSyncRequired, Long now) {
		SyncPullResult r = new SyncPullResult();
		r.setChanges(changes);
		r.setHasMore(hasMore);
		r.setNextCursor(nextCursor);
		r.setFullSyncRequired(fullSyncRequired);
		r.setServerTime(now);
		return r;
	}

	/**
	 * 查询同步状态：服务端游标、设备最后同步时间、各实体数量、是否有进行中的计时。
	 *
	 * @param userId   用户 ID
	 * @param deviceId 设备 ID
	 * @return 同步状态视图对象
	 */
	@Override
	public SyncStatusVO status(Long userId, String deviceId) {
		// 校验设备，同时拿到设备记录（用于 lastSyncAt）
		SysUserDevice device = chkDevice(userId, deviceId);
		// 服务端游标：该用户 beat_sync_change 的最大 id，没有任何日志时为 "0"
		BeatSyncChange lastChange = syncChangeMapper.selectOne(new LambdaQueryWrapper<BeatSyncChange>()
				.eq(BeatSyncChange::getUserId, userId)
				.orderByDesc(BeatSyncChange::getId)
				.last("LIMIT 1"));
		String serverCursor = lastChange != null ? String.valueOf(lastChange.getId()) : "0";
		// 设备只有一个 last_sync_at 字段，push / pull 共用；从未同步过时为 null
		Long lastSyncAt = device.getLastSyncAt();
		// ---- 各实体数量（带软删除标记的表只统计 deleted=0）----
		Integer settingsCount = settingsMapper.selectCount(new LambdaQueryWrapper<BeatUserSettings>()
				.eq(BeatUserSettings::getUserId, userId)).intValue();
		Integer payrollCount = payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getDeleted, 0)
				.eq(BeatPayroll::getUserId, userId)).intValue();
		Integer notificationCount = notificationMapper.selectCount(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getDeleted, 0)
				.eq(BeatNotification::getUserId, userId)).intValue();
		Integer segmentCount = segmentMapper.selectCount(new LambdaQueryWrapper<BeatWorkSegment>()
				.eq(BeatWorkSegment::getUserId, userId)).intValue();
		Integer goalCount = goalMapper.selectCount(new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getUserId, userId)
				.eq(BeatGoal::getDeleted, 0)).intValue();
		Integer recordCount = recordMapper.selectCount(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getDeleted, 0)
		).intValue();
		Integer scheduleCount = scheduleMapper.selectCount(new LambdaQueryWrapper<BeatSchedule>()
				.eq(BeatSchedule::getUserId, userId)
				.eq(BeatSchedule::getDeleted, 0)
		).intValue();
		EntityCounts entityCounts = new EntityCounts();
		entityCounts.setGoals(goalCount);
		entityCounts.setSettings(settingsCount);
		entityCounts.setNotifications(notificationCount);
		entityCounts.setPayrolls(payrollCount);
		entityCounts.setSegments(segmentCount);
		entityCounts.setWorkRecords(recordCount);
		entityCounts.setSchedules(scheduleCount);
		// 是否有进行中的计时（RUNNING / PAUSED）
		Long timerCount = timerSessionMapper.selectCount(new LambdaQueryWrapper<BeatTimerSession>()
				.eq(BeatTimerSession::getUserId, userId)
				.in(BeatTimerSession::getStatus, TimerStatus.RUNNING, TimerStatus.PAUSED));
		Boolean hasActiveTimer = timerCount > 0;
		SyncStatusVO vo = new SyncStatusVO();
		vo.setEntityCounts(entityCounts);
		vo.setHasActiveTimer(hasActiveTimer);
		vo.setLastPullAt(lastSyncAt);
		vo.setLastPushAt(lastSyncAt);
		vo.setServerCursor(serverCursor);
		return vo;
	}

	/**
	 * 获取用户的云同步授权状态。
	 *
	 * @param userId 用户 ID
	 * @return 授权状态视图对象
	 */
	@Override
	public SyncConsentVO getConsent(Long userId) {
		return toVo(requireUser(userId));
	}

	/**
	 * 更新用户的云同步授权状态。
	 * 用户同意时需校验隐私政策版本，撤销时清空授权记录并记录撤销时间。
	 *
	 * @param userId 用户 ID
	 * @param req    授权请求，包含同意状态和政策版本
	 * @return 更新后的授权状态视图对象
	 * @throws BizException 当隐私政策版本不匹配时抛出
	 */
	@Override
	public SyncConsentVO updateConsent(Long userId, SyncConsentRequest req) {
		long now = System.currentTimeMillis();
		if (Boolean.TRUE.equals(req.getConsented())) {
			// 校验隐私政策版本：常量放前面避免空指针，req.getPolicyVersion() 为 null 时直接判为不匹配
			if (!bizProps.getConsent().getCurrentPolicyVersion().equals(req.getPolicyVersion())) {
				throw new BizException(ErrorCode.INVALID_PARAM, "隐私政策版本不匹配");
			}
			// 记录同意时间、政策版本，并清空撤销时间
			userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
					.eq(SysUser::getId, userId)
					.set(SysUser::getSyncConsentAt, now)
					.set(SysUser::getSyncConsentVersion, req.getPolicyVersion())
					.set(SysUser::getSyncConsentRevokedAt, null)
					.set(SysUser::getUpdatedAt, now));
		} else {
			// 撤销授权：清空同意记录，记录撤销时间
			revokeConsent(userId, now);
		}
		return toVo(requireUser(userId));
	}

	/**
	 * 撤回云同步同意：清空同意时间和政策版本，记录撤回时间。
	 * 用 Wrapper 的 set 才能把字段置 null（updateById 会忽略 null）。
	 */
	private void revokeConsent(Long userId, long now) {
		userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
				.eq(SysUser::getId, userId)
				.set(SysUser::getSyncConsentAt, null)
				.set(SysUser::getSyncConsentVersion, null)
				.set(SysUser::getSyncConsentRevokedAt, now)
				.set(SysUser::getUpdatedAt, now));
	}

	/**
	 * 查询用户并校验用户存在性。
	 *
	 * @param userId 用户 ID
	 * @return 用户实体
	 * @throws BizException 当用户不存在时抛出未认证异常
	 */
	private SysUser requireUser(Long userId) {
		SysUser user = userMapper.selectById(userId);
		if (user == null) {
			throw new BizException(ErrorCode.UNAUTHENTICATED);
		}
		return user;
	}

	/**
	 * 将用户实体转换为授权状态视图对象。
	 * 判断授权是否有效：需同时满足授权时间存在且政策版本与当前版本一致。
	 *
	 * @param user 用户实体
	 * @return 授权状态视图对象
	 */
	private SyncConsentVO toVo(SysUser user) {
		String current = bizProps.getConsent().getCurrentPolicyVersion();
		SyncConsentVO vo = new SyncConsentVO();
		// 授权有效的条件：有授权时间且政策版本匹配当前版本
		vo.setConsented(user.getSyncConsentAt() != null && current.equals(user.getSyncConsentVersion()));
		vo.setConsentedAt(user.getSyncConsentAt());
		vo.setConsentedPolicyVersion(user.getSyncConsentVersion());
		vo.setCurrentPolicyVersion(current);
		vo.setRevokedAt(user.getSyncConsentRevokedAt());
		return vo;
	}

	/**
	 * 清除用户的云端数据（PRV-012）：物理删除业务数据、同步日志与幂等记录，清除设备详情，并撤回云同步同意。
	 * 不删除账号、会话和设备记录；整个过程在同一事务内完成。
	 *
	 * @param userId 用户 ID
	 * @param req    清除数据请求参数
	 * @return 清除结果
	 */
	@Override
	@Transactional(rollbackFor = Exception.class)
	public ClearCloudDataResult clearCloudData(Long userId, ClearCloudDataRequest req) {
		// 对用户行加锁，与 push 串行化，避免清除过程中有并发写入
		userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
				.eq(SysUser::getId, userId)
				.last("FOR UPDATE"));
		long now = System.currentTimeMillis();
		// 物理删除各业务表数据（全部按 user_id 限定），与注销清理共用同一份删除逻辑，记录每张表的删除行数
		EntityCounts deleted = jobUtils.deleteUserCloudData(userId);
		// 清除设备的详情字段（保留 device_id / app_version / status 等，设备本身不删除）
		deviceMapper.update(null, new LambdaUpdateWrapper<SysUserDevice>()
				.eq(SysUserDevice::getUserId, userId)
				.set(SysUserDevice::getDeviceName, null)
				.set(SysUserDevice::getDeviceModel, null)
				.set(SysUserDevice::getOsVersion, null)
				.set(SysUserDevice::getDeviceType, null)
				.set(SysUserDevice::getLastSyncAt, null)
				.set(SysUserDevice::getUpdatedAt, now));
		// 清除数据同时停用云同步（撤回同意）
		revokeConsent(userId, now);
		ClearCloudDataResult result = new ClearCloudDataResult();
		result.setDeleted(deleted);
		result.setClearedAt(now);
		result.setConsented(false);
		return result;
	}

	/**
	 * 目标（GOAL）的 Push 落库：按「较新者生效」规则决策后写库、写变更日志并返回单条结果。
	 * 注意：DELETE 操作时 dto 为 null，实体 id 一律取 change.getEntityId()。
	 *
	 * @param dto UPSERT 时为解析好的目标内容，DELETE 时为 null
	 */
	private SyncPushItemResult applyGoal(Long userId, String deviceId, SyncChange change,
	                                     GoalDTO dto, long now) {
		String goalId = change.getEntityId();

		// 1. 查当前行（带 user_id，不加 deleted 条件：墓碑也要查出来）
		BeatGoal current = goalMapper.selectOne(new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getUserId, userId)
				.eq(BeatGoal::getId, goalId));

		// 2/3. 用数据库里的行组装决策元数据（行不存在传 null），并据此决策
		LwwAction action = decide(change.getOp(), change.getBaseVersion(),
				change.getClientUpdatedAt(), metaOf(current));

		return switch (action) {
			// 新建
			case INSERT -> {
				// 预检：这个 id 是否已被别的用户占用（用户自己的行上面已经查过了）
				Long used = goalMapper.selectCount(new LambdaQueryWrapper<BeatGoal>()
						.eq(BeatGoal::getId, goalId));
				if (used > 0) {
					// 用和 A 分支相同的通用文案，不透露"属于别人"
					yield rejected(change, ErrorCode.INVALID_PARAM, "实体 id 不可用");
				}
				BeatGoal goal = BeanUtil.copyProperties(dto, BeatGoal.class, "updatedAt", "version", "deleted");
				// 显式用预检过的 entityId 作主键，防止 dto 里携带的 id 与归属预检用的 id 不一致
				goal.setId(goalId);
				goal.setUserId(userId);
				fillSyncMeta(goal, change.getClientUpdatedAt(), deviceId, now);
				goalMapper.insert(goal);
				saveChangeLog(userId, change, SyncOp.UPSERT, 1, deviceId, toGoalDto(reload(userId, goalId)));
				yield accepted(change, 1, Resolution.NONE);
			}
			// 覆盖更新 / 墓碑恢复：做的事一样（恢复多了 deleted=false，更新时它本来就是 false）
			case UPDATE, RESTORE -> {
				// decide 保证走到这里时行必然存在，防御性兜底
				requireRow(current, "目标", goalId);
				int newVersion = current.getVersion() + 1;
				int rows = goalMapper.update(null, new LambdaUpdateWrapper<BeatGoal>()
						.eq(BeatGoal::getUserId, userId)
						.eq(BeatGoal::getId, goalId)
						.eq(BeatGoal::getVersion, current.getVersion())   // 乐观条件：服务端当前版本
						.set(BeatGoal::getName, dto.getName())
						.set(BeatGoal::getTargetAmountCents, dto.getTargetAmountCents())
						// 以下三列可为空，.set(列, null) 才能清空
						.set(BeatGoal::getTargetDate, dto.getTargetDate())
						.set(BeatGoal::getRewardText, dto.getRewardText())
						.set(BeatGoal::getAchievedAt, dto.getAchievedAt())
						.set(BeatGoal::getVersion, newVersion)
						.set(BeatGoal::getDeleted, false)
						.set(BeatGoal::getClientUpdatedAt, change.getClientUpdatedAt())
						.set(BeatGoal::getOriginDeviceId, deviceId)
						.set(BeatGoal::getUpdatedAt, now));
				if (rows != 1) {
					throw new IllegalStateException("更新目标失败 entityId=" + goalId);
				}
				// 快照取写入后的行，保证版本、updatedAt 是服务端的值
				saveChangeLog(userId, change, SyncOp.UPSERT, newVersion, deviceId, toGoalDto(reload(userId, goalId)));
				yield accepted(change, newVersion, Resolution.NONE);
			}
			// 软删除（通用墓碑写入）
			case SOFT_DELETE -> softDeleteLww(goalMapper, "id", goalId, "目标",
					userId, deviceId, change, current, now);
			// 无事可做（行不存在或已是墓碑）：返回当前版本，没有行则为 0
			case NOOP -> accepted(change, current == null ? 0 : current.getVersion(), Resolution.NONE);
			// 保留服务端：不写库、不写日志，返回服务端当前行的快照
			case KEEP_SERVER -> keepServerResult(change, current, "目标", toGoalDto(current));
		};
	}

	/**
	 * 重新读一遍当前行（用于生成写入后的快照）。
	 */
	private BeatGoal reload(Long userId, String goalId) {
		return goalMapper.selectOne(new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getUserId, userId)
				.eq(BeatGoal::getId, goalId));
	}

	/**
	 * 目标实体转 GoalDTO（用于变更日志快照和 serverPayload）。
	 */
	private GoalDTO toGoalDto(BeatGoal g) {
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


	// 四、Push · 较新者生效实体（目标/排班/台账/通知）的公共实现
	// 四类实体共用 decide 决策，落库骨架也一致，仅业务字段映射不同；
	// 以下公共方法消除四份 apply 方法里的重复片段。


	/**
	 * 用数据库当前行组装决策元数据。
	 *
	 * @param current 当前行；行不存在传 null（墓碑行要传实体本身，不是 null）
	 * @return 决策元数据；当前行为 null 时返回 null
	 */
	private CurrentMeta metaOf(SyncEntity current) {
		if (current == null) {
			return null;
		}
		CurrentMeta meta = new CurrentMeta();
		meta.version = current.getVersion();
		meta.deleted = Boolean.TRUE.equals(current.getDeleted());
		meta.updatedAt = current.getUpdatedAt();
		return meta;
	}

	/**
	 * decide 判定 UPDATE / RESTORE 时行必然存在，此为防御性兜底。
	 *
	 * @param current  当前行（可能为 null）
	 * @param label    实体中文名（异常信息用）
	 * @param entityId 同步实体 ID（异常信息用）
	 */
	private void requireRow(SyncEntity current, String label, String entityId) {
		if (current == null) {
			throw new IllegalStateException(label + "行不存在，无法更新 entityId=" + entityId);
		}
	}

	/**
	 * 为新建实体统一填充同步元数据：version=1、非墓碑、客户端修改时间、来源设备、服务端创建/更新时间。
	 * 四类 LWW 实体的 INSERT 分支共用。
	 *
	 * @param entity          待填充的新实体
	 * @param clientUpdatedAt 客户端修改时间
	 * @param deviceId        来源设备 ID
	 * @param now             服务端当前时间戳
	 */
	private void fillSyncMeta(SyncEntity entity, Long clientUpdatedAt, String deviceId, long now) {
		entity.setVersion(1);
		entity.setDeleted(false);
		entity.setClientUpdatedAt(clientUpdatedAt);
		entity.setOriginDeviceId(deviceId);
		entity.setCreatedAt(now);
		entity.setUpdatedAt(now);
	}

	/**
	 * KEEP_SERVER：不写库、不写日志，返回 CONFLICT + 服务端当前行的快照（客户端据此覆盖本地）。
	 *
	 * @param change      同步变更对象
	 * @param current     服务端当前行（decide 保证非空，方法内做防御性兜底）
	 * @param label       实体中文名（异常信息用）
	 * @param snapshotDto 当前行转成的 DTO（如 GoalDTO），会序列化进 serverPayload
	 * @return 状态为 CONFLICT 的单条推送结果
	 */
	private SyncPushItemResult keepServerResult(SyncChange change, SyncEntity current, String label,
	                                            Object snapshotDto) {
		// decide 保证走到这里时行必然存在，防御性兜底
		if (current == null) {
			throw new IllegalStateException(label + "行不存在，无法保留服务端版本 entityId="
					+ change.getEntityId());
		}
		SyncPushItemResult result = accepted(change, current.getVersion(), Resolution.SERVER_KEPT);
		result.setStatus(PushStatus.CONFLICT);
		result.setServerPayload(objectMapper.valueToTree(snapshotDto));
		return result;
	}

	/**
	 * SOFT_DELETE：LWW 实体通用墓碑写入，含行存在性校验、变更日志（DELETE 不带快照）与结果组装。
	 * 墓碑只改同步公共列（deleted/version/client_updated_at/origin_device_id/updated_at），
	 * 这些列名对四类实体完全一致（见 SyncEntity 与 sql/schema.sql），故用字符串列名绕开
	 * 各实体 Lambda 列引用无法泛型化的限制；WHERE 为 user_id + 自然键 + 当前版本（乐观锁）。
	 *
	 * @param mapper    实体 Mapper
	 * @param keyColumn 自然键列名（目标/台账/通知为 "id"，排班为 "schedule_date"）
	 * @param keyValue  自然键值
	 * @param label     实体中文名（异常信息用）
	 * @param current   服务端当前行（decide 保证非空，方法内做防御性兜底）
	 * @return 状态为 ACCEPTED 的单条推送结果
	 */
	private <E extends SyncEntity> SyncPushItemResult softDeleteLww(BaseMapper<E> mapper, String keyColumn,
	                                                                Object keyValue, String label, Long userId,
	                                                                String deviceId, SyncChange change,
	                                                                SyncEntity current, long now) {
		// decide 保证走到这里时行必然存在，防御性兜底
		if (current == null) {
			throw new IllegalStateException(label + "行不存在，无法删除 entityId=" + change.getEntityId());
		}
		int newVersion = current.getVersion() + 1;
		int rows = mapper.update(null, new UpdateWrapper<E>()
				.eq("user_id", userId)
				.eq(keyColumn, keyValue)
				.eq("version", current.getVersion())
				.set("deleted", true)
				.set("version", newVersion)
				.set("client_updated_at", change.getClientUpdatedAt())
				.set("origin_device_id", deviceId)
				.set("updated_at", now));
		if (rows != 1) {
			throw new IllegalStateException("删除" + label + "失败 entityId=" + change.getEntityId());
		}
		// DELETE 日志不带快照
		saveChangeLog(userId, change, SyncOp.DELETE, newVersion, deviceId, null);
		return accepted(change, newVersion, Resolution.NONE);
	}


	/**
	 * 排班（SCHEDULE）的 Push 落库。
	 * 与目标的差异：同步实体 ID 是日期 YYYY-MM-DD（不是表主键），按 user_id + schedule_date 定位行；
	 * 表主键是雪花 ID（ASSIGN_ID），插入时自动生成，不存在跨用户占用实体 ID 的问题。
	 * 注意：DELETE 操作时 dto 为 null。
	 *
	 * @param dto UPSERT 时为解析好的排班内容，DELETE 时为 null
	 */
	private SyncPushItemResult applySchedule(Long userId, String deviceId, SyncChange change,
	                                         ScheduleDTO dto, long now) {
		// 校验器已保证 entityId 是合法日期且与 dto.date 一致；解析失败属于服务端数据异常
		LocalDate scheduleDate;
		try {
			scheduleDate = LocalDate.parse(change.getEntityId());
		} catch (DateTimeParseException e) {
			throw new IllegalStateException("排班 entityId 日期格式非法 entityId=" + change.getEntityId(), e);
		}

		// 1. 查当前行（自然键 user_id + schedule_date，不加 deleted 条件：墓碑也要查出来）
		BeatSchedule current = scheduleMapper.selectOne(new LambdaQueryWrapper<BeatSchedule>()
				.eq(BeatSchedule::getUserId, userId)
				.eq(BeatSchedule::getScheduleDate, scheduleDate));

		// 2/3. 用数据库里的行组装决策元数据（行不存在传 null），并据此决策
		LwwAction action = decide(change.getOp(), change.getBaseVersion(),
				change.getClientUpdatedAt(), metaOf(current));

		return switch (action) {
			// 新建：主键由 ASSIGN_ID 自动生成，无跨用户 ID 冲突，直接插入
			case INSERT -> {
				BeatSchedule schedule = new BeatSchedule();
				schedule.setUserId(userId);
				schedule.setScheduleDate(scheduleDate);
				schedule.setShift(dto.getShift());
				fillSyncMeta(schedule, change.getClientUpdatedAt(), deviceId, now);
				try {
					scheduleMapper.insert(schedule);
				} catch (DuplicateKeyException e) {
					// 并发场景：唯一键 (user_id, schedule_date) 被抢先写入（如迁移批次），安全拒绝
					yield rejected(change, ErrorCode.INVALID_PARAM, "实体 id 不可用");
				}
				// 变更日志的 entity_id 是日期字符串（saveChangeLog 取 change.getEntityId()）
				saveChangeLog(userId, change, SyncOp.UPSERT, 1, deviceId,
						toScheduleDto(reloadSchedule(userId, scheduleDate)));
				yield accepted(change, 1, Resolution.NONE);
			}
			// 覆盖更新 / 墓碑恢复：做的事一样（恢复多了 deleted=false，更新时它本来就是 false）
			case UPDATE, RESTORE -> {
				// decide 保证走到这里时行必然存在，防御性兜底
				requireRow(current, "排班", change.getEntityId());
				int newVersion = current.getVersion() + 1;
				int rows = scheduleMapper.update(null, new LambdaUpdateWrapper<BeatSchedule>()
						.eq(BeatSchedule::getUserId, userId)
						.eq(BeatSchedule::getScheduleDate, scheduleDate)
						.eq(BeatSchedule::getVersion, current.getVersion())   // 乐观条件：服务端当前版本
						.set(BeatSchedule::getShift, dto.getShift())
						.set(BeatSchedule::getVersion, newVersion)
						.set(BeatSchedule::getDeleted, false)
						.set(BeatSchedule::getClientUpdatedAt, change.getClientUpdatedAt())
						.set(BeatSchedule::getOriginDeviceId, deviceId)
						.set(BeatSchedule::getUpdatedAt, now));
				if (rows != 1) {
					throw new IllegalStateException("更新排班失败 entityId=" + change.getEntityId());
				}
				// 快照取写入后的行，保证版本、updatedAt 是服务端的值
				saveChangeLog(userId, change, SyncOp.UPSERT, newVersion, deviceId,
						toScheduleDto(reloadSchedule(userId, scheduleDate)));
				yield accepted(change, newVersion, Resolution.NONE);
			}
			// 软删除（通用墓碑写入；排班自然键列是 schedule_date）
			case SOFT_DELETE -> softDeleteLww(scheduleMapper, "schedule_date", scheduleDate, "排班",
					userId, deviceId, change, current, now);
			// 无事可做（行不存在或已是墓碑）：返回当前版本，没有行则为 0
			case NOOP -> accepted(change, current == null ? 0 : current.getVersion(), Resolution.NONE);
			// 保留服务端：不写库、不写日志，返回服务端当前行的快照
			case KEEP_SERVER -> keepServerResult(change, current, "排班", toScheduleDto(current));
		};
	}

	/**
	 * 重新读一遍排班当前行（用于生成写入后的快照）。
	 */
	private BeatSchedule reloadSchedule(Long userId, LocalDate scheduleDate) {
		return scheduleMapper.selectOne(new LambdaQueryWrapper<BeatSchedule>()
				.eq(BeatSchedule::getUserId, userId)
				.eq(BeatSchedule::getScheduleDate, scheduleDate));
	}

	/**
	 * 排班实体转 ScheduleDTO（用于变更日志快照和 serverPayload）；同步实体 ID = 日期字符串。
	 */
	private ScheduleDTO toScheduleDto(BeatSchedule s) {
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
	 * 薪资台账（PAYROLL）的 Push 落库：与目标完全同构（UUID 主键 + 较新者生效）。
	 * 注意：received 列 NOT NULL，客户端缺省时按 false 落库。
	 * DELETE 操作时 dto 为 null。
	 *
	 * @param dto UPSERT 时为解析好的台账内容，DELETE 时为 null
	 */
	private SyncPushItemResult applyPayroll(Long userId, String deviceId, SyncChange change,
	                                        PayrollDTO dto, long now) {
		String payrollId = change.getEntityId();

		// 1. 查当前行（带 user_id，不加 deleted 条件：墓碑也要查出来）
		BeatPayroll current = payrollMapper.selectOne(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getId, payrollId));

		// 2/3. 用数据库里的行组装决策元数据（行不存在传 null），并据此决策
		LwwAction action = decide(change.getOp(), change.getBaseVersion(),
				change.getClientUpdatedAt(), metaOf(current));

		return switch (action) {
			// 新建
			case INSERT -> {
				// 预检：这个 id 是否已被别的用户占用（用户自己的行上面已经查过了）
				Long used = payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
						.eq(BeatPayroll::getId, payrollId));
				if (used > 0) {
					// 用和目标分支相同的通用文案，不透露"属于别人"
					yield rejected(change, ErrorCode.INVALID_PARAM, "实体 id 不可用");
				}
				BeatPayroll beatPayroll = queryRepeatPayroll(userId,dto, payrollId);
				if (beatPayroll != null) {
					yield keepServerResult(change, beatPayroll, "台账", toPayrollDto(beatPayroll));
				}
				BeatPayroll payroll = new BeatPayroll();
				payroll.setId(payrollId);
				payroll.setUserId(userId);
				payroll.setPayMonth(dto.getPayMonth());
				payroll.setPayDate(dto.getPayDate());
				payroll.setGrossCents(dto.getGrossCents());
				payroll.setNetCents(dto.getNetCents());
				// received 列 NOT NULL，客户端缺省按未到账处理
				payroll.setReceived(Boolean.TRUE.equals(dto.getReceived()));
				payroll.setNote(dto.getNote());
				fillSyncMeta(payroll, change.getClientUpdatedAt(), deviceId, now);
				payrollMapper.insert(payroll);
				saveChangeLog(userId, change, SyncOp.UPSERT, 1, deviceId,
						toPayrollDto(reloadPayroll(userId, payrollId)));
				yield accepted(change, 1, Resolution.NONE);
			}
			// 覆盖更新 / 墓碑恢复：做的事一样（恢复多了 deleted=false，更新时它本来就是 false）
			case UPDATE, RESTORE -> {
				// decide 保证走到这里时行必然存在，防御性兜底
				requireRow(current, "台账", payrollId);
				if (!dto.getPayMonth().equals(current.getPayMonth())) {
					BeatPayroll beatPayroll = queryRepeatPayroll(userId, dto, payrollId);
					if (beatPayroll != null) {
						yield keepServerResult(change, beatPayroll, "台账", toPayrollDto(beatPayroll));
					}
				}
				int newVersion = current.getVersion() + 1;
				int rows = payrollMapper.update(null, new LambdaUpdateWrapper<BeatPayroll>()
						.eq(BeatPayroll::getUserId, userId)
						.eq(BeatPayroll::getId, payrollId)
						.eq(BeatPayroll::getVersion, current.getVersion())   // 乐观条件：服务端当前版本
						.set(BeatPayroll::getPayMonth, dto.getPayMonth())
						// 以下列可为空，.set(列, null) 才能清空
						.set(BeatPayroll::getPayDate, dto.getPayDate())
						.set(BeatPayroll::getNote, dto.getNote())
						.set(BeatPayroll::getGrossCents, dto.getGrossCents())
						.set(BeatPayroll::getNetCents, dto.getNetCents())
						// received 列 NOT NULL，客户端缺省按未到账处理
						.set(BeatPayroll::getReceived, Boolean.TRUE.equals(dto.getReceived()))
						.set(BeatPayroll::getVersion, newVersion)
						.set(BeatPayroll::getDeleted, false)
						.set(BeatPayroll::getClientUpdatedAt, change.getClientUpdatedAt())
						.set(BeatPayroll::getOriginDeviceId, deviceId)
						.set(BeatPayroll::getUpdatedAt, now));
				if (rows != 1) {
					throw new IllegalStateException("更新台账失败 entityId=" + payrollId);
				}
				// 快照取写入后的行，保证版本、updatedAt 是服务端的值
				saveChangeLog(userId, change, SyncOp.UPSERT, newVersion, deviceId,
						toPayrollDto(reloadPayroll(userId, payrollId)));
				yield accepted(change, newVersion, Resolution.NONE);
			}
			// 软删除（通用墓碑写入）
			case SOFT_DELETE -> softDeleteLww(payrollMapper, "id", payrollId, "台账",
					userId, deviceId, change, current, now);
			// 无事可做（行不存在或已是墓碑）：返回当前版本，没有行则为 0
			case NOOP -> accepted(change, current == null ? 0 : current.getVersion(), Resolution.NONE);
			// 保留服务端：不写库、不写日志，返回服务端当前行的快照
			case KEEP_SERVER -> keepServerResult(change, current, "台账", toPayrollDto(current));
		};
	}

	/**
	 * 重新读一遍台账当前行（用于生成写入后的快照）。
	 */
	private BeatPayroll reloadPayroll(Long userId, String payrollId) {
		return payrollMapper.selectOne(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getId, payrollId));
	}

	/**
	 * 台账实体转 PayrollDTO（用于变更日志快照和 serverPayload）。
	 */
	private PayrollDTO toPayrollDto(BeatPayroll p) {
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

	private BeatPayroll queryRepeatPayroll(Long userId, PayrollDTO dto, String payrollId) {
		return payrollMapper.selectOne(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getPayMonth, dto.getPayMonth())
				.eq(BeatPayroll::getDeleted, false)
				.eq(BeatPayroll::getId, payrollId)
		);
	}

	/**
	 * 通知（NOTIFICATION）的 Push 落库：与目标完全同构（UUID 主键 + 较新者生效）。
	 * 注意：is_read 列 NOT NULL，客户端缺省时按 false（未读）落库；
	 * DTO 的 read / createdAt 对应实体的 isRead / occurredAt。
	 * DELETE 操作时 dto 为 null。
	 *
	 * @param dto UPSERT 时为解析好的通知内容，DELETE 时为 null
	 */
	private SyncPushItemResult applyNotification(Long userId, String deviceId, SyncChange change,
	                                             NotificationDTO dto, long now) {
		String notificationId = change.getEntityId();

		// 1. 查当前行（带 user_id，不加 deleted 条件：墓碑也要查出来）
		BeatNotification current = notificationMapper.selectOne(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId)
				.eq(BeatNotification::getId, notificationId));

		// 2/3. 用数据库里的行组装决策元数据（行不存在传 null），并据此决策
		LwwAction action = decide(change.getOp(), change.getBaseVersion(),
				change.getClientUpdatedAt(), metaOf(current));

		return switch (action) {
			// 新建
			case INSERT -> {
				// 预检：这个 id 是否已被别的用户占用（用户自己的行上面已经查过了）
				Long used = notificationMapper.selectCount(new LambdaQueryWrapper<BeatNotification>()
						.eq(BeatNotification::getId, notificationId));
			if (used > 0) {
				// 用和目标分支相同的通用文案，不透露"属于别人"
				yield rejected(change, ErrorCode.INVALID_PARAM, "实体 id 不可用");
			}
			// GOAL_ACHIEVED 去重：同一目标只保留一条该类型通知，命中则保留服务端已有行
			if (dto.getType() == NotificationType.GOAL_ACHIEVED && dto.getGoalId() != null) {
				BeatNotification dup = queryRepeatGoalAchievedNotification(userId, dto.getGoalId(), notificationId);
				if (dup != null) {
					yield keepServerResult(change, dup, "通知", toNotificationDto(dup));
				}
			}
			BeatNotification notification = new BeatNotification();
				notification.setId(notificationId);
				notification.setUserId(userId);
				notification.setType(dto.getType());
				notification.setTitle(dto.getTitle());
				// 以下列可为空，直接透传
				notification.setContent(dto.getContent());
				notification.setGoalId(dto.getGoalId());
				notification.setOccurredAt(dto.getCreatedAt());
				// is_read 列 NOT NULL，客户端缺省按未读处理
				notification.setIsRead(Boolean.TRUE.equals(dto.getRead()));
				fillSyncMeta(notification, change.getClientUpdatedAt(), deviceId, now);
				notificationMapper.insert(notification);
				saveChangeLog(userId, change, SyncOp.UPSERT, 1, deviceId,
						toNotificationDto(reloadNotification(userId, notificationId)));
				yield accepted(change, 1, Resolution.NONE);
			}
			// 覆盖更新 / 墓碑恢复：做的事一样（恢复多了 deleted=false，更新时它本来就是 false）
			case UPDATE, RESTORE -> {
				// decide 保证走到这里时行必然存在，防御性兜底
				requireRow(current, "通知", notificationId);
				// GOAL_ACHIEVED 去重：goalId 或 type 变化时检查是否指向别的目标的同类通知
				if (dto.getType() == NotificationType.GOAL_ACHIEVED && dto.getGoalId() != null
						&& (!dto.getGoalId().equals(current.getGoalId()) || dto.getType() != current.getType())) {
					BeatNotification dup = queryRepeatGoalAchievedNotification(userId, dto.getGoalId(), notificationId);
					if (dup != null) {
						yield keepServerResult(change, dup, "通知", toNotificationDto(dup));
					}
				}
				int newVersion = current.getVersion() + 1;
				int rows = notificationMapper.update(null, new LambdaUpdateWrapper<BeatNotification>()
						.eq(BeatNotification::getUserId, userId)
						.eq(BeatNotification::getId, notificationId)
						.eq(BeatNotification::getVersion, current.getVersion())   // 乐观条件：服务端当前版本
						.set(BeatNotification::getType, dto.getType())
						.set(BeatNotification::getTitle, dto.getTitle())
						// 以下列可为空，.set(列, null) 才能清空
						.set(BeatNotification::getContent, dto.getContent())
						.set(BeatNotification::getGoalId, dto.getGoalId())
						.set(BeatNotification::getOccurredAt, dto.getCreatedAt())
						// is_read 列 NOT NULL，客户端缺省按未读处理
						.set(BeatNotification::getIsRead, Boolean.TRUE.equals(dto.getRead()))
						.set(BeatNotification::getVersion, newVersion)
						.set(BeatNotification::getDeleted, false)
						.set(BeatNotification::getClientUpdatedAt, change.getClientUpdatedAt())
						.set(BeatNotification::getOriginDeviceId, deviceId)
						.set(BeatNotification::getUpdatedAt, now));
				if (rows != 1) {
					throw new IllegalStateException("更新通知失败 entityId=" + notificationId);
				}
				// 快照取写入后的行，保证版本、updatedAt 是服务端的值
				saveChangeLog(userId, change, SyncOp.UPSERT, newVersion, deviceId,
						toNotificationDto(reloadNotification(userId, notificationId)));
				yield accepted(change, newVersion, Resolution.NONE);
			}
			// 软删除（通用墓碑写入）
			case SOFT_DELETE -> softDeleteLww(notificationMapper, "id", notificationId, "通知",
					userId, deviceId, change, current, now);
			// 无事可做（行不存在或已是墓碑）：返回当前版本，没有行则为 0
			case NOOP -> accepted(change, current == null ? 0 : current.getVersion(), Resolution.NONE);
			// 保留服务端：不写库、不写日志，返回服务端当前行的快照
			case KEEP_SERVER -> keepServerResult(change, current, "通知", toNotificationDto(current));
		};
	}

	/**
	 * 重新读一遍通知当前行（用于生成写入后的快照）。
	 */
	private BeatNotification reloadNotification(Long userId, String notificationId) {
		return notificationMapper.selectOne(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId)
				.eq(BeatNotification::getId, notificationId));
	}

	/**
	 * GOAL_ACHIEVED 去重查询：同用户、同 goal_id、同类型、未删除，且排除当前这条通知。
	 *
	 * @return 命中的重复通知行；无重复返回 null
	 */
	private BeatNotification queryRepeatGoalAchievedNotification(Long userId, String goalId, String notificationId) {
		return notificationMapper.selectOne(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId)
				.eq(BeatNotification::getGoalId, goalId)
				.eq(BeatNotification::getType, NotificationType.GOAL_ACHIEVED)
				.eq(BeatNotification::getDeleted, false)
				.ne(BeatNotification::getId, notificationId));
	}

	/**
	 * 通知实体转 NotificationDTO（用于变更日志快照和 serverPayload）；实体的 isRead/occurredAt 对应 DTO 的 read/createdAt。
	 */
	private NotificationDTO toNotificationDto(BeatNotification n) {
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


	// 通用工具方法

	/**
	 * 校验设备已绑定到当前用户，并返回设备记录。
	 *
	 * @param userId   用户 ID
	 * @param deviceId 设备 ID
	 * @return 设备实体
	 * @throws BizException 设备不属于该用户时抛出 FORBIDDEN
	 */
	private SysUserDevice chkDevice(Long userId, String deviceId) {
		SysUserDevice userDevice = deviceMapper.selectOne(new LambdaQueryWrapper<SysUserDevice>()
				.eq(SysUserDevice::getUserId, userId)
				.eq(SysUserDevice::getDeviceId, deviceId));
		if (userDevice == null) {
			throw new BizException(ErrorCode.FORBIDDEN);
		}
		return userDevice;
	}

	/**
	 * 更新设备的最后同步时间（push / pull 成功后调用）。
	 * Wrapper 更新不会自动填充 updatedAt，需手动设置。
	 */
	private void updateDevice(Long userId, String deviceId, long now) {
		deviceMapper.update(null, new LambdaUpdateWrapper<SysUserDevice>()
				.eq(SysUserDevice::getUserId, userId)
				.eq(SysUserDevice::getDeviceId, deviceId)
				.set(SysUserDevice::getLastSyncAt, now)
				.set(SysUserDevice::getUpdatedAt, now));
	}

	/**
	 * 将对象序列化为 JSON 字符串。
	 *
	 * @param obj 待序列化的对象
	 * @return JSON 字符串
	 * @throws IllegalStateException 序列化失败时抛出
	 */
	private String toJson(Object obj) {
		try {
			return objectMapper.writeValueAsString(obj);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("对象序列化为 JSON 失败", e);
		}
	}

	/**
	 * 对象为 null 时返回 null，否则序列化为 JSON。
	 * Wrapper 的 set 不会应用 JacksonTypeHandler，JSON 列必须手动序列化。
	 */
	private String jsonOrNull(Object v) {
		return v == null ? null : toJson(v);
	}

	static class CurrentMeta {
		int version;
		boolean deleted;
		Long updatedAt;
	}

	/**
	 * 「较新者生效」决策：根据操作类型、客户端版本/时间与服务端当前行的元数据，决定该怎么处理。
	 * 纯函数，不访问数据库；供目标、日程、工资单、通知四类实体共用。
	 *
	 * @param op              操作类型（UPSERT / DELETE）
	 * @param baseVersion     客户端编辑时所基于的服务端版本（新建为 0；null 按 0 处理，避免拆箱 NPE）
	 * @param clientUpdatedAt 客户端修改时间（毫秒），可为 null，null 按 0 处理（永远不算"更新"）
	 * @param current         服务端当前行的元数据；行不存在时传 null（墓碑行也要传，不是 null）
	 * @return 应执行的动作
	 */
	private LwwAction decide(SyncOp op, Integer baseVersion, Long clientUpdatedAt, CurrentMeta current) {
		long clientTime = clientUpdatedAt == null ? 0 : clientUpdatedAt;
		// 校验器保证 baseVersion 非空，这里再兜底一次，防止 null 拆箱 NPE 导致整条 push 回滚
		int base = baseVersion == null ? 0 : baseVersion;

		if (op == SyncOp.UPSERT) {
			// 服务端没有这一行：新建
			if (current == null) {
				return LwwAction.INSERT;
			}
			// 行的 updated_at 正常都由 fillSyncMeta 赋值，防御性判空，null 按 0 处理
			long serverTime = current.updatedAt == null ? 0 : current.updatedAt;
			// 「客户端更新」：严格大于，时间相等不算
			boolean clientNewer = clientTime > serverTime;
			// 墓碑：只看时间，不看版本。客户端更新则恢复，否则保留服务端（墓碑）
			if (current.deleted) {
				return clientNewer ? LwwAction.RESTORE : LwwAction.KEEP_SERVER;
			}
			// 正常行：版本一致，或版本不一致但客户端更新，则覆盖；否则保留服务端
			if (base == current.version || clientNewer) {
				return LwwAction.UPDATE;
			}
			return LwwAction.KEEP_SERVER;
		}

		// ---- DELETE ----
		// 行不存在或已经是墓碑：无事可做（幂等）
		if (current == null || current.deleted) {
			return LwwAction.NOOP;
		}
		// 正常行：版本一致，或客户端更新，则软删除；否则保留服务端
		if (base == current.version
				|| clientTime > (current.updatedAt == null ? 0 : current.updatedAt)) {
			return LwwAction.SOFT_DELETE;
		}
		return LwwAction.KEEP_SERVER;
	}
}