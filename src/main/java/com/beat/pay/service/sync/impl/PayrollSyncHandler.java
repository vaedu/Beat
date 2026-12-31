package com.beat.pay.service.sync.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.record.PayrollDTO;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.dto.sync.SyncPushItemResult;
import com.beat.pay.entity.BeatPayroll;
import com.beat.pay.enums.EntityType;
import com.beat.pay.mapper.BeatPayrollMapper;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.service.sync.AbstractLwwHandler;
import com.beat.pay.service.sync.SyncResults;
import com.beat.pay.validator.SyncPayloadValidator;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 薪资台账（PAYROLL）的同步处理器：UUID 主键 + 较新者生效。
 * received 列 NOT NULL，客户端缺省时按 false 落库。
 */
@Component
public class PayrollSyncHandler extends AbstractLwwHandler<PayrollDTO, BeatPayroll> {

	private final BeatPayrollMapper payrollMapper;
	private final SyncPayloadValidator payloadValidator;

	public PayrollSyncHandler(BeatPayrollMapper payrollMapper, SyncWriteSupport syncWriteSupport,
	                          ObjectMapper objectMapper, SyncPayloadValidator payloadValidator) {
		super(payrollMapper, syncWriteSupport, objectMapper, "台账", "id");
		this.payrollMapper = payrollMapper;
		this.payloadValidator = payloadValidator;
	}

	@Override
	public EntityType type() {
		return EntityType.PAYROLL;
	}

	@Override
	public PayrollDTO parse(SyncChange change) {
		return (PayrollDTO) payloadValidator.validateAndParse(change);
	}

	@Override
	protected BeatPayroll selectCurrent(Long userId, SyncChange change) {
		return payrollMapper.selectOne(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getId, change.getEntityId()));
	}

	@Override
	protected BeatPayroll reload(Long userId, SyncChange change) {
		return syncWriteSupport.reloadPayroll(userId, change.getEntityId());
	}

	@Override
	protected Object snapshot(BeatPayroll entity) {
		return syncWriteSupport.toPayrollDto(entity);
	}

	@Override
	protected Object keyValue(SyncChange change) {
		return change.getEntityId();
	}

	@Override
	protected SyncPushItemResult beforeInsert(Long userId, String deviceId, SyncChange change, PayrollDTO dto,
	                                          long now) {
		// 预检：这个 id 是否已被别的用户占用（用户自己的行上面已经查过了）
		Long used = payrollMapper.selectCount(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getId, change.getEntityId()));
		if (used > 0) {
			return SyncResults.rejected(change, ErrorCode.INVALID_PARAM, "实体 id 不可用");
		}
		BeatPayroll beatPayroll = queryRepeatPayroll(userId, dto, change.getEntityId());
		if (beatPayroll != null) {
			return keepServerResult(change, beatPayroll);
		}
		return null;
	}

	@Override
	protected SyncPushItemResult beforeUpdate(Long userId, String deviceId, SyncChange change, PayrollDTO dto,
	                                          BeatPayroll current, long now) {
		if (!dto.getPayMonth().equals(current.getPayMonth())) {
			BeatPayroll beatPayroll = queryRepeatPayroll(userId, dto, change.getEntityId());
			if (beatPayroll != null) {
				return keepServerResult(change, beatPayroll);
			}
		}
		return null;
	}

	@Override
	protected BeatPayroll buildNew(Long userId, String deviceId, SyncChange change, PayrollDTO dto, long now) {
		BeatPayroll payroll = new BeatPayroll();
		payroll.setId(change.getEntityId());
		payroll.setUserId(userId);
		payroll.setPayMonth(dto.getPayMonth());
		payroll.setPayDate(dto.getPayDate());
		payroll.setGrossCents(dto.getGrossCents());
		payroll.setNetCents(dto.getNetCents());
		// received 列 NOT NULL，客户端缺省按未到账处理
		payroll.setReceived(Boolean.TRUE.equals(dto.getReceived()));
		payroll.setNote(dto.getNote());
		syncWriteSupport.fillSyncMeta(payroll, change.getClientUpdatedAt(), deviceId, now);
		return payroll;
	}

	@Override
	protected int updateRow(Long userId, String deviceId, SyncChange change, PayrollDTO dto, BeatPayroll current,
	                        long now) {
		int newVersion = current.getVersion() + 1;
		int rows = payrollMapper.update(null,
				new LambdaUpdateWrapper<BeatPayroll>()
						.eq(BeatPayroll::getUserId, userId)
						.eq(BeatPayroll::getId, change.getEntityId())
						.eq(BeatPayroll::getVersion, current.getVersion())
						.set(BeatPayroll::getPayMonth, dto.getPayMonth())
						// 以下列可为空，.set(列, null) 才能清空
						.set(BeatPayroll::getPayDate, dto.getPayDate())
						.set(BeatPayroll::getNote, dto.getNote())
						.set(BeatPayroll::getGrossCents, dto.getGrossCents())
						.set(BeatPayroll::getNetCents, dto.getNetCents())
						// received 列 NOT NULL，客户端缺省按未到账处理
						.set(BeatPayroll::getReceived, Boolean.TRUE.equals(dto.getReceived()))
						.set(BeatPayroll::getVersion, newVersion)
						.set(BeatPayroll::getDeleted, false)
						.set(BeatPayroll::getClientUpdatedAt, change.getClientUpdatedAt())
						.set(BeatPayroll::getOriginDeviceId, deviceId)
						.set(BeatPayroll::getUpdatedAt, now));
		if (rows != 1) {
			throw new IllegalStateException("更新台账失败 entityId=" + change.getEntityId());
		}
		return newVersion;
	}

	private BeatPayroll queryRepeatPayroll(Long userId, PayrollDTO dto, String payrollId) {
		return payrollMapper.selectOne(new LambdaQueryWrapper<BeatPayroll>()
				.eq(BeatPayroll::getUserId, userId)
				.eq(BeatPayroll::getPayMonth, dto.getPayMonth())
				.eq(BeatPayroll::getDeleted, false)
				.eq(BeatPayroll::getId, payrollId));
	}

	@Override
	public void purge(Long userId) {
		payrollMapper.delete(new LambdaQueryWrapper<BeatPayroll>().eq(BeatPayroll::getUserId, userId));
	}
}
