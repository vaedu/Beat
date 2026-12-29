package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.beat.pay.dto.phase3.MembershipProductsVO;
import com.beat.pay.entity.BeatMembershipProduct;
import com.beat.pay.mapper.BeatMembershipProductMapper;
import com.beat.pay.service.MembershipProductService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MembershipProductServiceImpl implements MembershipProductService {
    private final BeatMembershipProductMapper productMapper;

    @Override
    public MembershipProductsVO list() {
        // 获取服务器当前时间毫秒
        long now = System.currentTimeMillis();
        // 从数据库中查询数据
        List<BeatMembershipProduct> list = productMapper.selectList(new LambdaQueryWrapper<BeatMembershipProduct>()
                .and(w -> w.isNull(BeatMembershipProduct::getSaleEndAt)
                        .or()
                        .lt(BeatMembershipProduct::getSaleEndAt, now))
                .eq(BeatMembershipProduct::getEnabled, true)
                .orderByDesc(BeatMembershipProduct::getSortOrder)
        );
        // 对查出来的数据进行处理
        List<MembershipProductsVO.Item> resultList = new ArrayList<>();
        for (BeatMembershipProduct product : list) {
            resultList.add(new MembershipProductsVO.Item(product.getProductId(), product.getKind(),
                    product.getSortOrder(), product.getSaleEndAt()));
        }
        return new MembershipProductsVO(now,resultList);
    }
}
