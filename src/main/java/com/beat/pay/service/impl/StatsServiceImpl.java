package com.beat.pay.service.impl;

import com.beat.pay.dto.stats.StatsSummaryVO;
import com.beat.pay.service.StatsService;
import java.time.LocalDate;
import org.springframework.stereotype.Service;

@Service
public class StatsServiceImpl implements StatsService {

    @Override
    public StatsSummaryVO summary(Long userId, LocalDate dateFrom, LocalDate dateTo, String tag) {
        // TODO: API-STA-01（需求：STA-007）
        throw new UnsupportedOperationException("TODO: API-STA-01");
    }
}
