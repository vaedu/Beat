package com.beat.pay.service.impl;

import com.beat.pay.dto.feedback.FeedbackSubmitRequest;
import com.beat.pay.dto.feedback.FeedbackSubmitVO;
import com.beat.pay.service.FeedbackSubmissionService;
import org.springframework.stereotype.Service;

@Service
public class FeedbackSubmissionServiceImpl implements FeedbackSubmissionService {

    @Override
    public FeedbackSubmitVO submit(Long userId, FeedbackSubmitRequest request) {
        // TODO API-FBK-02：检查 mailEnabled 与 SMTP 配置；读取用户信息及该用户 feedbackId 对应的附件；
        // 组装邮件正文和附件链接并发送；发送成功后返回 feedbackId 与 submittedAt。
        throw new UnsupportedOperationException("TODO: API-FBK-02 feedback SMTP submission");
    }
}
