package com.beat.pay.util;

import com.beat.pay.common.BizException;
import com.beat.pay.common.EmptyFileException;
import com.beat.pay.common.EmptyFileNameException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.HuaweiOBSProperties;
import com.obs.services.ObsClient;
import com.obs.services.exception.ObsException;
import com.obs.services.model.ObjectMetadata;
import com.obs.services.model.ObsObject;
import com.obs.services.model.PutObjectRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * 华为云OBS文件上传工具类
 */
@Slf4j
@Component
public class HuaweiOBSOperator implements DisposableBean {
	private final HuaweiOBSProperties props;
	private final ObsClient obsClient;     // 线程安全，全应用共用一个

	public HuaweiOBSOperator(HuaweiOBSProperties props) {
		this.props = props;
		this.obsClient = new ObsClient(props.getAk(), props.getSk(), props.getEndpoint());
	}

	@Override
	public void destroy() throws IOException {
		obsClient.close();
	}

	/** 随机文件名上传（反馈截图等用户文件） */
	public String upload(byte[] content, String originalFilename) {
		return uploadWithBaseName(content, originalFilename, UUID.randomUUID().toString());
	}

	/** 带业务标识上传反馈附件；用户名由业务层提供，反馈编号为空时省略。 */
	public String upload(byte[] content, String originalFilename, String username,
	                     Long userId, String feedbackId) {
		if (userId == null) {
			throw new IllegalArgumentException("userId 不能为空");
		}
		StringBuilder baseName = new StringBuilder()
				.append(safeFilenamePart(username, "unknown", 64))
				.append('-').append(userId);
		if (feedbackId != null && !feedbackId.isBlank()) {
			baseName.append('-').append(safeFilenamePart(feedbackId, "feedback", 64));
		}
		// 同一反馈可能上传多个同扩展名附件，追加随机串避免 OBS 覆盖已有对象。
		baseName.append('-').append(UUID.randomUUID());
		return uploadWithBaseName(content, originalFilename, baseName.toString());
	}

	private String uploadWithBaseName(byte[] content, String originalFilename, String baseName) {
		requireContent(content);
		if (originalFilename == null || originalFilename.isBlank()) {
			throw new EmptyFileNameException(ErrorCode.ATTACHMENT_INVALID, "文件名不能为空");
		}
		int dot = originalFilename.lastIndexOf('.');
		if (dot < 0 || dot == originalFilename.length() - 1) {
			throw new EmptyFileNameException(ErrorCode.ATTACHMENT_INVALID, "文件名缺少扩展名");
		}
		String ext = originalFilename.substring(dot).toLowerCase(Locale.ROOT);
		String objectKey = "feedback/" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy/MM"))
				+ "/" + baseName + ext;
		put(objectKey, content, null);
		return buildObjectUrl(objectKey);
	}

	private static String safeFilenamePart(String value, String fallback, int maxLength) {
		if (value == null || value.isBlank()) return fallback;
		String safe = value.trim()
				.replaceAll("[^\\p{L}\\p{N}_-]", "_")
				.replaceAll("_+", "_")
				.replaceAll("^[-_]+|[-_]+$", "");
		if (safe.isBlank()) return fallback;
		return safe.substring(0, Math.min(safe.length(), maxLength));
	}

	/** 固定 key 上传（覆盖写），用于节假日这类需要稳定地址的公开数据 */
	public String putObject(String objectKey, byte[] content, String contentType) {
		requireContent(content);
		put(objectKey, content, contentType);
		return buildObjectUrl(objectKey);
	}

	/** 读取对象内容；对象不存在返回 empty */
	public Optional<byte[]> getObject(String objectKey) {
		try {
			ObsObject obj = obsClient.getObject(props.getBucketName(), objectKey);
			try (InputStream in = obj.getObjectContent()) {
				return Optional.of(in.readAllBytes());
			}
		} catch (ObsException e) {
			if (e.getResponseCode() == 404) return Optional.empty();
			log.error("OBS 读取失败 objectKey={} errorCode={}", objectKey, e.getErrorCode(), e);
			throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
		} catch (IOException e) {
			log.error("OBS 读取失败 objectKey={}", objectKey, e);
			throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);
		}
	}

	private void put(String objectKey, byte[] content, String contentType) {
		PutObjectRequest request = new PutObjectRequest(
				props.getBucketName(), objectKey, new ByteArrayInputStream(content));
		if (contentType != null) {
			ObjectMetadata meta = new ObjectMetadata();
			meta.setContentType(contentType);
			request.setMetadata(meta);
		}
		try {
			obsClient.putObject(request);
			log.info("OBS 上传成功 objectKey={}", objectKey);
		} catch (ObsException e) {
			log.error("OBS 上传失败 objectKey={} errorCode={} errorMessage={}",
					objectKey, e.getErrorCode(), e.getErrorMessage(), e);
			throw new BizException(ErrorCode.SERVICE_UNAVAILABLE);   // 不把桶名、地址暴露给客户端
		}
	}

	private static void requireContent(byte[] content) {
		if (content == null || content.length == 0) {
			throw new EmptyFileException(ErrorCode.ATTACHMENT_INVALID, "文件内容不能为空");
		}
	}

	private String buildObjectUrl(String objectKey) {
		return props.getCustomDomain() + "/" + objectKey;
	}


}
