package com.beat.pay.dto.exchange;

import lombok.Data;

/** GET /tools/exchange 响应 data：只返回换算结果，不返回 rate 字段 */
@Data
public class ExchangeResultVO {
    private String from;
    private String to;
    private String amount;
    private String result;
    private Long updatedAt;
    private String source;
}
