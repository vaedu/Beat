package com.beat.pay.service.sync.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.record.NotificationDTO;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.dto.sync.SyncPushItemResult;
import com.beat.pay.entity.BeatNotification;
import com.beat.pay.enums.EntityType;
import com.beat.pay.enums.NotificationType;
import com.beat.pay.mapper.BeatNotificationMapper;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.service.sync.AbstractLwwHandler;
import com.beat.pay.service.sync.SyncResults;
import com.beat.pay.validator.SyncPayloadValidator;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 通知（NOTIFICATION）的同步处理器：UUID 主键 + 较新者生效。
 * is_read 列 NOT NULL，客户端缺省按 false（未读）落库；
 * DTO 的 read / createdAt 对应实体的 isRead / occurredAt。
 */
@Component
public class NotificationSyncHandler extends AbstractLwwHandler<NotificationDTO, BeatNotification> {

	private final BeatNotificationMapper notificationMapper;
	private final SyncPayloadValidator payloadValidator;

	public NotificationSyncHandler(BeatNotificationMapper notificationMapper, SyncWriteSupport syncWriteSupport,
	                               ObjectMapper objectMapper, SyncPayloadValidator payloadValidator) {
		super(notificationMapper, syncWriteSupport, objectMapper, "通知", "id");
		this.notificationMapper = notificationMapper;
		this.payloadValidator = payloadValidator;
	}

	@Override
	public EntityType type() {
		return EntityType.NOTIFICATION;
	}

	@Override
	public NotificationDTO parse(SyncChange change) {
		return (NotificationDTO) payloadValidator.validateAndParse(change);
	}

	@Override
	protected BeatNotification selectCurrent(Long userId, SyncChange change) {
		return notificationMapper.selectOne(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId)
				.eq(BeatNotification::getId, change.getEntityId()));
	}

	@Override
	protected BeatNotification reload(Long userId, SyncChange change) {
		return syncWriteSupport.reloadNotification(userId, change.getEntityId());
	}

	@Override
	protected Object snapshot(BeatNotification entity) {
		return syncWriteSupport.toNotificationDto(entity);
	}

	@Override
	protected Object keyValue(SyncChange change) {
		return change.getEntityId();
	}

	@Override
	protected SyncPushItemResult beforeInsert(Long userId, String deviceId, SyncChange change, NotificationDTO dto,
	                                          long now) {
		// 预检：这个 id 是否已被别的用户占用（用户自己的行上面已经查过了）
		Long used = notificationMapper.selectCount(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getId, change.getEntityId()));
		if (used > 0) {
			return SyncResults.rejected(change, ErrorCode.INVALID_PARAM, "实体 id 不可用");
		}
		// GOAL_ACHIEVED 去重：同一目标只保留一条该类型通知，命中则保留服务端已有行
		if (dto.getType() == NotificationType.GOAL_ACHIEVED && dto.getGoalId() != null) {
			BeatNotification dup = queryRepeatGoalAchievedNotification(userId, dto.getGoalId(),
					change.getEntityId());
			if (dup != null) {
				return keepServerResult(change, dup);
			}
		}
		return null;
	}

	@Override
	protected SyncPushItemResult beforeUpdate(Long userId, String deviceId, SyncChange change, NotificationDTO dto,
	                                          BeatNotification current, long now) {
		// GOAL_ACHIEVED 去重：goalId 或 type 变化时检查是否指向别的目标的同类通知
		if (dto.getType() == NotificationType.GOAL_ACHIEVED && dto.getGoalId() != null
				&& (!dto.getGoalId().equals(current.getGoalId()) || dto.getType() != current.getType())) {
			BeatNotification dup = queryRepeatGoalAchievedNotification(userId, dto.getGoalId(),
					change.getEntityId());
			if (dup != null) {
				return keepServerResult(change, dup);
			}
		}
		return null;
	}

	@Override
	protected BeatNotification buildNew(Long userId, String deviceId, SyncChange change, NotificationDTO dto, long now) {
		BeatNotification notification = new BeatNotification();
		BeanUtil.copyProperties(dto, notification, "id", "userId");
		notification.setId(change.getEntityId());
		notification.setUserId(userId);
		// is_read 列 NOT NULL，客户端缺省按未读处理
		notification.setIsRead(Boolean.TRUE.equals(dto.getRead()));
		syncWriteSupport.fillSyncMeta(notification, change.getClientUpdatedAt(), deviceId, now);
		return notification;
	}

	@Override
	protected int updateRow(Long userId, String deviceId, SyncChange change, NotificationDTO dto,
	                        BeatNotification current, long now) {
		int newVersion = current.getVersion() + 1;
		int rows = notificationMapper.update(null,
				new LambdaUpdateWrapper<BeatNotification>()
						.eq(BeatNotification::getUserId, userId)
						.eq(BeatNotification::getId, change.getEntityId())
						.eq(BeatNotification::getVersion, current.getVersion())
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
			throw new IllegalStateException("更新通知失败 entityId=" + change.getEntityId());
		}
		return newVersion;
	}

	/**
	 * GOAL_ACHIEVED 去重查询：同用户、同 goal_id、同类型、未删除，且排除当前这条通知。
	 */
	private BeatNotification queryRepeatGoalAchievedNotification(Long userId, String goalId, String notificationId) {
		return notificationMapper.selectOne(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId)
				.eq(BeatNotification::getGoalId, goalId)
				.eq(BeatNotification::getType, NotificationType.GOAL_ACHIEVED)
				.eq(BeatNotification::getDeleted, false)
				.ne(BeatNotification::getId, notificationId));
	}

	@Override
	public void purge(Long userId) {
		notificationMapper.delete(new LambdaQueryWrapper<BeatNotification>()
				.eq(BeatNotification::getUserId, userId));
	}
}
