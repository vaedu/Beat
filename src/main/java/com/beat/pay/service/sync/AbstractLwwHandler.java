package com.beat.pay.service.sync;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.dto.sync.SyncPushItemResult;
import com.beat.pay.entity.SyncEntity;
import com.beat.pay.enums.PushStatus;
import com.beat.pay.enums.Resolution;
import com.beat.pay.enums.SyncOp;
import com.beat.pay.service.support.SyncWriteSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import tools.jackson.databind.ObjectMapper;

/**
 * 「较新者生效」实体的公共落库流程：查当前行 → decide → 插入 / 覆盖更新 / 恢复 /
 * 软删除 / NOOP / 保留服务端。子类只提供 Mapper、字段映射、中文名与自身业务校验。
 */
@Slf4j
public abstract class AbstractLwwHandler<D, E extends SyncEntity> implements SyncEntityHandler<D> {

	private final BaseMapper<E> mapper;
	protected final SyncWriteSupport syncWriteSupport;
	private final ObjectMapper objectMapper;
	protected final String label;
	private final String keyColumn;

	protected AbstractLwwHandler(BaseMapper<E> mapper, SyncWriteSupport syncWriteSupport,
	                             ObjectMapper objectMapper, String label, String keyColumn) {
		this.mapper = mapper;
		this.syncWriteSupport = syncWriteSupport;
		this.objectMapper = objectMapper;
		this.label = label;
		this.keyColumn = keyColumn;
	}

	@Override
	public final SyncPushItemResult apply(Long userId, String deviceId, SyncChange change, D dto, long now) {
		E current = selectCurrent(userId, change);
		LwwAction action = LwwDecider.decide(change.getOp(), change.getBaseVersion(),
				change.getClientUpdatedAt(), LwwDecider.metaOf(current));
		return switch (action) {
			case INSERT -> insert(userId, deviceId, change, dto, now);
			case UPDATE, RESTORE -> update(userId, deviceId, change, dto, current, now);
			case SOFT_DELETE -> softDelete(userId, deviceId, change, current, now);
			case NOOP -> SyncResults.accepted(change, current == null ? 0 : current.getVersion(), Resolution.NONE);
			case KEEP_SERVER -> keepServerResult(change, current);
		};
	}

	/**
	 * 按 user_id + 自然键查询当前行（含墓碑）。
	 */
	protected abstract E selectCurrent(Long userId, SyncChange change);

	/**
	 * 写入后重新读取当前行，用于生成变更日志快照与保留服务端结果。
	 */
	protected abstract E reload(Long userId, SyncChange change);

	/**
	 * 当前行转成对外 DTO。
	 */
	protected abstract Object snapshot(E entity);

	/**
	 * 软删除时定位自然键的值（UUID 实体为 entityId，排班为 scheduleDate）。
	 */
	protected abstract Object keyValue(SyncChange change);

	/**
	 * 组装新建实体并填充同步元数据。
	 */
	protected abstract E buildNew(Long userId, String deviceId, SyncChange change, D dto, long now);

	/**
	 * 覆盖更新 / 恢复：执行乐观锁更新并返回新版本号。
	 */
	protected abstract int updateRow(Long userId, String deviceId, SyncChange change, D dto, E current, long now);

	/**
	 * INSERT 前的业务校验；返回非 null 表示提前结束（拒绝或保留服务端）。
	 */
	protected SyncPushItemResult beforeInsert(Long userId, String deviceId, SyncChange change, D dto, long now) {
		return null;
	}

	/**
	 * UPDATE / RESTORE 前的业务校验；返回非 null 表示提前结束（拒绝或保留服务端）。
	 */
	protected SyncPushItemResult beforeUpdate(Long userId, String deviceId, SyncChange change, D dto, E current,
	                                          long now) {
		return null;
	}

	private SyncPushItemResult insert(Long userId, String deviceId, SyncChange change, D dto, long now) {
		SyncPushItemResult pre = beforeInsert(userId, deviceId, change, dto, now);
		if (pre != null) {
			return pre;
		}
		E entity = buildNew(userId, deviceId, change, dto, now);
		try {
			mapper.insert(entity);
		} catch (DuplicateKeyException e) {
			log.warn("{}ID发生主键冲突 userId={} changeId={} entityId={}", label, userId, change.getChangeId(),
					change.getEntityId());
			return SyncResults.rejected(change, ErrorCode.INVALID_PARAM, "实体 id 不可用");
		}
		// 快照取写入后的行，保证版本、updatedAt 是服务端的值
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1, deviceId,
				snapshot(reload(userId, change)));
		return SyncResults.accepted(change, 1, Resolution.NONE);
	}

	private SyncPushItemResult update(Long userId, String deviceId, SyncChange change, D dto, E current, long now) {
		requireRow(current, change);
		SyncPushItemResult pre = beforeUpdate(userId, deviceId, change, dto, current, now);
		if (pre != null) {
			return pre;
		}
		int newVersion = updateRow(userId, deviceId, change, dto, current, now);
		// 快照取写入后的行，保证版本、updatedAt 是服务端的值
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, newVersion, deviceId,
				snapshot(reload(userId, change)));
		return SyncResults.accepted(change, newVersion, Resolution.NONE);
	}

	private SyncPushItemResult softDelete(Long userId, String deviceId, SyncChange change, E current, long now) {
		if (current == null) {
			throw new IllegalStateException(label + "行不存在，无法删除 entityId=" + change.getEntityId());
		}
		int newVersion = current.getVersion() + 1;
		// 墓碑只改同步公共列；WHERE 为 user_id + 自然键 + 当前版本（乐观锁）
		int rows = mapper.update(null, new UpdateWrapper<E>()
				.eq("user_id", userId)
				.eq(keyColumn, keyValue(change))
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
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.DELETE, newVersion, deviceId, null);
		return SyncResults.accepted(change, newVersion, Resolution.NONE);
	}

	/**
	 * KEEP_SERVER：不写库、不写日志，返回 CONFLICT + 服务端当前行的快照（客户端据此覆盖本地）。
	 */
	protected SyncPushItemResult keepServerResult(SyncChange change, E current) {
		if (current == null) {
			throw new IllegalStateException(label + "行不存在，无法保留服务端版本 entityId=" + change.getEntityId());
		}
		SyncPushItemResult result = SyncResults.accepted(change, current.getVersion(), Resolution.SERVER_KEPT);
		result.setStatus(PushStatus.CONFLICT);
		result.setServerPayload(objectMapper.valueToTree(snapshot(current)));
		return result;
	}

	/**
	 * decide 判定 UPDATE / RESTORE 时行必然存在，此为防御性兜底。
	 */
	protected void requireRow(E current, SyncChange change) {
		if (current == null) {
			throw new IllegalStateException(label + "行不存在，无法更新 entityId=" + change.getEntityId());
		}
	}
}
