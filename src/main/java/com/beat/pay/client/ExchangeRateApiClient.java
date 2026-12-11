package com.beat.pay.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;


/**
 * ExchangeRate-API（免费档 1500 次/月）：仅用于后端“换算结果”接口，
 * 其原始汇率不得下发给客户端（条款待邮件确认，见二期需求文档 3.3）。
 * 调用额度由 ExchangeServiceImpl 通过 Redis 计数控制，本类不做计数。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ExchangeRateApiClient implements ExchangeRateSource {

	@Override
	public Snapshot fetch(String base) {
        // TODO: 请求汇率Ex
		throw new UnsupportedOperationException("请求汇率Ex");
	}
}
