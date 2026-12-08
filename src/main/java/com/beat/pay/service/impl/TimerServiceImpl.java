package com.beat.pay.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.converter.WorkRecordConverter;
import com.beat.pay.dto.record.WorkRecordDTO;
import com.beat.pay.dto.record.WorkSegmentDTO;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.dto.timer.*;
import com.beat.pay.entity.BeatTimerSession;
import com.beat.pay.entity.BeatWorkRecord;
import com.beat.pay.entity.BeatWorkSegment;
import com.beat.pay.entity.SysUserDevice;
import com.beat.pay.enums.*;
import com.beat.pay.mapper.*;
import com.beat.pay.model.TimerSegmentData;
import com.beat.pay.service.TimerService;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.util.IdUtils;
import com.beat.pay.util.IdempotencyHelper;
import com.beat.pay.validator.SyncPayloadValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 计时器服务实现类。
 * <p>
 * 负责计时会话的全生命周期管理：查询当前会话、开始、暂停、继续、停止、取消。
 * <p>
 * 核心机制说明：
 * <ul>
 *   <li>用户级互斥：通过 {@link SyncWriteSupport#lockUser} 对用户加锁，保证同一用户同一时刻只有一个在途写操作；</li>
 *   <li>幂等：通过 {@link IdempotencyHelper} 以幂等键（idemKey）去重，客户端重试不会产生副作用；</li>
 *   <li>乐观锁：会话表带 version 字段，更新时校验版本号，并发冲突时更新行数为 0 并抛出状态异常；</li>
 *   <li>设备校验：通过 {@link SyncWriteSupport#chkDevice} 校验请求来源设备是否为该用户的已注册设备；</li>
 *   <li>分段模型：一个会话由若干分段（segments）组成，暂停/继续各产生一次分段开合，便于精确统计工作时长。</li>
 * </ul>
 */
@Service
@AllArgsConstructor
public class TimerServiceImpl implements TimerService {
	private final BeatTimerSessionMapper timerSessionMapper;  // 计时会话表 Mapper
	private final IdempotencyHelper idempotencyHelper;        // 幂等执行助手，按幂等键去重
	private final BizProperties bizProps;                     // 业务配置（时间容差、最大跨度等）
	private final SyncWriteSupport syncWriteSupport;     // 内含 lockUser、chkDevice、createRecord、saveChangeLog 等
	private final SyncPayloadValidator payloadValidator; // 仅 TMR-05
	private final BeatWorkRecordMapper recordMapper;          // 工作记录表 Mapper
	private final BeatWorkSegmentMapper segmentMapper;        // 工作分段表 Mapper
	private final ObjectMapper objectMapper;                  // JSON 序列化（构造同步变更 payload）
	/**
	 * 查询指定用户当前处于活跃状态（RUNNING 或 PAUSED）的计时会话。
	 *
	 * @param userId 用户 ID
	 * @return 活跃会话的 VO 视图；若无活跃会话则返回 null
	 */
	@Override
	public TimerSessionVO current(Long userId) {
		// 查找活跃会话，不存在直接返回 null（客户端据此判断当前无计时）
		BeatTimerSession active = findActive(userId);
		if (active == null)
			return null;
		// 以服务器当前时间作为 serverTime 构建 VO（RUNNING 状态下用于计算已累计时长）
		return toVo(active, System.currentTimeMillis());
	}

	/**
	 * 开始一个新的计时会话（API-TMR-02）。
	 * <p>
	 * 处理流程：
	 * <ol>
	 *   <li>校验请求设备合法性，并对用户加互斥锁；</li>
	 *   <li>幂等执行：若同幂等键请求已处理过，直接返回历史结果；</li>
	 *   <li>若会话 ID 已属于当前用户，视为重试，直接返回已有会话；</li>
	 *   <li>若会话 ID 已被其他用户占用，拒绝（会话 ID 全局唯一）；</li>
	 *   <li>校验开始时间需落在 [过去上限, 未来容忍上限] 区间内；</li>
	 *   <li>校验用户当前无其他活跃会话，否则返回 TIMER_ALREADY_RUNNING 冲突数据；</li>
	 *   <li>创建会话及首个分段，状态置为 RUNNING，version=1；</li>
	 *   <li>插入冲突（唯一键竞争）时二次查询活跃会话，给出准确冲突提示。</li>
	 * </ol>
	 *
	 * @param userId  用户 ID
	 * @param idemKey 幂等键
	 * @param req     开始请求（含会话 ID、设备 ID、开始时间、工作日期、规则快照等）
	 * @return 新建（或幂等命中）会话的 VO 视图
	 */
	@Override
	@Transactional(rollbackFor = Exception.class)
	public TimerSessionVO start(Long userId, String idemKey, TimerStartRequest req) {
		// 前置校验：设备合法性 + 用户级互斥锁，防止并发写入
		syncWriteSupport.lockUser(userId);
		SysUserDevice device = syncWriteSupport.chkDevice(userId, req.getDeviceId());
		long now = System.currentTimeMillis();
		// 幂等包裹：同一 idemKey 的重复请求只会真正执行一次，其余直接复用首次结果
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, TimerSessionVO.class, () -> {
			// 幂等重试场景：该会话已属于当前用户，直接返回已有会话
			BeatTimerSession existing = timerSessionMapper.selectOne(new LambdaQueryWrapper<BeatTimerSession>()
					.eq(BeatTimerSession::getUserId, userId)
					.eq(BeatTimerSession::getId, req.getSessionId())
			);
			if (existing != null) {
				return toVo(existing, now);
			}
			// 会话 ID 全局唯一校验：已被其他用户占用则不可用
			Long count = timerSessionMapper.selectCount(new LambdaQueryWrapper<BeatTimerSession>()
					.eq(BeatTimerSession::getId, req.getSessionId())
			);
			if (count > 0) {
				throw new BizException(ErrorCode.INVALID_PARAM, "会话id不可用");
			}
			// 开始时间合法性：不得晚于"未来容忍上限"，也不得早于"最早可记录时间"
			Long startedAt = req.getStartedAt();
			if (startedAt > futureLimit(now) || startedAt < pastLimit(now)) {
				throw new BizException(ErrorCode.TIMER_TIME_INVALID, "会话开始时间不可用");
			}
			// 单活跃会话约束：用户已有 RUNNING/PAUSED 会话时返回冲突数据（含当前会话信息，供客户端弹窗提示）
			BeatTimerSession active = findActive(userId);
			if (active != null) {
				TimerConflictData data = new TimerConflictData();
				data.setCurrentSession(toVo(active, now));
				throw new BizException(ErrorCode.TIMER_ALREADY_RUNNING,
						"已有正在运行的计时会话（设备：" + active.getStartDeviceName() + "）", data);
			}
			// 组装新会话：首个分段(segmentNo=1)未关闭，状态 RUNNING，乐观锁版本号初始为 1
			BeatTimerSession timerSession = new BeatTimerSession();
			timerSession.setId(req.getSessionId());
			timerSession.setUserId(userId);
			timerSession.setStartedAt(req.getStartedAt());
			timerSession.setWorkDate(req.getWorkDate());
			timerSession.setEndedAt(null);
			timerSession.setRecordId(null);
			TimerSegmentData segmentData = new TimerSegmentData();
			segmentData.setSegmentNo(1);
			segmentData.setStartAt(startedAt);
			segmentData.setEndAt(null);
			ArrayList<TimerSegmentData> segments = new ArrayList<>();
			segments.add(segmentData);
			timerSession.setSegments(segments);
			timerSession.setStartDeviceId(req.getDeviceId());
			timerSession.setStartDeviceName(device.getDeviceName());
			timerSession.setRuleSnapshot(req.getRuleSnapshot());
			timerSession.setVersion(1);
			timerSession.setLastOperatorDeviceId(req.getDeviceId());
			timerSession.setStatus(TimerStatus.RUNNING);
			try {
				timerSessionMapper.insert(timerSession);
			} catch (DuplicateKeyException e) {
				// 并发插入触发唯一键冲突：再次查询活跃会话以区分"与他人会话 ID 撞车"还是"并发启动导致冲突"
				BeatTimerSession activeSession = findActive(userId);
				if (activeSession != null) {
					TimerConflictData data = new TimerConflictData();
					data.setCurrentSession(toVo(activeSession, now));
					throw new BizException(ErrorCode.TIMER_ALREADY_RUNNING,
							"已有正在运行的计时会话（设备：" + activeSession.getStartDeviceName() + "）", data);
				}
				throw new BizException(ErrorCode.INVALID_PARAM, "会话id不可用");
			}
			// 落库后重新查询，保证返回的是数据库中的最终状态
			BeatTimerSession session = timerSessionMapper.selectOne(new LambdaQueryWrapper<BeatTimerSession>()
					.eq(BeatTimerSession::getUserId, userId)
					.eq(BeatTimerSession::getId, req.getSessionId())
			);
			return toVo(session, now);
		});
	}

	/**
	 * 暂停当前处于 RUNNING 状态的计时会话（API-TMR-03）。
	 * <p>
	 * 处理流程：
	 * <ol>
	 *   <li>校验设备合法性、用户加锁、幂等包裹；</li>
	 *   <li>加载会话并校验：必须是会话的启动设备发起、状态必须为 RUNNING、
	 *       可选的期望版本号（expectedVersion）须与当前版本一致；</li>
	 *   <li>RUNNING 状态下最后一段必须是未关闭的（endAt == null），否则视为状态异常；</li>
	 *   <li>暂停时间须落在 [该段开始时间, 未来容忍上限] 区间内；</li>
	 *   <li>关闭最后一段（写入 endAt），会话状态置为 PAUSED，版本号 +1。</li>
	 * </ol>
	 *
	 * @param userId    用户 ID
	 * @param idemKey   幂等键
	 * @param sessionId 目标会话 ID
	 * @param req       操作请求（含设备 ID、操作发生时间、期望版本号）
	 * @return 暂停后会话的 VO 视图
	 */
	@Override
	@Transactional(rollbackFor = Exception.class)
	public TimerSessionVO pause(Long userId, String idemKey, String sessionId, TimerActionRequest req) {
		long now = System.currentTimeMillis();
		// 前置校验：设备合法性 + 用户级互斥锁
		syncWriteSupport.lockUser(userId);
		syncWriteSupport.chkDevice(userId, req.getDeviceId());
		// 幂等包裹：重复请求直接复用首次结果
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, TimerSessionVO.class, () -> {
			// 加载会话（不存在抛 TIMER_NOT_FOUND）
			BeatTimerSession session = loadSession(userId, sessionId);
			// 仅允许启动会话的设备操作暂停
			if (!session.getStartDeviceId().equals(req.getDeviceId())) {
				throw new BizException(ErrorCode.TIMER_NOT_OWNER_DEVICE);
			}
			// 只有 RUNNING 状态才可暂停
			if (session.getStatus() != TimerStatus.RUNNING) {
				throw new BizException(ErrorCode.TIMER_STATE_INVALID);
			}
			// 乐观锁校验：客户端带期望版本号时必须与当前版本一致，防止基于过期数据的并发修改
			checkExpectedVersion(req.getExpectedVersion(), session);
			// 复制分段列表后操作，避免直接改动实体中的引用
			List<TimerSegmentData> segs = new ArrayList<>(session.getSegments());
			if (segs.isEmpty()) {
				throw new BizException(ErrorCode.TIMER_STATE_INVALID);
			}
			// 取最后一段作为当前"打开中"的分段
			TimerSegmentData open = segs.get(segs.size() - 1);
			if (open.getEndAt() != null) {                      // RUNNING 时最后一段必须是未关闭的
				throw new BizException(ErrorCode.TIMER_STATE_INVALID);
			}
			// 暂停时间合法性：不得晚于未来容忍上限，也不得早于当前分段的开始时间（不允许负时长分段）
			long occurredAt = req.getOccurredAt();
			if (occurredAt > futureLimit(now) || occurredAt < open.getStartAt()) {
				throw new BizException(ErrorCode.TIMER_TIME_INVALID);
			}
			open.setEndAt(occurredAt);                           // 关闭当前分段；open 就是 segs 里的元素
			// 持久化：状态 -> PAUSED，版本号 +1（内部带乐观锁校验）
			saveSession(userId, session, TimerStatus.PAUSED, segs, req.getDeviceId());
			// 重新加载以返回数据库中的最新状态
			return toVo(loadSession(userId, sessionId), now);
		});
	}

	/**
	 * 继续当前处于 PAUSED 状态的计时会话。
	 * <p>
	 * 处理流程：
	 * <ol>
	 *   <li>校验设备合法性、用户加锁、幂等包裹；</li>
	 *   <li>加载会话并校验：必须是会话的启动设备发起、状态必须为 PAUSED、
	 *       可选的期望版本号须与当前版本一致；</li>
	 *   <li>PAUSED 状态下所有分段必须均已关闭（最后一段 endAt != null），否则视为状态异常；</li>
	 *   <li>继续时间须落在 [上一次结束时间, 未来容忍上限] 区间内；</li>
	 *   <li>追加一个新的未关闭分段（segmentNo 递增），会话状态置回 RUNNING，版本号 +1。</li>
	 * </ol>
	 *
	 * @param userId    用户 ID
	 * @param idemKey   幂等键
	 * @param sessionId 目标会话 ID
	 * @param req       操作请求（含设备 ID、操作发生时间、期望版本号）
	 * @return 继续后会话的 VO 视图
	 */
	@Override
	@Transactional(rollbackFor = Exception.class)
	public TimerSessionVO resume(Long userId, String idemKey, String sessionId, TimerActionRequest req) {
		long now = System.currentTimeMillis();
		// 前置校验：用户级互斥锁 + 设备合法性
		syncWriteSupport.lockUser(userId);
		syncWriteSupport.chkDevice(userId, req.getDeviceId());
		// 幂等包裹：重复请求直接复用首次结果
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, TimerSessionVO.class, () -> {
			// 加载会话（不存在抛 TIMER_NOT_FOUND）
			BeatTimerSession session = loadSession(userId, sessionId);
			// 仅允许启动会话的设备操作继续
			if (!session.getStartDeviceId().equals(req.getDeviceId())) {
				throw new BizException(ErrorCode.TIMER_NOT_OWNER_DEVICE);
			}
			// 只有 PAUSED 状态才可继续
			if (session.getStatus() != TimerStatus.PAUSED) {
				throw new BizException(ErrorCode.TIMER_STATE_INVALID);
			}
			// 乐观锁校验：客户端带期望版本号时必须与当前版本一致
			checkExpectedVersion(req.getExpectedVersion(), session);
			// 复制分段列表后操作，避免直接改动实体中的引用
			List<TimerSegmentData> segs = new ArrayList<>(session.getSegments());
			if (segs.isEmpty()) {
				throw new BizException(ErrorCode.TIMER_STATE_INVALID);
			}
			// 取最后一段校验其已关闭
			TimerSegmentData last = segs.get(segs.size() - 1);
			if (last.getEndAt() == null) {                       // PAUSED 时不应有未关闭分段
				throw new BizException(ErrorCode.TIMER_STATE_INVALID);
			}
			// 继续时间合法性：不得晚于未来容忍上限，也不得早于上一分段的结束时间（保证时间线单调）
			long occurredAt = req.getOccurredAt();
			if (occurredAt > futureLimit(now) || occurredAt < last.getEndAt()) {
				throw new BizException(ErrorCode.TIMER_TIME_INVALID);
			}
			// 追加新的未关闭分段，分段序号在上一个基础上递增
			TimerSegmentData next = new TimerSegmentData();
			next.setSegmentNo(last.getSegmentNo() + 1);
			next.setStartAt(occurredAt);
			next.setEndAt(null);
			segs.add(next);                                      // 追加，不要 clear
			// 持久化：状态 -> RUNNING，版本号 +1（内部带乐观锁校验）
			saveSession(userId, session, TimerStatus.RUNNING, segs, req.getDeviceId());
			// 重新加载以返回数据库中的最新状态
			return toVo(loadSession(userId, sessionId), now);
		});
	}

	/**
	 * 停止计时会话并生成对应的工作记录。
	 * <p>
	 * 处理流程：
	 * <ol>
	 *   <li>校验用户锁、设备合法性，幂等包裹；</li>
	 *   <li>若会话已停止且请求中的记录 ID 与已关联记录一致，视为幂等重试，
	 *       直接返回已停止会话与已生成记录的结果（附同步游标）；</li>
	 *   <li>仅 RUNNING / PAUSED 状态可停止，可选期望版本号校验；</li>
	 *   <li>会话必须至少含有一个分段；</li>
	 *   <li>停止时间须落在 [会话最后已知操作时间, 未来容忍上限] 区间内；</li>
	 *   <li>RUNNING 状态下关闭最后一段（写入 endAt = 停止时间）；</li>
	 *   <li>以客户端提交的工作记录构造 UPSERT 同步变更，走同步校验器
	 *       （{@link SyncPayloadValidator}）做结构校验；</li>
	 *   <li>校验记录的分段与计时会话分段一一对应且起止时间在容差内
	 *       （{@link #checkRecordMatchesSession}）；</li>
	 *   <li>通过 {@link SyncWriteSupport#insertWorkRecord} 落库工作记录（含同步变更日志），</li>
	 *   <li>会话状态置为 STOPPED 并绑定记录 ID，最后返回会话、记录与同步游标。</li>
	 * </ol>
	 *
	 * @param userId    用户 ID
	 * @param idemKey   幂等键
	 * @param sessionId 目标会话 ID
	 * @param req       停止请求（含设备 ID、操作发生时间、期望版本号、待生成的工作记录）
	 * @return 停止结果（含会话 VO、工作记录 DTO 与同步游标）
	 */
	@Override
	@Transactional(rollbackFor = Exception.class)
	public TimerStopResult stop(Long userId, String idemKey, String sessionId, TimerStopRequest req) {
		long now = System.currentTimeMillis();
		// 前置校验：用户级互斥锁 + 设备合法性
		syncWriteSupport.lockUser(userId);
		String deviceId = req.getDeviceId();
		syncWriteSupport.chkDevice(userId, deviceId);
		// 幂等包裹：重复请求直接复用首次结果
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, TimerStopResult.class, () -> {
			// 加载会话（不存在抛 TIMER_NOT_FOUND）
			BeatTimerSession session = loadSession(userId, sessionId);
			// 幂等重试场景：会话已停止且记录 ID 与本次请求一致，直接返回已有结果
			if (session.getStatus() == TimerStatus.STOPPED
					&& req.getRecord().getId().equals(session.getRecordId())) {
				TimerStopResult result = new TimerStopResult();
				result.setSession(toVo(session, now));
				result.setRecord(loadWorkRecordDto(userId, session.getRecordId()));
				result.setSyncCursor(syncWriteSupport.maxCursor(userId));
				return result;
			}
			// 只有 RUNNING / PAUSED 状态才可停止
			if (session.getStatus() != TimerStatus.RUNNING && session.getStatus() != TimerStatus.PAUSED) {
				throw new BizException(ErrorCode.TIMER_STATE_INVALID);
			}
			// 乐观锁校验：客户端带期望版本号时必须与当前版本一致
			checkExpectedVersion(req.getExpectedVersion(), session);
			// 会话必须至少含有一个分段，否则视为状态异常（正常会话创建时即有首段）
			if (session.getSegments() == null || session.getSegments().isEmpty()){
				throw new BizException(ErrorCode.TIMER_STATE_INVALID);
			}
			// 停止时间合法性：不得晚于未来容忍上限，也不得早于会话中最后一次已知操作时间
			long occurredAt = req.getOccurredAt();
			long lastKnownOpTime = lastKnownOpTime(session);

			if (occurredAt > futureLimit(now) || occurredAt < lastKnownOpTime) {
				throw new BizException(ErrorCode.TIMER_TIME_INVALID);
			}
			// 复制分段列表；若最后一段仍未关闭（RUNNING 状态直接停止），用停止时间将其关闭
			List<TimerSegmentData> segs = new ArrayList<>(session.getSegments());
			TimerSegmentData last = segs.get(segs.size() - 1);
			if (last.getEndAt() == null){
				last.setEndAt(occurredAt);
			}
			// 以客户端提交的工作记录构造一条 UPSERT 类型的同步变更（新插入记录 baseVersion=0）
			WorkRecordDTO record = req.getRecord();
			SyncChange change = new SyncChange();
			change.setEntityType(EntityType.WORK_RECORD);
			change.setEntityId(record.getId());
			change.setOp(SyncOp.UPSERT);
			change.setBaseVersion(0);
			change.setClientUpdatedAt(now);
			change.setChangeId(IdUtils.uuid());
			change.setPayload(objectMapper.valueToTree(record));
			// 走同步通道的载荷校验器，保证记录结构合法（与手动同步写入共用同一套规则）
			payloadValidator.validateAndParse(change);
			// 记录与计时会话一致性校验：分段数量、逐段起止时间、整体起止时间均须在容差内
			checkRecordMatchesSession(record, segs);
			// 经同步写支持落库工作记录（内部生成同步变更日志，游标递增），来源标记为计时器
			WorkRecordDTO recordDTO = syncWriteSupport.insertWorkRecord(userId, deviceId, change, record, WorkSource.TIMER);
			// 会话状态置为 STOPPED，绑定结束时间与生成的记录 ID，版本号 +1（乐观锁更新）
			saveSession(userId,session,TimerStatus.STOPPED,segs, deviceId,occurredAt,record.getId());
			// 组装返回结果：最新会话 VO + 工作记录 DTO + 当前最大同步游标（供客户端增量拉取）
			TimerStopResult result = new TimerStopResult();
			result.setSession(toVo(loadSession(userId,sessionId),now));
			result.setRecord(recordDTO);
			result.setSyncCursor(syncWriteSupport.maxCursor(userId));
			return result;
		});
	}

	/**
	 * 取消计时会话，不生成任何工作记录。
	 * <p>
	 * 处理流程：
	 * <ol>
	 *   <li>校验用户锁、设备合法性，幂等包裹；</li>
	 *   <li>会话必须处于活跃状态（RUNNING / PAUSED），可选期望版本号校验；</li>
	 *   <li>取消时间须落在 [会话最后已知操作时间, 未来容忍上限] 区间内；</li>
	 *   <li>会话状态置为 CANCELED，版本号 +1。</li>
	 * </ol>
	 *
	 * @param userId    用户 ID
	 * @param idemKey   幂等键
	 * @param sessionId 目标会话 ID
	 * @param req       操作请求（含设备 ID、操作发生时间、期望版本号）
	 * @return 取消后会话的 VO 视图
	 */
	@Override
	@Transactional(rollbackFor = Exception.class)
	public TimerSessionVO cancel(Long userId, String idemKey, String sessionId, TimerActionRequest req) {
		long now = System.currentTimeMillis();
		// 前置校验：用户级互斥锁 + 设备合法性
		syncWriteSupport.lockUser(userId);
		syncWriteSupport.chkDevice(userId, req.getDeviceId());
		// 幂等包裹：重复请求直接复用首次结果
		return idempotencyHelper.execute(userId, ReceiptType.REQUEST, idemKey, req, TimerSessionVO.class, () -> {
			// 加载会话（不存在抛 TIMER_NOT_FOUND）
			BeatTimerSession session = loadSession(userId, sessionId);
			// 只有活跃状态（RUNNING / PAUSED）才可取消，已停止/已取消的会话不可再取消
			if (!session.getStatus().isActive()) {
				throw new BizException(ErrorCode.TIMER_STATE_INVALID);
			}
			// 乐观锁校验：客户端带期望版本号时必须与当前版本一致
			checkExpectedVersion(req.getExpectedVersion(), session);
			// 取消时间合法性：不得晚于未来容忍上限，也不得早于会话中最后一次已知操作时间
			Long occurredAt = req.getOccurredAt();
			if (occurredAt > futureLimit(now) || occurredAt < lastKnownOpTime(session)) {
				throw new BizException(ErrorCode.TIMER_TIME_INVALID);
			}
			// 保留原分段列表原样落库（取消不改动分段数据），状态置为 CANCELED，版本号 +1
			List<TimerSegmentData> segs = new ArrayList<>(session.getSegments());
			TimerSegmentData last = segs.get(segs.size() - 1);
			if (last.getEndAt() == null) last.setEndAt(occurredAt);
			saveSession(userId,session,TimerStatus.CANCELED,segs,req.getDeviceId(),occurredAt,null);
			// 重新加载以返回数据库中的最新状态
			return toVo(loadSession(userId,sessionId),now);
		});
	}

	/**
	 * 将计时会话实体转换为对外 VO 视图。
	 * <p>
	 * 累计时长（accumulatedMs）计算规则：
	 * <ul>
	 *   <li>已结束（endedAt 非空）：endedAt - startedAt，下限 0；</li>
	 *   <li>RUNNING 状态：serverTime - startedAt，下限 0（用服务器时间实时估算）；</li>
	 *   <li>其余状态（PAUSED / CANCELED 等）：置 0。</li>
	 * </ul>
	 *
	 * @param s          计时会话实体
	 * @param serverTime 服务器当前时间戳（毫秒）
	 * @return 会话 VO 视图
	 */
	private TimerSessionVO toVo(BeatTimerSession s, long serverTime) {
		// 实体字段拷贝到 VO，并补齐 VO 特有的 sessionId 字段
		TimerSessionVO vo = BeanUtil.copyProperties(s, TimerSessionVO.class);
		vo.setSessionId(s.getId());
		// 分段列表逐项转换为 VO
		List<TimerSegmentVO> tvo = BeanUtil.copyToList(s.getSegments(), TimerSegmentVO.class);
		vo.setSegments(tvo);
		vo.setServerTime(serverTime);
		vo.setAccumulatedMs(accumulated(s, serverTime));
		return vo;
	}

	/**
	 * 计算指定计时会话中所有时间片段的累计时长。
	 * 对于未结束的会话，使用传入的服务器时间作为会话结束时间；
	 * 对于未结束的时间片段，使用会话结束时间或服务器时间作为片段结束时间。
	 * 若片段结束时间早于开始时间，则该片段按 0 计入累计时长。
	 *
	 * @param s 需要计算累计时长的计时会话
	 * @param serverTime 当前服务器时间，用于替代未结束会话或未结束片段的结束时间
	 * @return 所有时间片段累计得到的总时长
	 */
	private long accumulated(BeatTimerSession s, long serverTime) {
		long openEnd = s.getEndedAt() != null ? s.getEndedAt() : serverTime;
		long sum = 0;
		for (TimerSegmentData seg : s.getSegments()) {
			long end = seg.getEndAt() != null ? seg.getEndAt() : openEnd;
			sum += Math.max(0L, end - seg.getStartAt());
		}
		return sum;
	}
	/**
	 * 查询指定用户当前处于活跃状态（RUNNING 或 PAUSED）的计时会话。
	 *
	 * @param userId 用户 ID
	 * @return 活跃会话实体；不存在时返回 null
	 */
	private BeatTimerSession findActive(Long userId) {
		// 按 user + 活跃状态集合查询，LIMIT 1 兜底（正常业务约束下最多一条）
		List<BeatTimerSession> list = timerSessionMapper.selectList(
				new LambdaQueryWrapper<BeatTimerSession>()
						.eq(BeatTimerSession::getUserId, userId)
						.in(BeatTimerSession::getStatus, TimerStatus.RUNNING, TimerStatus.PAUSED)
						.last("LIMIT 1"));
		return list.isEmpty() ? null : list.get(0);
	}

	/**
	 * 计算允许的最大未来时间戳：当前时间 + 配置的未来容忍分钟数。
	 * <p>
	 * 用于容忍客户端与服务器之间的时钟偏差。
	 *
	 * @param now 服务器当前时间戳（毫秒）
	 * @return 允许的最大时间戳（毫秒）
	 */
	private long futureLimit(long now) {
		return now + Duration.ofMinutes(bizProps.getTimer().getFutureToleranceMinutes()).toMillis();
	}

	/**
	 * 计算允许的最早时间戳：当前时间 - 配置的最大可记录跨度小时数。
	 * <p>
	 * 用于防止补录过于久远的会话。
	 *
	 * @param now 服务器当前时间戳（毫秒）
	 * @return 允许的最早时间戳（毫秒）
	 */
	private long pastLimit(long now) {
		return now - Duration.ofHours(bizProps.getTimer().getMaxRecordSpanHours()).toMillis();
	}

	/**
	 * 加载指定用户的计时会话，不存在时抛出 TIMER_NOT_FOUND 业务异常。
	 *
	 * @param userId    用户 ID
	 * @param sessionId 会话 ID
	 * @return 会话实体
	 */
	private BeatTimerSession loadSession(Long userId, String sessionId) {
		// 按 user + sessionId 精确查询，LIMIT 1 兜底
		BeatTimerSession session = timerSessionMapper.selectOne(
				new LambdaQueryWrapper<BeatTimerSession>()
						.eq(BeatTimerSession::getUserId, userId)
						.eq(BeatTimerSession::getId, sessionId)
						.last("LIMIT 1"));
		if (session == null) {
			throw new BizException(ErrorCode.TIMER_NOT_FOUND);
		}
		return session;
	}

	/**
	 * 乐观锁校验：客户端带期望版本号（expectedVersion）时必须与会话当前版本一致，
	 * 不一致说明客户端基于过期数据发起操作，抛出 TIMER_STATE_INVALID。
	 *
	 * @param expectedVersion 客户端期望版本号；null 表示客户端不校验
	 * @param session         当前会话实体
	 */
	private void checkExpectedVersion(Integer expectedVersion, BeatTimerSession session) {
		if (expectedVersion != null && !expectedVersion.equals(session.getVersion())) {
			throw new BizException(ErrorCode.TIMER_STATE_INVALID);
		}
	}

	/**
	 * 保存会话状态变更（不带结束时间与记录 ID 的简化重载）。
	 * <p>
	 * 适用于暂停、继续等不改变会话结束时间与关联记录的场景。
	 *
	 * @param userId      用户 ID
	 * @param session     原会话实体（提供旧版本号用于乐观锁）
	 * @param newStatus   新状态
	 * @param newSegments 新分段列表
	 * @param deviceId    最后操作设备 ID
	 */
	private void saveSession(Long userId, BeatTimerSession session, TimerStatus newStatus,
	                         List<TimerSegmentData> newSegments, String deviceId) {
		// 委托给完整重载，endedAt / recordId 传 null（更新时 null 字段不会被写入）
		saveSession(userId, session, newStatus, newSegments, deviceId, null, null);
	}

	/**
	 * 保存会话状态变更（完整版）。
	 * <p>
	 * 使用乐观锁更新：UPDATE ... WHERE id = ? AND userId = ? AND version = 旧版本号，
	 * 待更新字段包括状态、分段列表、最后操作设备、新版本号（旧版本 + 1）、结束时间与关联记录 ID。
	 * 更新影响行数不为 1 时（版本冲突或会话已被删除）抛出 TIMER_STATE_INVALID。
	 *
	 * @param userId      用户 ID
	 * @param session     原会话实体（提供旧版本号用于乐观锁）
	 * @param newStatus   新状态
	 * @param newSegments 新分段列表
	 * @param deviceId    最后操作设备 ID
	 * @param endedAt     会话结束时间；传 null 表示不更新该字段（暂停、继续不受影响）
	 * @param recordId    关联的工作记录 ID；传 null 表示不更新该字段
	 */
	private void saveSession(Long userId, BeatTimerSession session, TimerStatus newStatus,
	                         List<TimerSegmentData> newSegments, String deviceId,
	                         Long endedAt, String recordId) {
		// 构造仅包含待更新字段的实体，避免覆盖其他列
		BeatTimerSession upd = new BeatTimerSession();
		upd.setStatus(newStatus);
		upd.setSegments(newSegments);
		upd.setLastOperatorDeviceId(deviceId);
		upd.setVersion(session.getVersion() + 1);
		upd.setEndedAt(endedAt);       // null 不会被更新，暂停、继续不受影响
		upd.setRecordId(recordId);
		// 乐观锁更新：WHERE 条件中携带旧版本号，保证并发下只有一方成功
		int rows = timerSessionMapper.update(upd, new LambdaUpdateWrapper<BeatTimerSession>()
				.eq(BeatTimerSession::getId, session.getId())
				.eq(BeatTimerSession::getUserId, userId)
				.eq(BeatTimerSession::getVersion, session.getVersion()));
		// 影响行数 != 1 说明版本冲突（或会话不存在），按状态异常处理
		if (rows != 1) throw new BizException(ErrorCode.TIMER_STATE_INVALID);
	}

	/**
	 * 获取会话中最后一次已知操作的时间戳，作为新操作时间的下界。
	 * <p>
	 * 取最后一个分段：若已关闭取其 endAt，否则取其 startAt；
	 * 分段缺失时抛出 TIMER_STATE_INVALID（正常会话至少应有一个分段）。
	 *
	 * @param s 计时会话实体
	 * @return 最后一次已知操作的时间戳（毫秒）
	 */
	private long lastKnownOpTime(BeatTimerSession s) {
		List<TimerSegmentData> segs = s.getSegments();
		if (segs ==null || segs.isEmpty()) throw new BizException(ErrorCode.TIMER_STATE_INVALID);
		// 最后一段已关闭取结束时间，否则取开始时间
		TimerSegmentData last = segs.get(segs.size() - 1);
		return last.getEndAt() != null ? last.getEndAt() : last.getStartAt();
	}

	/**
	 * 校验客户端提交的工作记录与计时会话的实际分段数据一致（用于停止会话时的防篡改校验）。
	 * <p>
	 * 校验规则（容差由配置项 timer.duration-tolerance-ms 决定）：
	 * <ol>
	 *   <li>分段数量必须与计时会话的分段数量一致；</li>
	 *   <li>按 segmentNo 排序后逐段对应，每段的 startAt / endAt 与会话分段偏差均不得超过容差；</li>
	 *   <li>记录整体时间：startAt 必须接近第一段的开始时间，endAt 必须接近最后一段的结束时间。</li>
	 * </ol>
	 * 任一校验不通过均抛出 TIMER_TIME_INVALID。
	 *
	 * @param rec      客户端提交的工作记录 DTO
	 * @param expected 计时会话的实际分段列表（停止时已关闭最后一段）
	 */
	private void checkRecordMatchesSession(WorkRecordDTO rec, List<TimerSegmentData> expected) {
		// 时间容差：允许客户端与服务端之间的毫秒级偏差
		long tol = bizProps.getTimer().getDurationToleranceMs();
		List<WorkSegmentDTO> recSegs = new ArrayList<>(rec.getSegments());
		// 客户端分段按 segmentNo 排序，保证与会话分段按序一一对应
		recSegs.sort(Comparator.comparing(WorkSegmentDTO::getSegmentNo));

		// 1. 数量一致
		if (recSegs.size() != expected.size()) {
			throw new BizException(ErrorCode.TIMER_TIME_INVALID);
		}
		// 2、3. 逐段对应，起止时间在容差内
		for (int i = 0; i < expected.size(); i++) {
			WorkSegmentDTO r = recSegs.get(i);
			TimerSegmentData e = expected.get(i);
			if (Math.abs(r.getStartAt() - e.getStartAt()) > tol
					|| Math.abs(r.getEndAt() - e.getEndAt()) > tol) {
				throw new BizException(ErrorCode.TIMER_TIME_INVALID);
			}
		}
		// 4. 记录整体：开始 = 第一段开始，结束 = 最后一段结束
		TimerSegmentData first = expected.get(0);
		TimerSegmentData last = expected.get(expected.size() - 1);
		if (Math.abs(rec.getStartAt() - first.getStartAt()) > tol
				|| Math.abs(rec.getEndAt() - last.getEndAt()) > tol) {
			throw new BizException(ErrorCode.TIMER_TIME_INVALID);
		}
	}
	/**
	 * 加载指定用户的工作记录及其全部分段，并转换为 DTO。
	 * <p>
	 * 主要用于停止计时会话的幂等重试场景：会话已停止时，根据会话上关联的
	 * recordId 回查工作记录并组装进返回结果。
	 *
	 * @param userId   用户 ID
	 * @param recordId 工作记录 ID
	 * @return 工作记录 DTO（含按 segmentNo 升序的分段列表）；记录不存在时返回 null
	 */
	public WorkRecordDTO loadWorkRecordDto(Long userId, String recordId) {
		// 按 user + recordId 精确查询工作记录
		BeatWorkRecord r = recordMapper.selectOne(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getId, recordId));
		if (r == null) return null;
		// 查询该记录下的全部分段，按 segmentNo 升序保证时间线顺序
		List<BeatWorkSegment> segs = segmentMapper.selectList(new LambdaQueryWrapper<BeatWorkSegment>()
				.eq(BeatWorkSegment::getUserId, userId)
				.eq(BeatWorkSegment::getRecordId, recordId)
				.orderByAsc(BeatWorkSegment::getSegmentNo));
		// 实体 + 分段列表转换为 DTO
		return WorkRecordConverter.toDto(r, segs);
	}
}
