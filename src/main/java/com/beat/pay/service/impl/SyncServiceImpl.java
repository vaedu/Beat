package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ChangeRejectedException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.dto.sync.*;
import com.beat.pay.entity.BeatSyncChange;
import com.beat.pay.entity.BeatSyncReceipt;
import com.beat.pay.entity.BeatTimerSession;
import com.beat.pay.entity.SysUser;
import com.beat.pay.entity.SysUserDevice;
import com.beat.pay.enums.EntityType;
import com.beat.pay.enums.PushStatus;
import com.beat.pay.enums.ReceiptType;
import com.beat.pay.enums.SyncOp;
import com.beat.pay.enums.TimerStatus;
import com.beat.pay.mapper.BeatSyncChangeMapper;
import com.beat.pay.mapper.BeatSyncReceiptMapper;
import com.beat.pay.mapper.BeatTimerSessionMapper;
import com.beat.pay.mapper.SysUserDeviceMapper;
import com.beat.pay.mapper.SysUserMapper;
import com.beat.pay.model.EntityCounts;
import com.beat.pay.service.SyncService;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.service.sync.SyncEntityHandler;
import com.beat.pay.util.IdempotencyHelper;
import com.beat.pay.util.JobUtils;
import jakarta.annotation.PostConstruct;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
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
	private final ObjectMapper objectMapper;
	private final BizProperties bizProps;
	private final BeatSyncChangeMapper syncChangeMapper;
	private final BeatSyncReceiptMapper receiptMapper;
	private final BeatTimerSessionMapper timerSessionMapper;
	private final JobUtils jobUtils;
	private final SyncWriteSupport syncWriteSupport;
	private final List<SyncEntityHandler<?>> handlers;
	private final Map<EntityType, SyncEntityHandler<?>> handlerMap = new HashMap<>();

	@PostConstruct
	private void initHandlerMap() {
		for (SyncEntityHandler<?> handler : handlers) {
			if (handlerMap.put(handler.type(), handler) != null) {
				throw new IllegalStateException("重复的同步实体处理器：" + handler.type());
			}
		}
	}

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
		// 验证是否超限
		if (req.getChanges().size() > bizProps.getSync().getMaxChangesPerPush()) {
			throw new BizException(ErrorCode.PAYLOAD_TOO_LARGE);
		}
		// 2. 对用户行加锁，防止同一用户的并发推送互相干扰（特别是版本冲突检测）
		userMapper.selectOne(new LambdaQueryWrapper<SysUser>().eq(SysUser::getId, userId).last("FOR UPDATE"));
		// 3. 校验设备是否已绑定到当前用户，未绑定则拒绝推送
		syncWriteSupport.chkDevice(userId, req.getDeviceId());
		// 4. 请求级幂等：同一 idemKey 只执行一次，重复请求直接返回之前的结果
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, SyncPushResult.class, () -> {
			List<SyncPushItemResult> results = new ArrayList<>();
			// 逐条处理变更，确保单条失败不影响其他变更的处理
			for (SyncChange change : req.getChanges()) {
				try {
					// 按实体类型查表分发，解析与校验由各处理器负责
					SyncEntityHandler<?> handler = handlerMap.get(change.getEntityType());
					if (handler == null) {
						throw new ChangeRejectedException(ErrorCode.INVALID_PARAM,
								"暂不支持的实体类型：" + change.getEntityType());
					}
					Object parsed = handler.parse(change);
					results.add(applyChange(userId, req.getDeviceId(), change, handler, parsed));
				} catch (ChangeRejectedException e) {
					// 单条变更被拒绝时记录日志并标记为 REJECTED，不影响其他变更
					log.warn("变更被拒绝 changeId={} entityType={} entityId={} code={} msg={}", change.getChangeId(),
							change.getEntityType(), change.getEntityId(), e.getErrorCode().getCode(), e.getMessage());
					results.add(rejected(change, e.getErrorCode(), e.getMessage()));
				}
			}
			// 计算服务端游标：取该用户在 beat_sync_change 表中的最大 ID，用于客户端下次拉取
			String serverCursor = syncWriteSupport.maxCursor(userId);
			// 更新设备的最后同步时间，用于追踪设备活跃状态
			// 注意：LambdaUpdateWrapper 不会自动填充 updatedAt，需手动设置
			long now = System.currentTimeMillis();
			updateDevice(userId, req.getDeviceId(), now);
			SyncPushResult result = new SyncPushResult();
			result.setRequestId(req.getRequestId());
			result.setResults(results);
			result.setServerCursor(serverCursor);
			result.setServerTime(System.currentTimeMillis());
			return result;
		});
	}

	/**
	 * 应用单个数据变更到服务端，包含变更级幂等检查、实体类型分发及幂等记录保存。
	 * 如果变更已被处理过，则直接返回之前的结果（标记为 DUPLICATE）；
	 * 否则按实体类型调用对应处理器，并在成功后保存幂等记录。
	 */
	private SyncPushItemResult applyChange(Long userId, String deviceId, SyncChange change,
	                                       SyncEntityHandler<?> handler, Object parsed) {
		// 变更级幂等检查：通过 changeId 判断此变更是否已被处理过
		BeatSyncReceipt receipt =
				receiptMapper.selectOne(new LambdaQueryWrapper<BeatSyncReceipt>().eq(BeatSyncReceipt::getUserId,
						userId).eq(BeatSyncReceipt::getReceiptType, ReceiptType.CHANGE).eq(BeatSyncReceipt::getIdemKey
						, change.getChangeId()));
		// 如果已处理，反序列化之前的结果并标记为 DUPLICATE 后直接返回，不再重复执行
		if (receipt != null) {
			try {
				SyncPushItemResult result = objectMapper.readValue(receipt.getResponseBody(),
						SyncPushItemResult.class);
				result.setStatus(PushStatus.DUPLICATE);
				return result;
			} catch (JacksonException e) {
				throw new IllegalStateException("变更幂等记录反序列化失败 changeId=" + change.getChangeId(), e);
			}
		}
		long now = System.currentTimeMillis();
		SyncPushItemResult result = dispatch(handler, userId, deviceId, change, parsed, now);
		// 保存变更级幂等记录，仅记录成功处理的变更（accepted 或 CONFLICT）
		// REJECTED 的不保存幂等，因为客户端可能修复后重试；DUPLICATE 已提前返回
		if (result != null && result.getStatus() != PushStatus.REJECTED) {
			saveReceipt(userId, change.getChangeId(), result, now);
		}
		return result;
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private SyncPushItemResult dispatch(SyncEntityHandler handler, Long userId, String deviceId, SyncChange change,
	                                    Object parsed, long now) {
		return handler.apply(userId, deviceId, change, parsed, now);
	}

	/**
	 * 构建表示同步变更被拒绝的单条推送结果。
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
	 * 保存变更级幂等记录，用于防止同一变更被重复执行。
	 * 记录包含变更 ID、处理结果和过期时间，客户端重试时可直接返回缓存的结果。
	 */
	private void saveReceipt(Long userId, String changeId, SyncPushItemResult result, long now) {
		BeatSyncReceipt r = new BeatSyncReceipt();
		r.setUserId(userId);
		r.setReceiptType(ReceiptType.CHANGE);
		r.setIdemKey(changeId);
		try {
			r.setResponseBody(objectMapper.writeValueAsString(result));
		} catch (JacksonException e) {
			throw new IllegalStateException("变更幂等记录序列化失败 changeId=" + changeId, e);
		}
		r.setHttpStatus(200);
		// 设置过期时间，过期后幂等记录可被清理
		r.setExpiresAt(now + Duration.ofDays(bizProps.getIdempotency().getRetentionDays()).toMillis());
		receiptMapper.insert(r);
	}

	/**
	 * 拉取服务端的增量变更，客户端通过游标定位起始位置。
	 */
	@Override
	public SyncPullResult pull(Long userId, String cursor, Integer limit, String deviceId) {
		syncWriteSupport.chkDevice(userId, deviceId);
		int maxLimit = bizProps.getSync().getPullMaxLimit();
		int pageLimit = limit == null ? bizProps.getSync().getPullDefaultLimit() : Math.max(1, Math.min(limit,
				maxLimit));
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
			BeatSyncChange change =
					syncChangeMapper.selectOne(new LambdaQueryWrapper<BeatSyncChange>().eq(BeatSyncChange::getUserId,
							userId).eq(BeatSyncChange::getId, cursorId));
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
		List<BeatSyncChange> rows =
				syncChangeMapper.selectList(new LambdaQueryWrapper<BeatSyncChange>().eq(BeatSyncChange::getUserId,
						userId).gt(BeatSyncChange::getId, cursorId).orderByAsc(BeatSyncChange::getId).last("LIMIT " + (pageLimit + 1)));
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
			} catch (JacksonException e) {
				throw new IllegalStateException("变更日志快照解析失败 seq=" + change.getId() + " entityType=" + change.getEntityType() + " entityId=" + change.getEntityId(), e);
			}
		}
		return serverChange;
	}

	/**
	 * 构建 Pull 响应。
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
	 */
	@Override
	public SyncStatusVO status(Long userId, String deviceId) {
		// 校验设备，同时拿到设备记录（用于 lastSyncAt）
		SysUserDevice device = syncWriteSupport.chkDevice(userId, deviceId);
		// 服务端游标：该用户 beat_sync_change 的最大 id，没有任何日志时为 "0"
		String serverCursor = syncWriteSupport.maxCursor(userId);
		// 设备只有一个 last_sync_at 字段，push / pull 共用；从未同步过时为 null
		Long lastSyncAt = device.getLastSyncAt();
		EntityCounts entityCounts = syncWriteSupport.countEntities(userId);
		// 是否有进行中的计时（RUNNING / PAUSED）
		Long timerCount =
				timerSessionMapper.selectCount(new LambdaQueryWrapper<BeatTimerSession>().eq(BeatTimerSession::getUserId, userId).in(BeatTimerSession::getStatus, TimerStatus.RUNNING, TimerStatus.PAUSED));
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
	 */
	@Override
	public SyncConsentVO getConsent(Long userId) {
		return toVo(requireUser(userId));
	}

	/**
	 * 更新用户的云同步授权状态。
	 * 用户同意时需校验隐私政策版本，撤销时清空授权记录并记录撤销时间。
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
			userMapper.update(null,
					new LambdaUpdateWrapper<SysUser>().eq(SysUser::getId, userId).set(SysUser::getSyncConsentAt, now).set(SysUser::getSyncConsentVersion, req.getPolicyVersion()).set(SysUser::getSyncConsentRevokedAt, null).set(SysUser::getUpdatedAt, now));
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
		userMapper.update(null,
				new LambdaUpdateWrapper<SysUser>().eq(SysUser::getId, userId).set(SysUser::getSyncConsentAt, null).set(SysUser::getSyncConsentVersion, null).set(SysUser::getSyncConsentRevokedAt, now).set(SysUser::getUpdatedAt, now));
	}

	/**
	 * 查询用户并校验用户存在性。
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
	 */
	@Override
	@Transactional(rollbackFor = Exception.class)
	public ClearCloudDataResult clearCloudData(Long userId, ClearCloudDataRequest req) {
		// 对用户行加锁，与 push 串行化，避免清除过程中有并发写入
		userMapper.selectOne(new LambdaQueryWrapper<SysUser>().eq(SysUser::getId, userId).last("FOR UPDATE"));
		long now = System.currentTimeMillis();
		// 物理删除各业务表数据（全部按 user_id 限定），与注销清理共用同一份删除逻辑，记录每张表的删除行数
		EntityCounts deleted = jobUtils.deleteUserCloudData(userId);
		// 清除设备的详情字段（保留 device_id / app_version / status 等，设备本身不删除）
		deviceMapper.update(null,
				new LambdaUpdateWrapper<SysUserDevice>().eq(SysUserDevice::getUserId, userId).set(SysUserDevice::getDeviceName, null).set(SysUserDevice::getDeviceModel, null).set(SysUserDevice::getOsVersion, null).set(SysUserDevice::getDeviceType, null).set(SysUserDevice::getLastSyncAt, null).set(SysUserDevice::getUpdatedAt, now));
		// 清除数据同时停用云同步（撤回同意）
		revokeConsent(userId, now);
		ClearCloudDataResult result = new ClearCloudDataResult();
		result.setDeleted(deleted);
		result.setClearedAt(now);
		result.setConsented(false);
		return result;
	}

	/**
	 * 更新设备的最后同步时间（push / pull 成功后调用）。
	 * Wrapper 更新不会自动填充 updatedAt，需手动设置。
	 */
	private void updateDevice(Long userId, String deviceId, long now) {
		deviceMapper.update(null,
				new LambdaUpdateWrapper<SysUserDevice>().eq(SysUserDevice::getUserId, userId).eq(SysUserDevice::getDeviceId, deviceId).set(SysUserDevice::getLastSyncAt, now).set(SysUserDevice::getUpdatedAt, now));
	}
}
