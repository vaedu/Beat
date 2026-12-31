package com.beat.pay.service.sync;

import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.dto.sync.SyncPushItemResult;
import com.beat.pay.enums.EntityType;

/**
 * 同步实体处理器：每种可同步实体一个实现，负责解析校验、落库应用与云端数据清理。
 * SyncServiceImpl 只保留流程控制与按类型分发，新增实体时只需新增一个处理器。
 */
public interface SyncEntityHandler<D> {

	EntityType type();

	/**
	 * 解析并校验单条变更的 payload；DELETE 返回 null。
	 */
	D parse(SyncChange change);

	/**
	 * 将单条变更应用到服务端并返回单条推送结果。
	 */
	SyncPushItemResult apply(Long userId, String deviceId, SyncChange change, D dto, long now);

	/**
	 * 物理清除该用户在本实体下的云端数据（清除云数据、注销清理共用）。
	 */
	void purge(Long userId);
}
