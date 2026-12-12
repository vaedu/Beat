package com.beat.pay.client;


import com.beat.pay.config.BizProperties;
import com.beat.pay.dto.exchange.upstream.FrankfurterRate;
import lombok.RequiredArgsConstructor;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Frankfurter（ECB 参考汇率）：用于下发 CNY 基准汇率表
 */

@Component
@RequiredArgsConstructor
public class FrankfurterClient implements ExchangeRateSource {
	private final RestClient restClient;
	private final BizProperties bizProp;

	@Override
	public Snapshot fetch(String base) {
		BizProperties.Exchange exchange = bizProp.getExchange();
		List<FrankfurterRate> list;
		try {
			list = restClient.get()
					.uri(UriComponentsBuilder.fromUriString(exchange.getFrankfurterUrl())
							.queryParam("base", base)
							.build().encode().toUri())
					.retrieve()
					.body(new ParameterizedTypeReference<>() {});
		} catch (RestClientException e) {
			throw new IllegalStateException("Frankfurter 请求失败", e);
		}
		return toSnapshot(list, base, exchange.getCurrencies());
	}

	static Snapshot toSnapshot(List<FrankfurterRate> list, String base, Collection<String> allowed) {
		if (list == null || list.isEmpty()) throw new IllegalStateException("Frankfurter 返回为空");
		Map<String, BigDecimal> rates = new TreeMap<>();
		String rateDate = null;
		for (FrankfurterRate r : list) {
			if (r.rate() == null || r.quote() == null || r.date() == null) continue;
			if (!allowed.isEmpty() && !allowed.contains(r.quote())) continue;   // 白名单为空则不过滤
			rates.put(r.quote(), r.rate());
			if (rateDate == null || r.date().compareTo(rateDate) > 0) rateDate = r.date();
		}
		if (rates.isEmpty()) throw new IllegalStateException("Frankfurter 无有效汇率");
		rates.putIfAbsent(base, BigDecimal.ONE);
		return new Snapshot("FRANKFURTER", base, rateDate, System.currentTimeMillis(), rates);
	}
}
