package com.beat.pay.service.sync.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.beat.pay.dto.record.ScheduleDTO;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.entity.BeatSchedule;
import com.beat.pay.enums.EntityType;
import com.beat.pay.mapper.BeatScheduleMapper;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.service.sync.AbstractLwwHandler;
import com.beat.pay.validator.SyncPayloadValidator;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * 排班（SCHEDULE）的同步处理器：自然键为 user_id + schedule_date，
 * 同步实体 ID 是日期 YYYY-MM-DD，表主键由 ASSIGN_ID 自动生成。
 */
@Component
public class ScheduleSyncHandler extends AbstractLwwHandler<ScheduleDTO, BeatSchedule> {

	private final BeatScheduleMapper scheduleMapper;
	private final SyncPayloadValidator payloadValidator;

	public ScheduleSyncHandler(BeatScheduleMapper scheduleMapper, SyncWriteSupport syncWriteSupport,
	                           ObjectMapper objectMapper, SyncPayloadValidator payloadValidator) {
		super(scheduleMapper, syncWriteSupport, objectMapper, "排班", "schedule_date");
		this.scheduleMapper = scheduleMapper;
		this.payloadValidator = payloadValidator;
	}

	@Override
	public EntityType type() {
		return EntityType.SCHEDULE;
	}

	@Override
	public ScheduleDTO parse(SyncChange change) {
		return (ScheduleDTO) payloadValidator.validateAndParse(change);
	}

	/**
	 * 校验器已保证 entityId 是合法日期且与 dto.date 一致；解析失败属于服务端数据异常。
	 */
	private LocalDate scheduleDate(SyncChange change) {
		try {
			return LocalDate.parse(change.getEntityId());
		} catch (DateTimeParseException e) {
			throw new IllegalStateException("排班 entityId 日期格式非法 entityId=" + change.getEntityId(), e);
		}
	}

	@Override
	protected BeatSchedule selectCurrent(Long userId, SyncChange change) {
		LocalDate scheduleDate = scheduleDate(change);
		return scheduleMapper.selectOne(new LambdaQueryWrapper<BeatSchedule>()
				.eq(BeatSchedule::getUserId, userId)
				.eq(BeatSchedule::getScheduleDate, scheduleDate));
	}

	@Override
	protected BeatSchedule reload(Long userId, SyncChange change) {
		return syncWriteSupport.reloadSchedule(userId, scheduleDate(change));
	}

	@Override
	protected Object snapshot(BeatSchedule entity) {
		return syncWriteSupport.toScheduleDto(entity);
	}

	@Override
	protected Object keyValue(SyncChange change) {
		return scheduleDate(change);
	}

	@Override
	protected BeatSchedule buildNew(Long userId, String deviceId, SyncChange change, ScheduleDTO dto, long now) {
		BeatSchedule schedule = new BeatSchedule();
		schedule.setUserId(userId);
		schedule.setScheduleDate(scheduleDate(change));
		schedule.setShift(dto.getShift());
		syncWriteSupport.fillSyncMeta(schedule, change.getClientUpdatedAt(), deviceId, now);
		return schedule;
	}

	@Override
	protected int updateRow(Long userId, String deviceId, SyncChange change, ScheduleDTO dto, BeatSchedule current,
	                        long now) {
		LocalDate scheduleDate = scheduleDate(change);
		int newVersion = current.getVersion() + 1;
		int rows = scheduleMapper.update(null,
				new LambdaUpdateWrapper<BeatSchedule>()
						.eq(BeatSchedule::getUserId, userId)
						.eq(BeatSchedule::getScheduleDate, scheduleDate)
						.eq(BeatSchedule::getVersion, current.getVersion())
						.set(BeatSchedule::getShift, dto.getShift())
						.set(BeatSchedule::getVersion, newVersion)
						.set(BeatSchedule::getDeleted, false)
						.set(BeatSchedule::getClientUpdatedAt, change.getClientUpdatedAt())
						.set(BeatSchedule::getOriginDeviceId, deviceId)
						.set(BeatSchedule::getUpdatedAt, now));
		if (rows != 1) {
			throw new IllegalStateException("更新排班失败 entityId=" + change.getEntityId());
		}
		return newVersion;
	}

	@Override
	public void purge(Long userId) {
		scheduleMapper.delete(new LambdaQueryWrapper<BeatSchedule>().eq(BeatSchedule::getUserId, userId));
	}
}
