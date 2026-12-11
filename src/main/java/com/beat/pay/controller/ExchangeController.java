package com.beat.pay.controller;

import com.beat.pay.common.Result;
import com.beat.pay.dto.exchange.ExchangeQuery;
import com.beat.pay.dto.exchange.ExchangeResultVO;
import com.beat.pay.security.UserContext;
import com.beat.pay.service.ExchangeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class ExchangeController {

    private final ExchangeService exchangeService;

    /** API-TOL-01（需求：TOOL-017a）：只返回换算结果，不返回 rate 字段 */
    @GetMapping("/tools/exchange")
    public Result<ExchangeResultVO> exchange(@Valid @ModelAttribute ExchangeQuery query) {
        return Result.ok(exchangeService.convert(UserContext.userId(), query));
    }
}
