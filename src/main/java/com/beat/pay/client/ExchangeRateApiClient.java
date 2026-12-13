package com.beat.pay.client;

import com.beat.pay.config.BizProperties;
import com.beat.pay.dto.exchange.upstream.EraResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.TreeMap;



/**
 * ExchangeRate-API（免费档 1500 次/月）：仅用于后端“换算结果”接口，
 * 其原始汇率不得下发给客户端（条款待邮件确认，见二期需求文档 3.3）。
 * 调用额度由 ExchangeServiceImpl 通过 Redis 计数控制，本类不做计数。
 */

@Component
@RequiredArgsConstructor
public class ExchangeRateApiClient implements ExchangeRateSource {
	private final RestClient restClient;
	private final BizProperties bizProp;

	@Override
	public Snapshot fetch(String base) {
		BizProperties.Exchange exchange = bizProp.getExchange();
		if (exchange.getEraApiKey() == null || exchange.getEraApiKey().isBlank()) throw new IllegalStateException("ERA_API_KEY 未配置");
		EraResponse r;
		try {
			r = restClient.get()
					.uri(exchange.getEraUrlTemplate(), exchange.getEraApiKey(), base)   // 按出现顺序替换 {key}、{base}
					.retrieve()
					.body(EraResponse.class);
		} catch (RestClientException e) {
			// 不带 cause：异常信息里有含 Key 的完整 URL
			throw new IllegalStateException("ExchangeRate-API 请求失败：" + e.getClass().getSimpleName());
		}
		return toSnapshot(r, base);
	}
	static Snapshot toSnapshot(EraResponse r, String base) {
		if (r == null || !"success".equals(r.result()) || r.conversionRates() == null) {
			throw new IllegalStateException("ExchangeRate-API 返回失败：" + (r == null ? "空响应" : r.errorType()));
		}
		long updatedAt = r.timeLastUpdateUnix() != null
				? r.timeLastUpdateUnix() * 1000
				: System.currentTimeMillis();
		String rateDate = Instant.ofEpochMilli(updatedAt).atZone(ZoneOffset.UTC).toLocalDate().toString();
		return new Snapshot("EXCHANGERATE_API", base, rateDate, updatedAt, new TreeMap<>(r.conversionRates()));
	}
}
