package com.beat.pay.service.impl;

import com.beat.pay.dto.phase3.MembershipProductsVO;
import com.beat.pay.mapper.BeatMembershipProductMapper;
import com.beat.pay.service.MembershipProductService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class MembershipProductServiceImpl implements MembershipProductService {
    private final BeatMembershipProductMapper productMapper;

    @Override
    public MembershipProductsVO list() {
        throw new UnsupportedOperationException("TODO: list");
    }
}
