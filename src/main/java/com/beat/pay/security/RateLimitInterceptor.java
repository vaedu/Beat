package com.beat.pay.security;

import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.common.RedisKeys;
import com.beat.pay.config.BizProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Duration;

/**
 * 免登录公开接口（节假日、汇率表、汇率换算）按 IP 限流：Redis 固定窗口，每分钟一个窗口。
 * 超限返回 429 / 60001，并带 Retry-After（秒）。Redis 不可用时放行，不因限流影响公开接口可用性。
 * 生效范围见 WebMvcConfig。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final long WINDOW_SECONDS = 60;
    private static final int MAX_IP_LENGTH = 64;

    private final StringRedisTemplate redis;
    private final BizProperties biz;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        BizProperties.RateLimit conf = biz.getRateLimit();
        if (!conf.isEnabled()) {
            return true;
        }
        boolean exchange = request.getRequestURI().endsWith("/tools/exchange");
        String group = exchange ? "exchange" : "config";
        int limit = exchange ? conf.getExchangePerMinute() : conf.getConfigPerMinute();

        long nowSeconds = System.currentTimeMillis() / 1000;
        long bucket = nowSeconds / WINDOW_SECONDS;
        String key = RedisKeys.rateLimit(group, clientIp(request), bucket);

        long count;
        try {
            Long c = redis.opsForValue().increment(key);
            count = c == null ? 0 : c;
            if (count == 1) {
                // 多留几秒，避免窗口边界处键提前消失
                redis.expire(key, Duration.ofSeconds(WINDOW_SECONDS + 5));
            }
        } catch (RuntimeException e) {
            log.warn("限流计数失败，放行 key={}", key, e);
            return true;
        }

        if (count > limit) {
            long retryAfter = WINDOW_SECONDS - (nowSeconds % WINDOW_SECONDS);
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            throw new BizException(ErrorCode.RATE_LIMITED);
        }
        return true;
    }

    /**
     * 取真实客户端 IP：优先读 Nginx 设置的 X-Real-IP（proxy_set_header X-Real-IP $remote_addr;），
     * 否则用连接地址。仅当后端端口不对公网开放、只经 Nginx 访问时该请求头才可信。
     */
    private static String clientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Real-IP");
        if (ip == null || ip.isBlank() || ip.length() > MAX_IP_LENGTH) {
            ip = request.getRemoteAddr();
        }
        return ip.trim();
    }
}
