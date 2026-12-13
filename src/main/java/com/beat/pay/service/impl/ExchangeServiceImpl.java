package com.beat.pay.service.impl;

import com.beat.pay.client.ExchangeRateApiClient;
import com.beat.pay.client.ExchangeRateSource;
import com.beat.pay.client.FrankfurterClient;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.common.RedisKeys;
import com.beat.pay.config.BizProperties;
import com.beat.pay.dto.exchange.ExchangeQuery;
import com.beat.pay.dto.exchange.ExchangeRatesVO;
import com.beat.pay.dto.exchange.ExchangeResultVO;
import com.beat.pay.service.ExchangeService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

@Service
@Slf4j
@AllArgsConstructor
public class ExchangeServiceImpl implements ExchangeService {
	private final FrankfurterClient furterClient;
	private final ExchangeRateApiClient exClient;
    private final BizProperties biz;
    private final StringRedisTemplate redis;
	private final ObjectMapper objectMapper;
	@Override
	public ExchangeRatesVO rates() {
		ExchangeRateSource.Snapshot snapshot = load(RedisKeys.FX_TABLE)
				.orElseThrow(() -> new BizException(ErrorCode.EXCHANGE_UNAVAILABLE));

		Map<String, String> rates = new TreeMap<>();
		snapshot.rates().forEach((code, rate) -> {
			if (rate != null) rates.put(code, rate.toPlainString());   // 缺值的币种直接不出现
		});

		ExchangeRatesVO vo = new ExchangeRatesVO();
		vo.setRates(rates);
		vo.setRateDate(snapshot.rateDate());
		vo.setBase(snapshot.base());
		vo.setUpdatedAt(snapshot.updatedAt());
		vo.setSource(snapshot.source());
		return vo;
	}

	private Optional<ExchangeRateSource.Snapshot> load(String key) {
		try {
			String json = redis.opsForValue().get(key);
			if (json == null) return Optional.empty();
			return Optional.of(objectMapper.readValue(json, ExchangeRateSource.Snapshot.class));
		} catch (RuntimeException e) {          // Redis 不可用、JSON 损坏都按"无数据"处理
			log.warn("读取汇率缓存失败 key={}", key, e);
			return Optional.empty();
		}
	}

	@Override
	public ExchangeResultVO convert(ExchangeQuery query) {
		BizProperties.Exchange exchange = biz.getExchange();
		if (!exchange.isEnabled()) throw new BizException(ErrorCode.EXCHANGE_UNAVAILABLE);
		// 所有支持的汇率货币表
		ExchangeRateSource.Snapshot table = load(RedisKeys.FX_TABLE)
				.orElseThrow(() -> new BizException(ErrorCode.EXCHANGE_UNAVAILABLE));
		if (!table.rates().containsKey(query.getFrom()) || !table.rates().containsKey(query.getTo())) {
			throw new BizException(ErrorCode.EXCHANGE_CURRENCY_UNSUPPORTED);   // 70002
		}
		if (query.getAmount().compareTo(exchange.getMinAmount()) < 0) throw new BizException(ErrorCode.EXCHANGE_AMOUNT_TOO_SMALL);
		ExchangeRateSource.Snapshot snapshot = getExchange(query.getFrom());
		BigDecimal rate = snapshot.rates().get(query.getTo());
		if (rate == null) throw new BizException(ErrorCode.EXCHANGE_CURRENCY_UNSUPPORTED);
		ExchangeResultVO vo = new ExchangeResultVO();
		vo.setFrom(query.getFrom());
		vo.setTo(query.getTo());
		vo.setAmount(query.getAmount().stripTrailingZeros().toPlainString());
		vo.setResult(query.getAmount().multiply(rate).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString());
		vo.setUpdatedAt(snapshot.updatedAt());
		vo.setSource(snapshot.source());
		return vo;
	}

	@Override
	public void refreshFrankfurterTable() {
		BizProperties.Exchange exchange = biz.getExchange();
		if (!exchange.isEnabled()) return;
		try {
			ExchangeRateSource.Snapshot frank = furterClient.fetch(exchange.getBaseCurrency());
			save(RedisKeys.FX_TABLE,frank,Duration.ofHours(exchange.getTableTtlHours()));
		} catch (RuntimeException e) {
			log.warn("刷新汇率表失败，保留旧数据:{}",e.getMessage());
		}
	}

	@Override
	public void prewarmEra() {
		BizProperties.Exchange exchange = biz.getExchange();
		if (!exchange.isEnabled()) return;
		List<String> bases = exchange.getPrewarmBases();
		for (String base : bases) {
			try {
				getExchange(base);
			} catch (BizException e) {
				log.warn("预热{}失败{}", base, e.getMessage());
			}
		}
	}

	/**
	 * 获取指定基准币种在当前 UTC 日期下的 ExchangeRate-API 汇率快照。
	 * 优先从 Redis 缓存读取；缓存不存在时检查 API 调用配额，未超过配额则从上游拉取并写入缓存。
	 * 当调用配额已用尽或上游拉取失败时，抛出业务异常表示汇率服务不可用。
	 *
	 * @param base 基准币种代码
	 * @return 指定基准币种对应的汇率快照
	 * @throws BizException 当 ExchangeRate-API 调用配额已用尽或汇率数据拉取失败时抛出
	 */
	private ExchangeRateSource.Snapshot getExchange(String base) {
		String key = RedisKeys.fxEra(base, LocalDate.now(ZoneId.of("UTC")));
		Optional<ExchangeRateSource.Snapshot> cache = load(key);
		if (cache.isPresent()) return cache.get();
		if (isApiKeyMax()){
			log.warn("ExchangeRate-API 调用配额已用尽，跳过预热");
			throw new BizException(ErrorCode.EXCHANGE_UNAVAILABLE);
		}

		try {
			ExchangeRateSource.Snapshot fetch = exClient.fetch(base);
			save(key, fetch, Duration.ofHours(biz.getExchange().getEraCacheTtlHours()));
			return fetch;
		} catch (IllegalStateException e) {
			log.warn("ExchangeRate-API 拉取失败{}", e.getMessage());
			throw new BizException(ErrorCode.EXCHANGE_UNAVAILABLE);
		}

	}

	/**
	 * 递增当前 UTC 月份的 ExchangeRate-API 调用计数，并在首次创建计数键时设置过期时间。
	 *
	 * @return 当递增后的月度调用计数等于配置的配额保护阈值时返回 true，否则返回 false
	 */
	private boolean isApiKeyMax(){
		String key = RedisKeys.fxEraQuota(YearMonth.now(ZoneId.of("UTC")));
		Long n = redis.opsForValue().increment(key);
		if (n != null && n == 1) redis.expire(key,Duration.ofDays(35L));
		return n != null && n == biz.getExchange().getEraQuotaGuard();
	}

	/**
	 * 将汇率快照序列化为 JSON 字符串，并按指定过期时间写入 Redis 缓存。
	 *
	 * @param key Redis 缓存键
	 * @param s 需要保存的汇率快照数据
	 * @param ttl 缓存的有效期
	 */
	private void save(String key, ExchangeRateSource.Snapshot s, Duration ttl) {
		redis.opsForValue().set(key, objectMapper.writeValueAsString(s), ttl);
	}
}
