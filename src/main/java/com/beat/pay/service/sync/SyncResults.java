package com.beat.pay.service.sync;

import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.dto.sync.SyncPushItemResult;
import com.beat.pay.enums.PushStatus;
import com.beat.pay.enums.Resolution;

/**
 * 单条推送结果的公共组装方法。
 */
public final class SyncResults {

	private SyncResults() {
	}

	/**
	 * 根据已接受的同步变更创建推送结果，并填充变更标识、实体信息、状态、新版本号及冲突解决结果。
	 */
	public static SyncPushItemResult accepted(SyncChange change, int newVersion, Resolution resolution) {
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
	 */
	public static SyncPushItemResult rejected(SyncChange change, ErrorCode code, String message) {
		SyncPushItemResult r = new SyncPushItemResult();
		r.setChangeId(change.getChangeId());
		r.setEntityType(change.getEntityType());
		r.setEntityId(change.getEntityId());
		r.setStatus(PushStatus.REJECTED);
		r.setErrorCode(code.getCode());
		r.setErrorMessage(message != null ? message : code.getMessage());
		return r;
	}
}
