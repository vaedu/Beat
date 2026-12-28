package com.beat.pay.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.beat.pay.entity.BeatPointsAccount;

public interface BeatPointsAccountMapper extends BaseMapper<BeatPointsAccount> {
    // TODO: 按需添加行锁查询（SELECT ... FOR UPDATE）与首次建行，避免并发重复发放
}
