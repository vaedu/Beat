package com.beat.pay.service.impl;

import com.beat.pay.config.BizProperties;
import com.beat.pay.dto.feedback.FeedbackSubmitRequest;
import com.beat.pay.dto.feedback.FeedbackSubmitVO;
import com.beat.pay.service.FeedbackSubmissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class FeedbackSubmissionServiceImpl implements FeedbackSubmissionService {
	private final JavaMailSender mailSender;
	private final BizProperties biz;

	@Override
	public FeedbackSubmitVO submit(Long userId, FeedbackSubmitRequest request) {
		// 1. 读取 SMTP 配置，配置中的收件人用逗号分隔
		BizProperties.Smtp smtp = biz.getFeedback().getSmtp();
		String[] toArr = smtp.getTo().split(",");
		SimpleMailMessage message = new SimpleMailMessage();
		// 2. 设置发件人和收件人
		message.setFrom(smtp.getFrom());
		message.setTo(toArr[0], toArr[1]);
		// 3. 用反馈类型拼出邮件标题
		String type = request.getType().getLabel();
		message.setSubject("[Beat计薪] 意见反馈 - " + type);
		// 4. 拼接邮件正文：类型、编号、内容
		String content = "[反馈类型]" + type + "\n" +
				"[反馈编号]" + request.getFeedbackId() + "\n" +
				"[反馈内容]\n" + request.getContent() + "\n";
		message.setText(content);
		// 5. 发送邮件
		mailSender.send(message);
		// 6. 返回反馈编号与提交时间
		return new FeedbackSubmitVO(request.getFeedbackId(), System.currentTimeMillis());
	}
}
