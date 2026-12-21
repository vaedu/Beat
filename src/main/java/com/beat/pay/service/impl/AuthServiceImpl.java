package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.beat.pay.client.HuaweiAccountClient;
import com.beat.pay.client.HuaweiIdentity;
import com.beat.pay.common.BizException;
import com.beat.pay.common.Constants;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.config.JwtProperties;
import com.beat.pay.dto.auth.*;
import com.beat.pay.dto.device.DeviceInfo;
import com.beat.pay.entity.*;
import com.beat.pay.enums.*;
import com.beat.pay.mapper.*;
import com.beat.pay.security.JwtUtil;
import com.beat.pay.service.AuthService;
import com.beat.pay.util.HashUtil;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;

@Service
@AllArgsConstructor
public class AuthServiceImpl implements AuthService {
	private HuaweiAccountClient huaweiAccountClient;
	private SysUserIdentityMapper sysUserIdentityMapper;
	private SysUserMapper userMapper;
	private SysUserDeviceMapper deviceMapper;
	private static final SecureRandom RANDOM = new SecureRandom();
	private SysUserSessionMapper sessionMapper;
	private final JwtProperties jwtProps;
	private final JwtUtil jwtUtil;
	private BeatUserSettingsMapper settingsMapper;
	private BeatWorkRecordMapper workRecordMapper;
	private final BizProperties bizProps;
	@Override
	@Transactional(rollbackFor = Exception.class)
	public LoginResult huaweiLogin(HuaweiLoginRequest req) {
		long now = System.currentTimeMillis();

		// 步骤1: 通过授权码换取华为账号信息
		HuaweiIdentity huaweiIdentity = huaweiAccountClient.exchangeAuthCode(req.getAuthorizationCode());
		// 【修正1】没有 UnionID 就无法确定是哪个账号，按华为授权失败处理，避免带着 null 去查库、建身份
		if (huaweiIdentity == null || huaweiIdentity.unionId() == null || huaweiIdentity.unionId().isBlank()) {
			throw new BizException(ErrorCode.HUAWEI_AUTH_FAILED);
		}

		// 步骤2: 根据 provider + unionId 查询用户身份记录
		// 【修正2】加上 provider 条件，与唯一键 (provider, union_id) 一致；改用 Lambda 写法避免列名写错
		SysUserIdentity huaweiUser = sysUserIdentityMapper.selectOne(new LambdaQueryWrapper<SysUserIdentity>()
				.eq(SysUserIdentity::getProvider, Constants.PROVIDER_HUAWEI)
				.eq(SysUserIdentity::getUnionId, huaweiIdentity.unionId()));

		// 步骤3: 新用户注册或老用户更新
		boolean isNewUser = huaweiUser == null;
		if (isNewUser) {
			// 【修正3】昵称/头像只是展示用，超过列长度就不存，不能因此让登录失败
			// （nickname VARCHAR(64)，avatar_url VARCHAR(512)）
			String nickname = huaweiIdentity.nickname();
			if (nickname != null && nickname.length() > 64) {
				nickname = null;
			}
			String avatarUrl = huaweiIdentity.avatarUrl();
			if (avatarUrl != null && avatarUrl.length() > 512) {
				avatarUrl = null;
			}

			// 3.1 创建新用户主记录
			SysUser sysUser = new SysUser();
			sysUser.setAvatarUrl(avatarUrl);
			sysUser.setNickname(nickname);
			sysUser.setStatus(UserStatus.ACTIVE);
			sysUser.setLastLoginAt(now);
			userMapper.insert(sysUser);

			// 3.2 创建华为身份绑定记录
			huaweiUser = new SysUserIdentity();
			huaweiUser.setUserId(sysUser.getId());
			huaweiUser.setProvider(Constants.PROVIDER_HUAWEI);
			huaweiUser.setUnionId(huaweiIdentity.unionId());
			huaweiUser.setOpenId(huaweiIdentity.openId());
			huaweiUser.setLastLoginAt(now);
			sysUserIdentityMapper.insert(huaweiUser);
		} else {
			// 3.3 老用户：openId 变化时更新（用 Objects.equals，库里的 openId 可能为 null）
			// 另外身份表的最近登录时间每次登录都要更新，不能只在 openId 变化时才更新
			if (!Objects.equals(huaweiUser.getOpenId(), huaweiIdentity.openId())) {
				huaweiUser.setOpenId(huaweiIdentity.openId());
			}

			huaweiUser.setLastLoginAt(now);
			sysUserIdentityMapper.updateById(huaweiUser);
		}

		// 步骤4: 获取用户主记录并检查账号状态
		SysUser user = userMapper.selectById(huaweiUser.getUserId());
		// 兜底：有身份映射却查不到用户属于数据不一致，不要往下走空指针
		if (user == null) {
			throw new BizException(ErrorCode.INTERNAL_ERROR);
		}
		UserStatus status = user.getStatus();

		// 4.1 账号被冻结：拒绝登录
		if (status == UserStatus.FROZEN) {
			throw new BizException(ErrorCode.ACCOUNT_RESTRICTED);
		}

		if (status == UserStatus.PENDING_DELETION) {
			// 静默登录不是用户本人操作，不能借此撤销注销；只有用户主动点登录才恢复
			if (req.getLoginType() != LoginType.INTERACTIVE) {
				throw new BizException(ErrorCode.ACCOUNT_RESTRICTED);
			}
			// 4.2 账号处于注销冷静期：撤销注销并恢复激活（同时更新最近登录）
			user.setStatus(UserStatus.ACTIVE);
			user.setDeletionRequestedAt(null);
			user.setDeletionScheduledAt(null);
			userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
					.eq(SysUser::getId, user.getId())
					.set(SysUser::getStatus, UserStatus.ACTIVE)
					.set(SysUser::getDeletionRequestedAt, null)
					.set(SysUser::getDeletionScheduledAt, null)
					.set(SysUser::getLastLoginAt, now)
					.set(SysUser::getUpdatedAt, now));
		} else if (!isNewUser) {
			// 【修正5】正常的老用户也要更新用户表的最近登录时间
			// （原来只有注销冷静期那个分支会更新，普通老用户的 last_login_at 永远停在注册那天）
			// 新用户在 3.1 已经写过 lastLoginAt，不用再更新
			userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
					.eq(SysUser::getId, user.getId())
					.set(SysUser::getLastLoginAt, now)
					.set(SysUser::getUpdatedAt, now));
		}
		// 同步昵称、头像：华为这次返回了有效的新值才更新，没返回就保留原来的，不会被清空
		if (!isNewUser) {
			String newNickname = huaweiIdentity.nickname();
			String newAvatar = huaweiIdentity.avatarUrl();
			boolean nicknameChanged = newNickname != null && !newNickname.isBlank()
					&& newNickname.length() <= 64 && !newNickname.equals(user.getNickname());
			boolean avatarChanged = newAvatar != null && !newAvatar.isBlank()
					&& newAvatar.length() <= 512 && !newAvatar.equals(user.getAvatarUrl());

			if (nicknameChanged || avatarChanged) {
				LambdaUpdateWrapper<SysUser> wrapper = new LambdaUpdateWrapper<SysUser>()
						.eq(SysUser::getId, user.getId())
						.set(SysUser::getUpdatedAt, now);
				if (nicknameChanged) {
					wrapper.set(SysUser::getNickname, newNickname);
					user.setNickname(newNickname);      // 同步内存里的对象，返回给前端的是新值
				}
				if (avatarChanged) {
					wrapper.set(SysUser::getAvatarUrl, newAvatar);
					user.setAvatarUrl(newAvatar);
				}
				userMapper.update(null, wrapper);
			}
		}
		// 步骤5: 记录或更新设备信息
		Long userId = user.getId();
		DeviceInfo d = req.getDevice();
		String deviceId = d.getDeviceId();
		SysUserDevice device = deviceMapper.selectOne(new LambdaQueryWrapper<SysUserDevice>()
				.eq(SysUserDevice::getUserId, userId)
				.eq(SysUserDevice::getDeviceId, deviceId));

		// 5.1 新设备：创建记录
		if (device == null) {
			device = new SysUserDevice();
			device.setUserId(userId);
			device.setDeviceId(deviceId);
		}

		// 5.2 更新设备信息（新设备和老设备都需要）
		device.setAppVersion(d.getAppVersion());
		if (isSyncConsented(user)) {
			device.setDeviceName(d.getDeviceName());
			device.setDeviceModel(d.getDeviceModel());
			device.setOsVersion(d.getOsVersion());
			device.setDeviceType(d.getDeviceType());
		}
		device.setStatus(DeviceStatus.ACTIVE);
		device.setLastActiveAt(now);

		if (device.getId() == null) deviceMapper.insert(device);
		else deviceMapper.updateById(device);

		// 步骤6: 管理会话及分发token
		byte[] buf = new byte[32];
		RANDOM.nextBytes(buf);
		String refreshToken = Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
		String refreshHash = HashUtil.sha256Hex(refreshToken);
		SysUserSession session = sessionMapper.selectOne(new LambdaQueryWrapper<SysUserSession>()
				.eq(SysUserSession::getUserId, userId)
				.eq(SysUserSession::getDeviceId, deviceId));
		long refreshExpiresAt = now + jwtProps.getRefreshTtlSeconds() * 1000L;
		if (session == null) {
			SysUserSession newSession = new SysUserSession();
			newSession.setUserId(userId);
			newSession.setDeviceId(deviceId);
			newSession.setRefreshTokenHash(refreshHash);
			newSession.setStatus(SessionStatus.ACTIVE);
			newSession.setLoginType(req.getLoginType());
			newSession.setRefreshExpiresAt(refreshExpiresAt);
			sessionMapper.insert(newSession);
			session = newSession;
		} else {
			sessionMapper.update(null, new LambdaUpdateWrapper<SysUserSession>()
					.eq(SysUserSession::getId, session.getId())
					.set(SysUserSession::getRefreshTokenHash, refreshHash)
					.set(SysUserSession::getPreviousRefreshTokenHash, null)
					.set(SysUserSession::getStatus, SessionStatus.ACTIVE)
					.set(SysUserSession::getLoginType, req.getLoginType())
					.set(SysUserSession::getRefreshExpiresAt, refreshExpiresAt)
					.set(SysUserSession::getLastRefreshAt, null)   // 【修正6】重新登录视为新会话，清掉上次的续期时间
					.set(SysUserSession::getRevokedAt, null)
					.set(SysUserSession::getRevokeReason, null)
					.set(SysUserSession::getUpdatedAt, now));
		}

		// 步骤7: 签发 Access Token 并组装返回
		String accessToken = jwtUtil.generateAccessToken(userId, session.getId(), deviceId);
		LoginResult result = new LoginResult();
		result.setAccessToken(accessToken);
		result.setRefreshToken(refreshToken);            // 明文，只有这一次返回
		result.setTokenType("Bearer");
		result.setExpiresIn(jwtProps.getAccessTtlSeconds());
		result.setRefreshExpiresIn(jwtProps.getRefreshTtlSeconds());
		result.setUser(toUserInfo(user));
		result.setIsNewUser(isNewUser);
		result.setHasCloudData(!isNewUser && hasCloudData(userId));
		result.setServerTime(now);
		result.setSyncConsented(isSyncConsented(user));
		return result;
	}

	@Override
	@Transactional(noRollbackFor = BizException.class)
	public TokenPair refresh(RefreshRequest req) {
		// 获取当前时间的毫秒值
		long now = System.currentTimeMillis();
		// 对refreshToken进行SHA-256哈希处理
		String hash = HashUtil.sha256Hex(req.getRefreshToken());
		// 使用hash值查询用户会话信息
		SysUserSession session = sessionMapper.selectOne(new LambdaQueryWrapper<SysUserSession>()
				.eq(SysUserSession::getRefreshTokenHash, hash));
		// 没查到用户会话信息
		if (session == null){
			// 拿上一次的rToken来再次查询
			SysUserSession session1 = sessionMapper.selectOne(new LambdaQueryWrapper<SysUserSession>()
					.eq(SysUserSession::getPreviousRefreshTokenHash, hash));
			// 还是查不到，返回 401状态码
			if (session1 == null){
				throw new BizException(ErrorCode.REFRESH_TOKEN_INVALID);
			}
			// 查到了，吊销该会话，因为有人在用这个token但视为token泄漏
			sessionMapper.update(null,new LambdaUpdateWrapper<SysUserSession>()
					.eq(SysUserSession::getId, session1.getId())
					.eq(SysUserSession::getStatus,SessionStatus.ACTIVE)
					.set(SysUserSession::getStatus,SessionStatus.REVOKED)
					.set(SysUserSession::getRevokeReason,RevokeReason.REPLAY)
					.set(SysUserSession::getUpdatedAt,now));
			throw new BizException(ErrorCode.REFRESH_TOKEN_REPLAYED);
		}
		// 查到了
		// 检查会话状态是否被登出或吊销过 是->提示 当前设备会话已被撤销 业务错误码20007
		if (session.getStatus() != SessionStatus.ACTIVE) {
			throw new BizException(ErrorCode.SESSION_REVOKED);
		}
		// 检查refreshToken是否过期 是->提示 refreshToken已过期 业务错误码20004
		if (session.getRefreshExpiresAt() < now) {
			throw new BizException(ErrorCode.REFRESH_TOKEN_INVALID);
		}
		//利用会话查用户id
		Long userId = session.getUserId();
		// 利用用户id查用户信息
		SysUser user = userMapper.selectById(userId);
		// 若会话还存在但用户已经被物理删除的情况
		if (user == null) {
			throw new BizException(ErrorCode.REFRESH_TOKEN_INVALID);   // 账号已不存在，客户端回到登录页
		}
		// 若用户状态为冻结或注销冷静期 是->提示 账户已被冻结或处于注销冷静期 业务错误码20008
		if (user.getStatus() != UserStatus.ACTIVE) {
			throw new BizException(ErrorCode.ACCOUNT_RESTRICTED);
		}
		// 生成新的refreshToken及其哈希并进行轮换
		byte[] buf = new byte[32];
		RANDOM.nextBytes(buf);
		String refreshToken = Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
		String newHash = HashUtil.sha256Hex(refreshToken);
		int updateRow = sessionMapper.update(null, new LambdaUpdateWrapper<SysUserSession>()
				.eq(SysUserSession::getId, session.getId())
				.eq(SysUserSession::getRefreshTokenHash, hash)
				.eq(SysUserSession::getStatus, SessionStatus.ACTIVE)
				.set(SysUserSession::getPreviousRefreshTokenHash, hash)
				.set(SysUserSession::getRefreshTokenHash, newHash)
				.set(SysUserSession::getRefreshExpiresAt, now + jwtProps.getRefreshTtlSeconds() * 1000L)
				.set(SysUserSession::getLastRefreshAt, now)
				.set(SysUserSession::getUpdatedAt, now)
		);
		if (updateRow != 1) {
			throw new BizException(ErrorCode.REFRESH_TOKEN_INVALID);
		}
		String accessToken = jwtUtil.generateAccessToken(userId, session.getId(), session.getDeviceId());
		TokenPair pair = new TokenPair();
		pair.setAccessToken(accessToken);
		pair.setRefreshToken(refreshToken);
		pair.setExpiresIn(jwtProps.getAccessTtlSeconds());
		pair.setRefreshExpiresIn(jwtProps.getRefreshTtlSeconds());
		pair.setServerTime(now);
		pair.setTokenType("Bearer");
		return pair;
	}

	@Override
	public void logout(Long userId, Long sessionId) {
		long now = System.currentTimeMillis();
		// 只更新属于该用户且仍活跃的会话，置为已撤销并记录登出时间与原因
		sessionMapper.update(null, new LambdaUpdateWrapper<SysUserSession>()
				.eq(SysUserSession::getId, sessionId)
				.eq(SysUserSession::getUserId, userId)
				.eq(SysUserSession::getStatus, SessionStatus.ACTIVE)
				.set(SysUserSession::getStatus, SessionStatus.REVOKED)
				.set(SysUserSession::getRevokedAt, now)
				.set(SysUserSession::getRevokeReason, RevokeReason.LOGOUT)
				.set(SysUserSession::getUpdatedAt, now));

	}

	@Override
	public void logoutAll(Long userId) {
		long now = System.currentTimeMillis();
		// 批量撤销该用户所有活跃会话
		sessionMapper.update(null, new LambdaUpdateWrapper<SysUserSession>()
				.eq(SysUserSession::getUserId, userId)
				.eq(SysUserSession::getStatus, SessionStatus.ACTIVE)
				.set(SysUserSession::getStatus, SessionStatus.REVOKED)
				.set(SysUserSession::getRevokedAt, now)
				.set(SysUserSession::getRevokeReason, "LOGOUT_ALL")
				.set(SysUserSession::getUpdatedAt, now));
	}

	private UserInfoVO toUserInfo(SysUser user) {
		// 逐字段拷贝实体到 VO
		UserInfoVO vo = new UserInfoVO();
		vo.setUserId(String.valueOf(user.getId()));   // 雪花 ID 必须转字符串
		vo.setNickname(user.getNickname());
		vo.setAvatarUrl(user.getAvatarUrl());
		vo.setStatus(user.getStatus());
		vo.setCreatedAt(user.getCreatedAt());
		vo.setDeletionScheduledAt(user.getDeletionScheduledAt());
		return vo;
	}

	private boolean hasCloudData(Long userId) {
		// 1. 存在用户设置行即认为有云端数据
		boolean hasSettings = settingsMapper.selectCount(new LambdaQueryWrapper<BeatUserSettings>()
				.eq(BeatUserSettings::getUserId, userId)) > 0;
		if (hasSettings) {
			return true;
		}
		// 2. 否则再看有没有未删除的工时记录
		return workRecordMapper.selectCount(new LambdaQueryWrapper<BeatWorkRecord>()
				.eq(BeatWorkRecord::getUserId, userId)
				.eq(BeatWorkRecord::getDeleted, false)) > 0;
	}
	private boolean isSyncConsented(SysUser user) {
		// 既要有同意时间，又要同意的是当前政策版本
		return user.getSyncConsentAt() != null
				&& bizProps.getConsent().getCurrentPolicyVersion().equals(user.getSyncConsentVersion());
	}
}
