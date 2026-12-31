package com.beat.pay.service.sync.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.beat.pay.converter.WorkRecordConverter;
import com.beat.pay.dto.record.WorkRecordDTO;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.dto.sync.SyncPushItemResult;
import com.beat.pay.entity.BeatWorkRecord;
import com.beat.pay.entity.BeatWorkSegment;
import com.beat.pay.enums.EntityType;
import com.beat.pay.enums.PushStatus;
import com.beat.pay.enums.Resolution;
import com.beat.pay.enums.SyncOp;
import com.beat.pay.enums.WorkSource;
import com.beat.pay.mapper.BeatWorkRecordMapper;
import com.beat.pay.mapper.BeatWorkSegmentMapper;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.service.sync.SyncEntityHandler;
import com.beat.pay.service.sync.SyncResults;
import com.beat.pay.util.IdUtils;
import com.beat.pay.validator.SyncPayloadValidator;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * 工时记录（WORK_RECORD）的同步处理器。
 * 特殊逻辑：墓碑恢复、冲突副本创建、分段替换，直接实现 SyncEntityHandler。
 */
@Component
public class WorkRecordSyncHandler implements SyncEntityHandler<WorkRecordDTO> {

	private final BeatWorkRecordMapper recordMapper;
	private final BeatWorkSegmentMapper segmentMapper;
	private final SyncPayloadValidator payloadValidator;
	private final ObjectMapper objectMapper;
	private final SyncWriteSupport syncWriteSupport;

	public WorkRecordSyncHandler(BeatWorkRecordMapper recordMapper, BeatWorkSegmentMapper segmentMapper,
	                             SyncPayloadValidator payloadValidator, ObjectMapper objectMapper,
	                             SyncWriteSupport syncWriteSupport) {
		this.recordMapper = recordMapper;
		this.segmentMapper = segmentMapper;
		this.payloadValidator = payloadValidator;
		this.objectMapper = objectMapper;
		this.syncWriteSupport = syncWriteSupport;
	}

	@Override
	public EntityType type() {
		return EntityType.WORK_RECORD;
	}

	@Override
	public WorkRecordDTO parse(SyncChange change) {
		return (WorkRecordDTO) payloadValidator.validateAndParse(change);
	}

	/**
	 * 应用工作记录的同步变更，根据操作类型和当前记录状态决定处理策略。
	 * 支持 DELETE（删除）、CREATE（创建）和 UPDATE（更新/恢复）三种场景，
	 * 并处理版本冲突、墓碑记录恢复、冲突副本创建等复杂逻辑。
	 */
	@Override
	public SyncPushItemResult apply(Long userId, String deviceId, SyncChange change, WorkRecordDTO dto, long now) {
		// 查询当前记录状态（包括已删除的记录）
		BeatWorkRecord current = recordMapper.selectOne(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getId, change.getEntityId()));

		// E：客户端删除操作
		if (change.getOp() == SyncOp.DELETE) {
			// E1：记录不存在或已是墓碑状态，直接接受（幂等）
			if (current == null || Boolean.TRUE.equals(current.getDeleted())) {
				int version = current == null ? 0 : current.getVersion();
				return SyncResults.accepted(change, version, Resolution.NONE);
			}
			// E2：版本匹配，执行删除（逻辑删除，标记为墓碑）
			if (change.getBaseVersion().equals(current.getVersion())) {
				int newVersion = current.getVersion() + 1;
				// 乐观锁更新：标记为已删除并递增版本号
				int rows = recordMapper.update(null,
						new LambdaUpdateWrapper<BeatWorkRecord>()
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
				syncWriteSupport.saveChangeLog(userId, change, SyncOp.DELETE, newVersion, deviceId, null);
				return SyncResults.accepted(change, newVersion, Resolution.NONE);
			}
			// E3：版本不匹配，拒绝删除并返回服务端当前状态
			SyncPushItemResult result = SyncResults.accepted(change, current.getVersion(), Resolution.SERVER_KEPT);
			result.setStatus(PushStatus.CONFLICT);
			result.setServerPayload(syncWriteSupport.snapshotOf(userId, current));
			return result;
		}

		// A：记录不存在，创建新记录
		if (current == null) {
			return createRecord(userId, deviceId, change, dto, null);
		}

		// B/C/D：记录已存在，判断是墓碑恢复还是正常更新
		boolean tombstone = Boolean.TRUE.equals(current.getDeleted());
		// D：非墓碑且版本不匹配，创建冲突副本（新 UUID）
		if (!tombstone && !change.getBaseVersion().equals(current.getVersion())) {
			// 生成新的 UUID 作为冲突副本的 ID
			String uuid = IdUtils.uuid();
			BeatWorkRecord record = BeanUtil.copyProperties(dto, BeatWorkRecord.class, "id", "updatedAt",
					"conflictOf", "version", "deleted");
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
			List<BeatWorkSegment> segs = syncWriteSupport.insertSegments(userId, uuid, dto.getSegments(), true);
			// 变更日志中记录新的 UUID 和冲突副本数据
			syncWriteSupport.saveChangeLog(userId, change, uuid, SyncOp.UPSERT, 1, deviceId,
					WorkRecordConverter.toDto(record, segs));
			// 返回冲突结果，包含服务端当前记录和新创建的冲突副本
			SyncPushItemResult result = SyncResults.accepted(change, current.getVersion(),
					Resolution.CONFLICT_COPY_CREATED);
			result.setStatus(PushStatus.CONFLICT);
			result.setServerPayload(syncWriteSupport.snapshotOf(userId, current));  // 服务端的原记录
			result.setConflictCopy(objectMapper.valueToTree(WorkRecordConverter.toDto(record, segs)));  // 新建的副本
			return result;
		}

		// B/C：覆盖更新原记录
		// B：墓碑记录被更新，标记为恢复（Resolution.RESTORED_BY_UPDATE）
		// C：正常更新且版本匹配（Resolution.NONE）
		return overwriteRecord(userId, deviceId, change, dto, current, now,
				tombstone ? Resolution.RESTORED_BY_UPDATE : Resolution.NONE);
	}

	private SyncPushItemResult createRecord(Long userId, String deviceId, SyncChange change, WorkRecordDTO dto,
	                                        WorkSource forcedSource) {
		// 公共落库流程：预检 → 组装并插入记录 → 写分段 → 写变更日志
		syncWriteSupport.insertWorkRecord(userId, deviceId, change, dto, forcedSource);
		return SyncResults.accepted(change, 1, Resolution.NONE);
	}

	/**
	 * 覆盖更新指定工时记录，并同步替换其分段数据。
	 */
	private SyncPushItemResult overwriteRecord(Long userId, String deviceId, SyncChange change, WorkRecordDTO dto,
	                                           BeatWorkRecord current, long now, Resolution resolution) {
		// 预检分段 ID，必须在任何写库之前调用，防止分段 ID 冲突导致部分写入成功
		syncWriteSupport.checkSegmentIds(userId, change.getEntityId(), dto.getSegments());

		int newVersion = current.getVersion() + 1;
		// 使用乐观锁更新记录，基于当前版本号进行条件更新
		int rows = recordMapper.update(null,
				new LambdaUpdateWrapper<BeatWorkRecord>()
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
		List<BeatWorkSegment> segs = syncWriteSupport.insertSegments(userId, change.getEntityId(),
				dto.getSegments(), false);
		// 重新查询记录以获取完整的更新后状态（此时版本已是 newVersion）
		BeatWorkRecord record = recordMapper.selectOne(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getId, change.getEntityId())
				.eq(BeatWorkRecord::getUserId, userId));
		// 保存变更日志，记录完整的更新后快照
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, newVersion, deviceId,
				WorkRecordConverter.toDto(record, segs));
		return SyncResults.accepted(change, newVersion, resolution);
	}

	private String toJson(Object obj) {
		try {
			return objectMapper.writeValueAsString(obj);
		} catch (tools.jackson.core.JacksonException e) {
			throw new IllegalStateException("对象序列化为 JSON 失败", e);
		}
	}

	@Override
	public void purge(Long userId) {
		// 先删子表分段，再删工时记录
		segmentMapper.delete(new LambdaQueryWrapper<BeatWorkSegment>()
				.eq(BeatWorkSegment::getUserId, userId));
		recordMapper.delete(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId));
	}
}
