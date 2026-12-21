package com.beat.pay.controller;

import com.beat.pay.common.Result;
import com.beat.pay.dto.stats.StatsSummaryVO;
import com.beat.pay.security.UserContext;
import com.beat.pay.service.StatsService;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v2")
@RequiredArgsConstructor
public class StatsController {

    private final StatsService statsService;

    /** API-STA-01（需求：STA-007） */
    @GetMapping("/stats/summary")
    public Result<StatsSummaryVO> summary(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) String tag) {
        return Result.ok(statsService.summary(UserContext.userId(), dateFrom, dateTo, tag));
    }
}
