package com.beat.pay.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Huawei IAP client settings. Credential loading is intentionally left for implementation. */
@Data
@ConfigurationProperties(prefix = "beat.huawei.iap")
public class HuaweiIapProperties {
    private String appId;
    private String serverBaseUrl;
    private int timeoutMillis = 3000;
    private String jwtPriKeyPath;
    private String kid;
    private String issId;
}
