package com.beat.pay.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.beat.pay.entity.SysUser;
import com.beat.pay.enums.UserStatus;
import com.beat.pay.mapper.SysUserMapper;
import com.beat.pay.util.JobUtils;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 注销清理：冷静期结束（deletion_scheduled_at 到期）的账号，物理删除其全部云端业务数据；须在申请后 15 个工作日内完成
 */
@Slf4j
@Component
@AllArgsConstructor
public class AccountPurgeJob {
	private final SysUserMapper userMapper;
	private final JobUtils jobUtils;

	@Scheduled(cron = "0 0 3 * * *")
	public void run() {
		long now = System.currentTimeMillis();
		// 失败的用户 id 集合：失败用户状态未变，不排除的话下一轮还会查到，造成死循环；留待明天重试
		Set<Long> failedIds = new HashSet<>();
		int purged = 0;
		int skipped = 0;
		int failed = 0;
		while (true) {
			// 只查 id，走 idx_status_deletion(status, deletion_scheduled_at) 联合索引
			List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
					.select(SysUser::getId)
					.eq(SysUser::getStatus, UserStatus.PENDING_DELETION)
					.le(SysUser::getDeletionScheduledAt, now)
					.notIn(!failedIds.isEmpty(), SysUser::getId, failedIds)
					.orderByAsc(SysUser::getDeletionScheduledAt)
					.last("LIMIT 50"));
			if (users.isEmpty()) {
				break;
			}
			for (SysUser user : users) {
				Long userId = user.getId();
				try {
					if (jobUtils.purgeUser(userId, now)) {
						purged++;
					} else {
						skipped++;
					}
				} catch (Exception e) {
					log.error("注销清理失败 userId={}", userId, e);
					failed++;
					failedIds.add(userId);
				}
			}
		}
		long elapsed = System.currentTimeMillis() - now;
		String summary = "注销清理完成：清理" + purged + "人，跳过" + skipped + "人，失败" + failed + "人，耗时" + elapsed + "ms";
		// 有失败说明有账号快到 15 个工作日上限还没清掉，用 warn 提醒
		if (failed > 0) {
			log.warn(summary);
		} else {
			log.info(summary);
		}
	}
}
