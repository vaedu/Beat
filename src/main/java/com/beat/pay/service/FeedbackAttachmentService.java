package com.beat.pay.service;

import com.beat.pay.dto.feedback.AttachmentVO;
import org.springframework.web.multipart.MultipartFile;

public interface FeedbackAttachmentService {

    /** API-FBK-01（需求：EXP-009）：上传反馈截图 */
    AttachmentVO upload(Long userId, String feedbackId, MultipartFile file);
}
