package com.beat.pay.service.impl;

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

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

@Service
@Slf4j
@AllArgsConstructor
public class ExchangeServiceImpl implements ExchangeService {
	private final FrankfurterClient furterClient;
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
		// TODO: API-TOL-01（需求：TOOL-017a）
		throw new UnsupportedOperationException("TODO: API-TOL-01");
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
		// TODO: 定时任务（需求：TOOL-017a）预热 ExchangeRate-API 高频基准币种缓存
		throw new UnsupportedOperationException("TODO: prewarmEra");
	}
	private void save(String key, ExchangeRateSource.Snapshot s, Duration ttl) {
		redis.opsForValue().set(key, objectMapper.writeValueAsString(s), ttl);
	}
}
