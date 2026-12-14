package com.beat.pay.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "huawei.obs")

public class HuaweiOBSProperties {
	/**
	 * 云服务配置信息
	 */
	private String endpoint;
	private String bucketName;
	private String customDomain;
	private String ak;
	private String sk;
}
