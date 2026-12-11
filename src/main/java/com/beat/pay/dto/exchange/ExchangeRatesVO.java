package com.beat.pay.dto.exchange;

import java.util.Map;
import lombok.Data;

/** GET /config/exchange-rates 响应 data：CNY 基准汇率表（字符串定点数，避免浮点误差） */
@Data
public class ExchangeRatesVO {
    private String base;
    /** 汇率日期（上游数据日期，yyyy-MM-dd） */
    private String rateDate;
    /** 后端最近一次成功拉取时间（毫秒） */
    private Long updatedAt;
    private String source;
    /** key=币种代码，value=1 个基准货币可兑换的数量 */
    private Map<String, String> rates;
}
