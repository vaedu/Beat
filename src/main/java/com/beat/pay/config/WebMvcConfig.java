package com.beat.pay.config;

import com.beat.pay.security.AuthInterceptor;
import com.beat.pay.security.ConsentInterceptor;
import com.beat.pay.security.RateLimitInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {

    /** 免登录的公开接口：不校验 Token，改为按 IP 限流（接口文档 V1.5） */
    private static final String[] PUBLIC_PATHS = {
            "/v2/config/holidays", "/v2/config/exchange-rates", "/v2/tools/exchange",
            "/v3/membership/products"
    };

    private final AuthInterceptor authInterceptor;
    private final ConsentInterceptor consentInterceptor;
    private final RateLimitInterceptor rateLimitInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // context-path=/api，版本段（/v1、/v2）写在控制器类上，所以这里的路径要带版本段
        // 公开接口先限流（拦截器按注册顺序执行）
        registry.addInterceptor(rateLimitInterceptor)
                .addPathPatterns(PUBLIC_PATHS);
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/**")
                .excludePathPatterns("/v1/auth/huawei/login", "/v1/auth/token/refresh", "/actuator/health","/v3/iap/notifications")
                .excludePathPatterns(PUBLIC_PATHS);
        // 云同步同意校验：业务数据接口必须已同意；账号管理与同意/清除接口不受限（PRV-010）
        registry.addInterceptor(consentInterceptor)
                .addPathPatterns("/v1/sync/**", "/v1/migrations/**", "/v1/timer/**", "/v1/settings",
                        "/v1/work-records/**", "/v1/goals", "/v1/schedules", "/v1/payrolls",
                        "/v1/notifications", "/v1/devices/**",
                        "/v2/stats/**", "/v2/backup/**",  // 二期：统计对账、云端备份导出属业务数据，需同意
                        // 三期：假期台账、报销、薪资方案经同步写入云端，读取同样需同意（会员、积分不属于云同步数据）
                        "/v3/leave/**", "/v3/reimbursements/**", "/v3/salary-scenarios/**")
                .excludePathPatterns("/v1/sync/consent", "/v1/sync/data");
    }
}
