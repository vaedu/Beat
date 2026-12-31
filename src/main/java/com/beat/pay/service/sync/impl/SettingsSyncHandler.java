package com.beat.pay.service.sync.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.beat.pay.dto.record.SettingsDTO;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.dto.sync.SyncPushItemResult;
import com.beat.pay.entity.BeatUserSettings;
import com.beat.pay.enums.EntityType;
import com.beat.pay.enums.PushStatus;
import com.beat.pay.enums.Resolution;
import com.beat.pay.enums.SyncOp;
import com.beat.pay.mapper.BeatUserSettingsMapper;
import com.beat.pay.model.PayRule;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.service.sync.SyncEntityHandler;
import com.beat.pay.service.sync.SyncResults;
import com.beat.pay.validator.SyncPayloadValidator;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 设置（SETTINGS）的同步处理器。
 * 特殊逻辑：每个用户一条、版本冲突时按字段级时间戳合并，直接实现 SyncEntityHandler。
 */
@Component
public class SettingsSyncHandler implements SyncEntityHandler<SettingsDTO> {

	/**
	 * 设置字段级合并的合并单位。
	 * payRule 对应 4 列（payMode / baseRateCents / overtimeThresholdMinutes / customRates），作为一个整体比较时间戳。
	 */
	private static final List<String> SETTINGS_MERGE_UNITS = List.of("payRule", "switches", "timerReminderMinutes",
			"motivationSource", "customMotivations", "theme", "onboarded", "toolsOrder", "toolsHidden");

	private final BeatUserSettingsMapper settingsMapper;
	private final SyncPayloadValidator payloadValidator;
	private final ObjectMapper objectMapper;
	private final SyncWriteSupport syncWriteSupport;

	public SettingsSyncHandler(BeatUserSettingsMapper settingsMapper, SyncPayloadValidator payloadValidator,
	                           ObjectMapper objectMapper, SyncWriteSupport syncWriteSupport) {
		this.settingsMapper = settingsMapper;
		this.payloadValidator = payloadValidator;
		this.objectMapper = objectMapper;
		this.syncWriteSupport = syncWriteSupport;
	}

	@Override
	public EntityType type() {
		return EntityType.SETTINGS;
	}

	@Override
	public SettingsDTO parse(SyncChange change) {
		return (SettingsDTO) payloadValidator.validateAndParse(change);
	}

	/**
	 * 应用设置类实体的同步变更。
	 * F：记录不存在，直接创建（version=1）；
	 * G：baseVersion == 当前 version，客户端数据整体接受；
	 * H：版本冲突，按字段级时间戳合并（需求 5.9）。
	 */
	@Override
	public SyncPushItemResult apply(Long userId, String deviceId, SyncChange change, SettingsDTO dto, long now) {
		// 设置每个用户只有一条，主键即 userId
		BeatUserSettings current = settingsMapper.selectById(userId);
		// F：记录不存在，直接创建
		if (current == null) {
			BeatUserSettings created = syncWriteSupport.buildSettings(dto);
			created.setUserId(userId);
			created.setVersion(1);
			created.setClientUpdatedAt(change.getClientUpdatedAt() != null ? change.getClientUpdatedAt() : now);
			created.setOriginDeviceId(deviceId);
			settingsMapper.insert(created);
			syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, 1, deviceId,
					syncWriteSupport.toSettingsDto(created));
			return SyncResults.accepted(change, 1, Resolution.NONE);
		}
		// G 整体接受；H 先做字段级合并，得到目标状态
		boolean fastPath = change.getBaseVersion().equals(current.getVersion());
		BeatUserSettings target = fastPath ? mergeSent(current, dto, change) : mergeSettings(current, dto, change);
		int newVersion = current.getVersion() + 1;
		// 为防止某些字段在客户端不传的时候为null导致服务器错误
		if (target.getTimerReminderMinutes() == null) target.setTimerReminderMinutes(current.getTimerReminderMinutes());
		if (target.getMotivationSource() == null) target.setMotivationSource(current.getMotivationSource());
		if (target.getOnboarded() == null) target.setOnboarded(current.getOnboarded());
		// fastPath：客户端的字段时间和服务端已有的合并，客户端没传的不要丢
		if (fastPath) {
			Map<String, Long> times = new HashMap<>();
			if (current.getFieldUpdatedAt() != null) {
				times.putAll(current.getFieldUpdatedAt());
			}
			if (dto.getFieldUpdatedAt() != null) {
				times.putAll(dto.getFieldUpdatedAt());
			}
			target.setFieldUpdatedAt(times.isEmpty() ? null : times);
		}
		// 乐观锁更新：version 匹配才生效
		int rows = settingsMapper.update(null,
				setAllSettingsFields(new LambdaUpdateWrapper<BeatUserSettings>()
						.eq(BeatUserSettings::getUserId, userId)
						.eq(BeatUserSettings::getVersion, current.getVersion()), target)
						.set(BeatUserSettings::getVersion, newVersion)
						.set(BeatUserSettings::getClientUpdatedAt, change.getClientUpdatedAt())
						.set(BeatUserSettings::getOriginDeviceId, deviceId)
						.set(BeatUserSettings::getUpdatedAt, now));
		if (rows != 1) {
			throw new IllegalStateException("更新用户设置失败 userId=" + userId);
		}
		// 用更新后的真实落库状态做变更日志快照，供其他设备 Pull 到合并结果
		SettingsDTO snapshot = syncWriteSupport.toSettingsDto(settingsMapper.selectById(userId));
		syncWriteSupport.saveChangeLog(userId, change, SyncOp.UPSERT, newVersion, deviceId, snapshot);
		if (fastPath) {
			return SyncResults.accepted(change, newVersion, Resolution.NONE);
		}
		// H：冲突已按字段级合并，返回 CONFLICT + 合并后的权威内容，客户端据此对齐本地
		SyncPushItemResult result = SyncResults.accepted(change, newVersion, Resolution.FIELD_MERGED);
		result.setStatus(PushStatus.CONFLICT);
		result.setServerPayload(objectMapper.valueToTree(snapshot));
		return result;
	}

	/**
	 * 版本冲突时的字段级合并（需求 5.9 规则 H）：
	 * 对每个合并单位，clientTime = dto.fieldUpdatedAt[该项]（缺省 change.clientUpdatedAt），
	 * serverTime = current.fieldUpdatedAt[该项]（缺省 current.clientUpdatedAt，再缺省 0）；
	 * clientTime > serverTime 才采用客户端值和时间，否则（含相等）保留服务端。
	 */
	private BeatUserSettings mergeSettings(BeatUserSettings current, SettingsDTO dto, SyncChange change) {
		// 先整体保留服务端值，客户端胜出的合并单位再逐个覆盖
		BeatUserSettings merged = BeanUtil.copyProperties(current, BeatUserSettings.class);
		Map<String, Long> mergedTimes = new HashMap<>();
		if (current.getFieldUpdatedAt() != null) {
			mergedTimes.putAll(current.getFieldUpdatedAt());
		}
		for (String unit : SETTINGS_MERGE_UNITS) {
			if (!sent(change, unit)) {
				continue;
			}
			long clientTime = fieldTime(dto.getFieldUpdatedAt(), unit, change.getClientUpdatedAt());
			long serverTime = fieldTime(current.getFieldUpdatedAt(), unit, current.getClientUpdatedAt());
			if (clientTime > serverTime) {
				mergedTimes.put(unit, clientTime);
				applyClientUnit(merged, dto, unit);
			}
		}
		merged.setFieldUpdatedAt(mergedTimes);
		return merged;
	}

	/**
	 * fastPath：以服务端当前值为底，只覆盖客户端传了的合并单位
	 */
	private BeatUserSettings mergeSent(BeatUserSettings current, SettingsDTO dto, SyncChange change) {
		BeatUserSettings target = BeanUtil.copyProperties(current, BeatUserSettings.class);
		for (String unit : SETTINGS_MERGE_UNITS) {
			if (sent(change, unit)) {
				applyClientUnit(target, dto, unit);
			}
		}
		return target;
	}

	/**
	 * 读取某个合并单位的最后修改时间：
	 * 优先取字段级时间戳，没有则回退整体时间戳，再没有为 0。
	 */
	private long fieldTime(Map<String, Long> fieldUpdatedAt, String unit, Long fallback) {
		Long time = fieldUpdatedAt != null ? fieldUpdatedAt.get(unit) : null;
		if (time == null) {
			time = fallback;
		}
		return time != null ? time : 0L;
	}

	/**
	 * 把客户端胜出的合并单位的值覆盖到合并结果上（payRule 四个字段整体覆盖）。
	 */
	private void applyClientUnit(BeatUserSettings merged, SettingsDTO dto, String unit) {
		switch (unit) {
			case "payRule" -> {
				PayRule payRule = dto.getPayRule();
				merged.setPayMode(payRule.getPayMode());
				merged.setBaseRateCents(payRule.getBaseRateCents());
				merged.setOvertimeThresholdMinutes(payRule.getOvertimeThresholdMinutes());
				merged.setCustomRates(payRule.getCustomRates());
			}
			case "switches" -> merged.setSwitches(dto.getSwitches());
			case "timerReminderMinutes" -> merged.setTimerReminderMinutes(dto.getTimerReminderMinutes());
			case "motivationSource" -> merged.setMotivationSource(dto.getMotivationSource());
			case "customMotivations" -> merged.setCustomMotivations(dto.getCustomMotivations());
			case "theme" -> merged.setTheme(dto.getTheme());
			case "onboarded" -> merged.setOnboarded(dto.getOnboarded());
			case "toolsOrder" -> merged.setToolsOrder(dto.getToolsOrder());
			case "toolsHidden" -> merged.setToolsHidden(dto.getToolsHidden());
			default -> { /* 未知合并单位不处理 */ }
		}
	}

	/**
	 * 为更新语句显式设置所有设置字段（包括置 null，避免实体更新跳过 null 值导致旧值残留）。
	 */
	private LambdaUpdateWrapper<BeatUserSettings> setAllSettingsFields(LambdaUpdateWrapper<BeatUserSettings> wrapper,
	                                                                   BeatUserSettings s) {
		return wrapper.set(BeatUserSettings::getPayMode, s.getPayMode())
				.set(BeatUserSettings::getBaseRateCents, s.getBaseRateCents())
				.set(BeatUserSettings::getOvertimeThresholdMinutes, s.getOvertimeThresholdMinutes())
				.set(BeatUserSettings::getCustomRates, jsonOrNull(s.getCustomRates()))
				.set(BeatUserSettings::getSwitches, jsonOrNull(s.getSwitches()))
				.set(BeatUserSettings::getTimerReminderMinutes, s.getTimerReminderMinutes())
				.set(BeatUserSettings::getMotivationSource, s.getMotivationSource())
				.set(BeatUserSettings::getCustomMotivations, jsonOrNull(s.getCustomMotivations()))
				.set(BeatUserSettings::getTheme, jsonOrNull(s.getTheme()))
				.set(BeatUserSettings::getOnboarded, s.getOnboarded())
				.set(BeatUserSettings::getToolsOrder, jsonOrNull(s.getToolsOrder()))
				.set(BeatUserSettings::getToolsHidden, jsonOrNull(s.getToolsHidden()))
				.set(BeatUserSettings::getFieldUpdatedAt, jsonOrNull(s.getFieldUpdatedAt()));
	}

	// 判断客户端这一项有没有传（显式传 null 也算传了，用来清空）
	private boolean sent(SyncChange change, String unit) {
		return change.getPayload() != null && change.getPayload().has(unit);
	}

	private String toJson(Object obj) {
		try {
			return objectMapper.writeValueAsString(obj);
		} catch (JacksonException e) {
			throw new IllegalStateException("对象序列化为 JSON 失败", e);
		}
	}

	/**
	 * 对象为 null 时返回 null，否则序列化为 JSON。
	 * Wrapper 的 set 不会应用 Jackson3TypeHandler，JSON 列必须手动序列化。
	 */
	private String jsonOrNull(Object v) {
		return v == null ? null : toJson(v);
	}

	@Override
	public void purge(Long userId) {
		settingsMapper.delete(new LambdaQueryWrapper<BeatUserSettings>()
				.eq(BeatUserSettings::getUserId, userId));
	}
}
