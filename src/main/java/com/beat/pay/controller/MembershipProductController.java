package com.beat.pay.controller;

import com.beat.pay.common.Result;
import com.beat.pay.dto.phase3.MembershipProductsVO;
import com.beat.pay.service.MembershipProductService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v3")
@RequiredArgsConstructor
public class MembershipProductController {
    private final MembershipProductService productService;

    /** 公开接口：游客也可查看在售商品 */
    @GetMapping("/membership/products")
    public Result<MembershipProductsVO> products() {
        return Result.ok(productService.list());
    }
}
