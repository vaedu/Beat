package com.beat.pay.service;

import com.beat.pay.dto.stats.StatsSummaryVO;
import java.time.LocalDate;

public interface StatsService {

    /** API-STA-01（需求：STA-007）：云端按区间（及可选标签）汇总，用于与客户端本地统计对账 */
    StatsSummaryVO summary(Long userId, LocalDate dateFrom, LocalDate dateTo, String tag);
}
