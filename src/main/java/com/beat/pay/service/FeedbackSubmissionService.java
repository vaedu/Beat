package com.beat.pay.service;

import com.beat.pay.dto.feedback.FeedbackSubmitRequest;
import com.beat.pay.dto.feedback.FeedbackSubmitVO;

public interface FeedbackSubmissionService {

    /** API-FBK-02：提交反馈并通过 SMTP 发送；userId 必须取自当前登录用户 */
    FeedbackSubmitVO submit(Long userId, FeedbackSubmitRequest request);
}
