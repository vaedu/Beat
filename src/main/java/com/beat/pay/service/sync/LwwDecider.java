package com.beat.pay.service.sync;

import com.beat.pay.entity.SyncEntity;
import com.beat.pay.enums.SyncOp;

/**
 * 「较新者生效」决策：根据操作类型、客户端版本/时间与服务端当前行的元数据，决定该怎么处理。
 * 纯函数，不访问数据库。
 */
public final class LwwDecider {

	private LwwDecider() {
	}

	/**
	 * 用数据库当前行组装决策元数据。
	 *
	 * @param current 当前行；行不存在传 null（墓碑行要传实体本身，不是 null）
	 * @return 决策元数据；当前行为 null 时返回 null
	 */
	public static CurrentMeta metaOf(SyncEntity current) {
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
	 * @param op              操作类型（UPSERT / DELETE）
	 * @param baseVersion     客户端编辑时所基于的服务端版本（新建为 0；null 按 0 处理，避免拆箱 NPE）
	 * @param clientUpdatedAt 客户端修改时间（毫秒），可为 null，null 按 0 处理（永远不算"更新"）
	 * @param current         服务端当前行的元数据；行不存在时传 null（墓碑行也要传，不是 null）
	 * @return 应执行的动作
	 */
	public static LwwAction decide(SyncOp op, Integer baseVersion, Long clientUpdatedAt, CurrentMeta current) {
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
		if (base == current.version || clientTime > (current.updatedAt == null ? 0 : current.updatedAt)) {
			return LwwAction.SOFT_DELETE;
		}
		return LwwAction.KEEP_SERVER;
	}

	public static class CurrentMeta {
		int version;
		boolean deleted;
		Long updatedAt;
	}
}
