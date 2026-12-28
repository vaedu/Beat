package com.beat.pay.dto.phase3;

import com.beat.pay.common.PageResult;

public record PointsOverviewVO(long balance, long frozen, long available, boolean checkedInToday, int cycleDay,
                               PageResult<PointsRecordVO> records) {}
