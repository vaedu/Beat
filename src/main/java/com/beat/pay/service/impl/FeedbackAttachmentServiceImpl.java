package com.beat.pay.service.impl;

import com.beat.pay.common.BizException;
import com.beat.pay.common.EmptyFileException;
import com.beat.pay.common.EmptyFileNameException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.dto.feedback.AttachmentVO;
import com.beat.pay.entity.SysUser;
import com.beat.pay.mapper.SysUserMapper;
import com.beat.pay.service.FeedbackAttachmentService;
import com.beat.pay.util.HuaweiOBSOperator;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

@Service
@AllArgsConstructor
public class FeedbackAttachmentServiceImpl implements FeedbackAttachmentService {
	private final HuaweiOBSOperator obsOperator;
	private final SysUserMapper userMapper;

	@Override
	public AttachmentVO upload(Long userId, String feedbackId, MultipartFile file) {
		// 1. 查出上传者，昵称会拼进对象存储的路径
		SysUser user = userMapper.selectById(userId);
		// 2. 校验文件名非空
		String filename = file.getOriginalFilename();
		if (filename == null) throw new EmptyFileNameException(ErrorCode.ATTACHMENT_INVALID, "附件名不能为空");
		// 3. 按最后一个点切出后缀，没有点说明没有后缀
		String[] split = filename.split("\\.");
		if (split.length < 2) throw new EmptyFileException(ErrorCode.ATTACHMENT_INVALID, "附件不能没有后缀");
		String suffix = split[split.length - 1];
		// 4. 只放行图片格式，避免上传任意文件
		if (!suffix.matches("png|jpg|jpeg"))
			throw new EmptyFileException(ErrorCode.ATTACHMENT_INVALID, "仅支持png、jpg和jpeg三种格式的附件");
		String url;
		try {
			// 5. 读取文件字节并上传到 OBS，返回访问地址
			url = obsOperator.upload(file.getBytes(), filename, user.getNickname(), userId, feedbackId);
		} catch (IOException e) {
			throw new BizException(ErrorCode.INTERNAL_ERROR, "上传附件失败，请稍后再试");
		}
		// 6. 组装返回给客户端的附件信息
		AttachmentVO vo = new AttachmentVO();
		vo.setFeedbackId(feedbackId);
		vo.setUrl(url);
		return vo;
	}
}
