package com.beat.pay.dto.feedback;

import com.beat.pay.enums.FeedbackType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** API-FBK-02 提交反馈请求；feedbackId 由客户端生成并与附件上传时使用的编号一致 */
@Data
public class FeedbackSubmitRequest {

    @NotBlank
    @Size(max = 64)
    private String feedbackId;

    @NotNull
    private FeedbackType type;

    @NotBlank
    @Size(max = 5000)
    private String content;
}
