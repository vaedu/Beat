package com.beat.pay.job;

import com.beat.pay.service.HolidaySyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时同步节假日（CFG-003）。默认不启用：业务实现完成后，把 beat.biz.holiday.sync-enabled 改为 true。
 * GitHub Actions 每天北京时间 04:17 把 holiday-cn 数据同步到 OBS，这里在其后运行。
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "beat.biz.holiday", name = "sync-enabled", havingValue = "true")
public class HolidaySyncJob {

	private final HolidaySyncService holidaySyncService;

	/** 每天 05:30（北京时间） */
	@Scheduled(cron = "${beat.biz.holiday.sync-cron:0 30 5 * * *}", zone = "Asia/Shanghai")
	public void sync() {
		// TODO: 调用 holidaySyncService.syncFromObs()；
		//       异常必须在这里捕获并记 warn 日志，不要向外抛，避免影响其他定时任务（共用调度线程）
	}

	/** 启动后执行一次：syncFromObs 幂等，数据没变化不写库，所以不需要判断库里是否已有数据 */
	@EventListener(ApplicationReadyEvent.class)
	public void syncOnStartup() {
		// TODO: 同 sync()；异常同样要吞掉，不能让应用启动失败
	}
}
