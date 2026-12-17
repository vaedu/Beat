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
		BizProperties.Smtp smtp = biz.getFeedback().getSmtp();
		String[] toArr = smtp.getTo().split(",");
		SimpleMailMessage message = new SimpleMailMessage();
		message.setFrom(smtp.getFrom());
		message.setTo(toArr[0], toArr[1]);
		String type = request.getType().getLabel();
		message.setSubject("[Beat计薪] 意见反馈 - " + type);
		String content = "[反馈类型]" + type + "\n" +
				"[反馈编号]" + request.getFeedbackId() + "\n" +
				"[反馈内容]\n" + request.getContent() + "\n";
		message.setText(content);
		mailSender.send(message);
		return new FeedbackSubmitVO(request.getFeedbackId(), System.currentTimeMillis());
	}
}
