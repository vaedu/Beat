package com.beat.pay.job;

import com.beat.pay.common.RedisKeys;
import com.beat.pay.service.ExchangeService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时刷新汇率。使用新的配置键，避免被 yml 里旧的 refresh-cron 覆盖；
 * 不配置时使用默认值（北京时间）。
 */
@Component
@RequiredArgsConstructor
public class ExchangeRateRefreshJob {

	private final ExchangeService exchangeService;
	private final StringRedisTemplate redis;

	/**
	 * Frankfurter（ECB 参考汇率，一天更新一次）：每天两次，08:30 与 23:30（北京时间）
	 */
	@Scheduled(cron = "${beat.biz.exchange.frankfurter-cron:0 30 8,23 * * *}", zone = "Asia/Shanghai")
	public void refreshFrankfurter() {
		exchangeService.refreshFrankfurterTable();
	}

	/**
	 * ExchangeRate-API 预热高频基准币种：每天一次，08:40（北京时间）；缓存键带日期，同日不会重复调用
	 */
	@Scheduled(cron = "${beat.biz.exchange.era-prewarm-cron:0 40 8 * * *}", zone = "Asia/Shanghai")
	public void prewarmEra() {
		exchangeService.prewarmEra();
	}

	@EventListener(ApplicationReadyEvent.class)
	public void warmOnStartup() {
		if (Boolean.TRUE.equals(redis.hasKey(RedisKeys.FX_TABLE))) return;   // 已有数据就不重复拉
		exchangeService.refreshFrankfurterTable();
	}
}
