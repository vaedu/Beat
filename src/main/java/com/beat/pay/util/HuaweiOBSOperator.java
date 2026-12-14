package com.beat.pay.util;

import com.beat.pay.common.EmptyFileException;
import com.beat.pay.common.EmptyFileNameException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.HuaweiOBSProperties;
import com.obs.services.ObsClient;
import com.obs.services.exception.ObsException;
import com.obs.services.model.PutObjectRequest;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * 华为云OBS文件上传工具类
 */
@Slf4j
@Component
@AllArgsConstructor
public class HuaweiOBSOperator {

	private HuaweiOBSProperties huaweiOBSProperties;

	/**
	 * 上传文件到华为OBS存储服务
	 *
	 * @param content 文件的字节数组
	 * @param originalFilename 文件的原始名称
	 * @return 返回文件在OBS中的访问URL
	 * @throws RuntimeException 如果上传过程中发生异常
	 */
	public String upload(byte[] content, String originalFilename) {

		// 参数验证
		if (content == null || content.length == 0) {
			throw new EmptyFileException(ErrorCode.ATTACHMENT_INVALID,"文件内容不能为空");
		}

		if (originalFilename == null || originalFilename.trim().isEmpty()) {
			throw new EmptyFileNameException(ErrorCode.ATTACHMENT_INVALID,"文件名不能为空");
		}
		String ak = huaweiOBSProperties.getAk();
		String sk = huaweiOBSProperties.getSk();
		String endpoint = huaweiOBSProperties.getEndpoint();
		String bucketName = huaweiOBSProperties.getBucketName();

		// 生成对象存储路径：按日期分组
		String dir = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy/MM"));

		// 生成不重复的文件名（UUID + 原始后缀）
		String newFileName = UUID.randomUUID() + originalFilename.substring(originalFilename.lastIndexOf("."));
		String objectKey = dir + "/" + newFileName;

		try {
			// 使用try-with-resources自动关闭OBS客户端连接
			try (ObsClient obsClient = new ObsClient(ak, sk, endpoint)) {
				// 构建上传请求
				PutObjectRequest request = new PutObjectRequest();
				request.setBucketName(bucketName);
				request.setObjectKey(objectKey);
				// 使用ByteArrayInputStream传递文件内容
				request.setInput(new ByteArrayInputStream(content));

				// 执行上传
				obsClient.putObject(request);

				log.info("文件上传成功 - bucketName: {}, objectKey: {}", bucketName, objectKey);
			}

			// 返回文件的访问URL
			return buildObjectUrl(objectKey);

		} catch (ObsException e) {
			log.error("OBS服务上传文件失败 - objectKey: {}, errorCode: {}, errorMessage: {}",
					objectKey, e.getErrorCode(), e.getErrorMessage(), e);
			throw new ObsException("文件上传失败，请稍后重试", e);
		} catch (Exception e) {
			log.error("上传文件时发生异常 - objectKey: {}", objectKey, e);
			throw new ObsException("文件处理失败，请稍后重试", e);
		}
	}

	/**
	 * 构建文件的完整访问URL
	 *
	 * @param objectKey 对象名称
	 * @return 完整的访问URL
	 */
	private String buildObjectUrl(String objectKey) {
		// 使用自定义域名（CNAME）返回URL
		return huaweiOBSProperties.getCustomDomain() + "/" + objectKey;
	}


}