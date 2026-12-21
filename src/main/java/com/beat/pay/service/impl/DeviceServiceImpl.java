package com.beat.pay.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.device.DeviceInfo;
import com.beat.pay.dto.device.DeviceVO;
import com.beat.pay.entity.SysUserDevice;
import com.beat.pay.entity.SysUserSession;
import com.beat.pay.enums.DeviceStatus;
import com.beat.pay.mapper.SysUserDeviceMapper;
import com.beat.pay.mapper.SysUserSessionMapper;
import com.beat.pay.service.DeviceService;

import java.util.List;

import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@AllArgsConstructor
public class DeviceServiceImpl implements DeviceService {
	private final SysUserDeviceMapper deviceMapper;
	private final SysUserSessionMapper sessionMapper;

	@Override
	public DeviceVO upsertCurrent(Long userId, Long sessionId, DeviceInfo req) {
		// 1. 查出当前登录会话，确认这台设备就是本次登录使用的设备
		SysUserSession session = sessionMapper.selectOne(new LambdaQueryWrapper<SysUserSession>()
				.eq(SysUserSession::getUserId, userId)
				.eq(SysUserSession::getId, sessionId)
		);
		if (session == null || !session.getDeviceId().equals(req.getDeviceId())) {
			throw new BizException(ErrorCode.FORBIDDEN);   // 只能更新当前登录的这台设备
		}
		long now = System.currentTimeMillis();
		// 2. 按 用户 + 设备号 查已有设备记录
		SysUserDevice device = deviceMapper.selectOne(new LambdaQueryWrapper<SysUserDevice>()
				.eq(SysUserDevice::getUserId, userId)
				.eq(SysUserDevice::getDeviceId, req.getDeviceId())
		);
		if (device == null) {
			// 3. 首次上报：创建一条新的设备记录
			device = new SysUserDevice();
			device.setUserId(userId);
			device.setDeviceId(req.getDeviceId());
			device.setStatus(DeviceStatus.ACTIVE);
		}
		// 4. 用本次上报的值覆盖设备信息（新老设备都走这里）
		device.setDeviceName(req.getDeviceName());
		device.setDeviceModel(req.getDeviceModel());
		device.setOsVersion(req.getOsVersion());
		device.setAppVersion(req.getAppVersion());
		device.setDeviceType(req.getDeviceType());
		device.setLastActiveAt(now);
		// 5. 没有主键说明是新记录走插入，否则按主键更新
		if (device.getId() == null) deviceMapper.insert(device);
		else deviceMapper.updateById(device);
		// 6. 转成对外视图返回
		return BeanUtil.copyProperties(device, DeviceVO.class);
	}

	@Override
	public List<DeviceVO> list(Long userId, String currentDeviceId) {
		// 1. 查询该用户所有有效设备，按最后活跃时间倒序（最近使用的排前面）
		List<SysUserDevice> sysUserDevices = deviceMapper.selectList(new LambdaQueryWrapper<SysUserDevice>()
				.eq(SysUserDevice::getUserId, userId)
				.eq(SysUserDevice::getStatus, DeviceStatus.ACTIVE)
				.orderByDesc(SysUserDevice::getLastActiveAt)
		);
		// 2. 转 VO，并标记出请求方当前所在的设备
		return sysUserDevices.stream().map(d -> {
			DeviceVO vo = BeanUtil.copyProperties(d, DeviceVO.class);
			vo.setCurrent(vo.getDeviceId().equals(currentDeviceId));
			return vo;
		}).toList();
	}

	@Override
	public void revoke(Long userId, String currentDeviceId, String deviceId) {
		// 1. 不允许撤销当前正在使用的设备
		if (currentDeviceId.equals(deviceId)) {
			throw new BizException(ErrorCode.INVALID_PARAM);
		}
		// 2. 查出目标设备，确认它属于当前用户（防止越权撤销他人设备）
		SysUserDevice device = deviceMapper.selectOne(new LambdaQueryWrapper<SysUserDevice>()
				.eq(SysUserDevice::getId, deviceId));
		if (!device.getUserId().equals(userId)) throw new BizException(ErrorCode.FORBIDDEN);
		// 3. 删除该设备记录
		deviceMapper.delete(new LambdaQueryWrapper<SysUserDevice>()
				.eq(SysUserDevice::getUserId, userId)
				.eq(SysUserDevice::getDeviceId, deviceId));

	}
}
