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
		// 1. 从 Redis 读取当前汇率表，缺失则视为汇率服务不可用
		ExchangeRateSource.Snapshot snapshot = load(RedisKeys.FX_TABLE)
				.orElseThrow(() -> new BizException(ErrorCode.EXCHANGE_UNAVAILABLE));

		// 2. 转成按币种代码排序的字符串汇率表
		Map<String, String> rates = new TreeMap<>();
		snapshot.rates().forEach((code, rate) -> {
			if (rate != null) rates.put(code, rate.toPlainString());   // 缺值的币种直接不出现
		});

		// 3. 组装返回：汇率表、汇率日期、基准币种、更新时间、数据来源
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
			// 1. 从 Redis 取 JSON；key 不存在返回空
			String json = redis.opsForValue().get(key);
			if (json == null) return Optional.empty();
			// 2. 反序列化为汇率快照
			return Optional.of(objectMapper.readValue(json, ExchangeRateSource.Snapshot.class));
		} catch (RuntimeException e) {          // Redis 不可用、JSON 损坏都按"无数据"处理
			log.warn("读取汇率缓存失败 key={}", key, e);
			return Optional.empty();
		}
	}

	@Override
	public ExchangeResultVO convert(ExchangeQuery query) {
		// 1. 汇率功能未开启直接拒绝
		BizProperties.Exchange exchange = biz.getExchange();
		if (!exchange.isEnabled()) throw new BizException(ErrorCode.EXCHANGE_UNAVAILABLE);
		// 2. 读取全量汇率表，用于判断两个币种是否都受支持
		ExchangeRateSource.Snapshot table = load(RedisKeys.FX_TABLE)
				.orElseThrow(() -> new BizException(ErrorCode.EXCHANGE_UNAVAILABLE));
		if (!table.rates().containsKey(query.getFrom()) || !table.rates().containsKey(query.getTo())) {
			throw new BizException(ErrorCode.EXCHANGE_CURRENCY_UNSUPPORTED);   // 70002
		}
		// 3. 金额不能低于配置的最小换算金额
		if (query.getAmount().compareTo(exchange.getMinAmount()) < 0) throw new BizException(ErrorCode.EXCHANGE_AMOUNT_TOO_SMALL);
		// 4. 以源币种为基准取快照，并取出目标币种的汇率
		ExchangeRateSource.Snapshot snapshot = getExchange(query.getFrom());
		BigDecimal rate = snapshot.rates().get(query.getTo());
		if (rate == null) throw new BizException(ErrorCode.EXCHANGE_CURRENCY_UNSUPPORTED);
		// 5. 金额 × 汇率，保留 6 位小数并去掉无意义的尾零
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
		// 1. 汇率功能未开启则跳过刷新
		BizProperties.Exchange exchange = biz.getExchange();
		if (!exchange.isEnabled()) return;
		try {
			// 2. 拉取基准币种的汇率表并写入 Redis，过期时间取配置的表缓存时长
			ExchangeRateSource.Snapshot frank = furterClient.fetch(exchange.getBaseCurrency());
			save(RedisKeys.FX_TABLE,frank,Duration.ofHours(exchange.getTableTtlHours()));
		} catch (RuntimeException e) {
			log.warn("刷新汇率表失败，保留旧数据:{}",e.getMessage());
		}
	}

	@Override
	public void prewarmEra() {
		// 1. 汇率功能未开启则跳过预热
		BizProperties.Exchange exchange = biz.getExchange();
		if (!exchange.isEnabled()) return;
		// 2. 逐个预热配置里列出的基准币种，单个失败不影响其他币种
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
		// 1. 缓存键按 币种 + UTC 当日日期 生成，保证每天一份快照
		String key = RedisKeys.fxEra(base, LocalDate.now(ZoneId.of("UTC")));
		// 2. 命中缓存直接返回
		Optional<ExchangeRateSource.Snapshot> cache = load(key);
		if (cache.isPresent()) return cache.get();
		// 3. 未命中时先递增当月调用计数，配额已用尽则不再请求上游
		if (isApiKeyMax()){
			log.warn("ExchangeRate-API 调用配额已用尽，跳过预热");
			throw new BizException(ErrorCode.EXCHANGE_UNAVAILABLE);
		}

		try {
			// 4. 调用上游接口拉取汇率，并写入缓存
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
		// 1. 以 UTC 年月作为计数键，原子自增得到本次调用序号
		String key = RedisKeys.fxEraQuota(YearMonth.now(ZoneId.of("UTC")));
		Long n = redis.opsForValue().increment(key);
		// 2. 首次创建计数键时设置 35 天过期（覆盖整个自然月）
		if (n != null && n == 1) redis.expire(key,Duration.ofDays(35L));
		// 3. 达到配额保护阈值即认为本月配额已用尽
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
		// 1. 快照序列化为 JSON，按给定 TTL 写入 Redis
		redis.opsForValue().set(key, objectMapper.writeValueAsString(s), ttl);
	}
}
