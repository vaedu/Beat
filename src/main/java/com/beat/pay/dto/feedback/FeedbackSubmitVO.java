package com.beat.pay.dto.feedback;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/** API-FBK-02 提交反馈响应 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FeedbackSubmitVO {
    private String feedbackId;
    private Instant submittedAt;
}
