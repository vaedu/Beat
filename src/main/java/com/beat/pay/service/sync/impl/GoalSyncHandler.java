package com.beat.pay.service.sync.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.record.GoalDTO;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.dto.sync.SyncPushItemResult;
import com.beat.pay.entity.BeatGoal;
import com.beat.pay.enums.EntityType;
import com.beat.pay.mapper.BeatGoalMapper;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.service.sync.AbstractLwwHandler;
import com.beat.pay.service.sync.SyncResults;
import com.beat.pay.validator.SyncPayloadValidator;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 目标（GOAL）的同步处理器：UUID 主键 + 较新者生效。
 */
@Component
public class GoalSyncHandler extends AbstractLwwHandler<GoalDTO, BeatGoal> {

	private final BeatGoalMapper goalMapper;
	private final SyncPayloadValidator payloadValidator;

	public GoalSyncHandler(BeatGoalMapper goalMapper, SyncWriteSupport syncWriteSupport,
	                       ObjectMapper objectMapper, SyncPayloadValidator payloadValidator) {
		super(goalMapper, syncWriteSupport, objectMapper, "目标", "id");
		this.goalMapper = goalMapper;
		this.payloadValidator = payloadValidator;
	}

	@Override
	public EntityType type() {
		return EntityType.GOAL;
	}

	@Override
	public GoalDTO parse(SyncChange change) {
		return (GoalDTO) payloadValidator.validateAndParse(change);
	}

	@Override
	protected BeatGoal selectCurrent(Long userId, SyncChange change) {
		return goalMapper.selectOne(new LambdaQueryWrapper<BeatGoal>()
				.eq(BeatGoal::getUserId, userId)
				.eq(BeatGoal::getId, change.getEntityId()));
	}

	@Override
	protected BeatGoal reload(Long userId, SyncChange change) {
		return syncWriteSupport.reload(userId, change.getEntityId());
	}

	@Override
	protected Object snapshot(BeatGoal entity) {
		return syncWriteSupport.toGoalDto(entity);
	}

	@Override
	protected Object keyValue(SyncChange change) {
		return change.getEntityId();
	}

	@Override
	protected SyncPushItemResult beforeInsert(Long userId, String deviceId, SyncChange change, GoalDTO dto, long now) {
		// 预检：检查 ID 是否已经被其他用户占用
		Long used = goalMapper.selectCount(new LambdaQueryWrapper<BeatGoal>().eq(BeatGoal::getId, change.getEntityId()));
		if (used > 0) {
			return SyncResults.rejected(change, ErrorCode.INVALID_PARAM, "实体 id 不可用");
		}
		return null;
	}

	@Override
	protected BeatGoal buildNew(Long userId, String deviceId, SyncChange change, GoalDTO dto, long now) {
		BeatGoal goal = BeanUtil.copyProperties(dto, BeatGoal.class, "updatedAt", "version", "deleted");
		// 主键统一以 entityId 为准
		goal.setId(change.getEntityId());
		goal.setUserId(userId);
		syncWriteSupport.fillSyncMeta(goal, change.getClientUpdatedAt(), deviceId, now);
		return goal;
	}

	@Override
	protected int updateRow(Long userId, String deviceId, SyncChange change, GoalDTO dto, BeatGoal current, long now) {
		int newVersion = current.getVersion() + 1;
		int rows = goalMapper.update(null,
				new LambdaUpdateWrapper<BeatGoal>()
						.eq(BeatGoal::getUserId, userId)
						.eq(BeatGoal::getId, change.getEntityId())
						.eq(BeatGoal::getVersion, current.getVersion())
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
			throw new IllegalStateException("更新目标失败 entityId=" + change.getEntityId());
		}
		return newVersion;
	}

	@Override
	public void purge(Long userId) {
		goalMapper.delete(new LambdaQueryWrapper<BeatGoal>().eq(BeatGoal::getUserId, userId));
	}
}
