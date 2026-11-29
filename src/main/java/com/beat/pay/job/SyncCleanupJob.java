package com.beat.pay.job;


import com.beat.pay.config.BizProperties;
import com.beat.pay.enums.EntityType;
import com.beat.pay.mapper.*;
import com.beat.pay.util.JobUtils;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
/**
 * 清理：超过保留期的墓碑（deleted=1 且 updated_at<now-90天）、对应的 beat_sync_change，以及过期的 beat_sync_receipt / 迁移任务
 */

@Slf4j
@Component
@AllArgsConstructor
public class SyncCleanupJob {
	private final BizProperties bizProops;
	private final JobUtils jobUtils;

	@Scheduled(cron = "0 30 3 * * *")
	public void run() {
		long now = System.currentTimeMillis();
		jobUtils.reset();
		long cutoff = now - Duration.ofDays(bizProops.getSync().getTombstoneRetentionDays()).toMillis();
		// 每个步骤各自容错：任何一步失败只记录日志，不影响后续步骤
		for (EntityType entityType : EntityType.values()) {
			try {
				jobUtils.purgeTombstoneBatch(entityType, cutoff);
			} catch (Exception e) {
				log.error("墓碑清理失败 entityType={}", entityType, e);
			}
		}
		try {
			jobUtils.purgeExpiredReceiptBatch(now);
		} catch (Exception e) {
			log.error("过期收据清理失败", e);
		}
		try {
			jobUtils.purgeExpiredMigrationTaskBatch(now);
		} catch (Exception e) {
			log.error("过期迁移任务清理失败", e);
		}
		try {
			jobUtils.logs(now);
		} catch (Exception e) {
			log.error("清理结果日志输出失败", e);
		}
	}
}
