package com.beat.pay.job;

import com.beat.pay.service.HolidaySyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 定时同步节假日（CFG-003）。默认不启用：业务实现完成后，把 beat.biz.holiday.sync-enabled 改为 true。
 * GitHub Actions 每天北京时间 04:17 把 holiday-cn 数据同步到 OBS，这里在其后运行。
 */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(prefix = "beat.biz.holiday", name = "sync-enabled", havingValue = "true")
public class HolidaySyncJob {

	private final HolidaySyncService holidaySyncService;

	/** 每天 05:30（北京时间） */
	@Scheduled(cron = "${beat.biz.holiday.sync-cron:0 30 5 * * *}", zone = "Asia/Shanghai")
	public void sync() {
		syncSafely("定时任务");
	}

	/** 启动后执行一次：syncFromObs 幂等，数据没变化不写库，所以不需要判断库里是否已有数据 */
	@EventListener(ApplicationReadyEvent.class)
	public void syncOnStartup() {
		syncSafely("应用启动");
	}

	private void syncSafely(String trigger) {
		try {
			List<Integer> updatedYears = holidaySyncService.syncFromObs();
			log.info("节假日同步完成 trigger={} updatedYears={}", trigger, updatedYears);
		} catch (Exception e) {
			// 同步失败只记录日志，不向外抛，避免影响应用启动或共享调度线程中的其他任务。
			log.warn("节假日同步失败 trigger={}", trigger, e);
		}
	}
}
