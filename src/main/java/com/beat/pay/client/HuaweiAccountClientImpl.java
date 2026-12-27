package com.beat.pay.client;

import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.HuaweiProperties;
import com.beat.pay.dto.auth.HuaweiTokenResponse;
import com.beat.pay.dto.auth.HuaweiUserInfoResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.HttpStatusCodeException;

import java.util.Arrays;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class HuaweiAccountClientImpl implements HuaweiAccountClient {
	private final RestClient restClient;
	private final HuaweiProperties props;

	@Override
	public HuaweiIdentity exchangeAuthCode(String authorizationCode) {
		try {
			// 1) 用 clientId/clientSecret + 授权码换取 Access Token
			HttpHeaders tokenHeaders = new HttpHeaders();
			tokenHeaders.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
			MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
			params.add("client_id", props.getClientId());
			params.add("client_secret", props.getClientSecret());
			params.add("grant_type", "authorization_code");
			params.add("code", authorizationCode);
			ResponseEntity<HuaweiTokenResponse> response = restClient.post()
					.uri(props.getTokenUrl())
					.contentType(MediaType.APPLICATION_FORM_URLENCODED)
					.body(params)
					.retrieve()
					.toEntity(HuaweiTokenResponse.class);
			HuaweiTokenResponse body = response.getBody();
			if (!response.getStatusCode().is2xxSuccessful() || body == null
					|| body.getError() != null || body.getAccessToken() == null) {
				// 只打印字段名，不打印字段值（值里可能有 Token）
				log.warn("华为换取令牌失败 status={} 响应字段={}", response.getStatusCode(),
						body == null ? null : List.of(body.getAccessToken(), body.getError(), body.getExpiresIn()));
				throw new BizException(ErrorCode.HUAWEI_AUTH_FAILED);
			}
			String accessToken = body.getAccessToken();
			// 2) 用 Access Token 换取用户信息
			// 再加一个 "Authorization: Basic <令牌>" 请求头既不规范，也可能让华为拒绝请求
			MultiValueMap<String, String> infoParams = new LinkedMultiValueMap<>();
			infoParams.add("access_token", accessToken);
			infoParams.add("getNickName", "1");        // 获取昵称
			infoParams.add("headPictureURL", "1");     // 获取头像
			log.info("华为换取用户信息参数{}",infoParams);
			ResponseEntity<HuaweiUserInfoResponse> infoResponse = restClient.post()
					.uri(props.getUserInfoUrl())
					.contentType(MediaType.APPLICATION_FORM_URLENCODED)
					.body(infoParams)
					.retrieve()
					.toEntity(HuaweiUserInfoResponse.class);
			HuaweiUserInfoResponse infoBody = infoResponse.getBody();
			if (!infoResponse.getStatusCode().is2xxSuccessful() || infoBody == null
					|| infoBody.getError() != null) {
				log.warn("华为取用户信息失败 status={} 响应字段={}", infoResponse.getStatusCode(),
						infoBody == null ? null : Arrays.asList(infoBody.getUnseName(), infoBody.getError(),
								infoBody.getHeadPictureUrl(), infoBody.getUnionId(), infoBody.getOpenId()));
				throw new BizException(ErrorCode.HUAWEI_AUTH_FAILED);
			}
			List<String> list = Arrays.asList(
					infoBody.getUnseName(),
					infoBody.getHeadPictureUrl(),
					infoBody.getUnionId(),
					infoBody.getOpenId()
			);
			// 昵称、头像可能没有（没授权 profile 时），取不到就是 null，不能直接 .toString()
			String unionId = infoBody.getUnionId();
			String openId = infoBody.getUnionId();
			if (unionId == null) {
				log.warn("华为用户信息中没有 unionID，响应字段: {}", list);
				throw new BizException(ErrorCode.HUAWEI_AUTH_FAILED);
			}
			String unseName = infoBody.getUnseName();
			String headPictureUrl = infoBody.getHeadPictureUrl();
			log.info("华为用户信息返回 displayName={}, headPictureURL={}", unseName, headPictureUrl);
			return new HuaweiIdentity(unionId, openId, unseName, headPictureUrl);

		} catch (BizException e) {
			throw e;
		} catch (HttpStatusCodeException e) {
			// RestTemplate 遇到 4xx/5xx 会直接抛这个异常；华为的错误响应体是错误码和描述，不含令牌
			log.warn("华为接口返回错误 status={} body={}", e.getStatusCode(), e.getResponseBodyAsString());
			throw new BizException(ErrorCode.HUAWEI_AUTH_FAILED);
		} catch (Exception e) {
			// 超时、解析失败等：授权码已经作废，不重试，统一按授权失败处理
			log.warn("华为账号请求异常: {}", e.getClass().getSimpleName());
			throw new BizException(ErrorCode.HUAWEI_AUTH_FAILED);
		}
	}

}
