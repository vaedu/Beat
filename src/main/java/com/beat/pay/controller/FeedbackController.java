package com.beat.pay.controller;

import com.beat.pay.common.Result;
import com.beat.pay.dto.feedback.AttachmentVO;
import com.beat.pay.security.UserContext;
import com.beat.pay.service.FeedbackAttachmentService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/v2")
@RequiredArgsConstructor
public class FeedbackController {

    private final FeedbackAttachmentService attachmentService;

    /** API-FBK-01（需求：EXP-009）；multipart 上传，限制类型与大小；需先更新隐私声明再上线 */
    @ResponseStatus(HttpStatus.CREATED)
    @PostMapping(value = "/feedback/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<AttachmentVO> upload(@RequestParam(required = false) String feedbackId,
                                       @RequestParam("file") MultipartFile file) {
        return Result.ok(attachmentService.upload(UserContext.userId(), feedbackId, file));
    }
}
