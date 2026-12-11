package com.beat.pay.dto.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class HuaweiUserInfoResponse {
	@JsonProperty("displayName")
	private String unseName;
	@JsonProperty("displayNameFlag")
	private Integer flag;
	@JsonProperty("headPictureURL")
	private String headPictureUrl;
	@JsonProperty("openID")
	private String openId;
	@JsonProperty("unionID")
	private String unionId;
	private String error;
}
