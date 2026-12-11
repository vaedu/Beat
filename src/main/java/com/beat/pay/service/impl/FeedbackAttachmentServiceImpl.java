package com.beat.pay.service.impl;

import com.beat.pay.dto.feedback.AttachmentVO;
import com.beat.pay.service.FeedbackAttachmentService;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class FeedbackAttachmentServiceImpl implements FeedbackAttachmentService {

    @Override
    public AttachmentVO upload(Long userId, String feedbackId, MultipartFile file) {
        // TODO: API-FBK-01（需求：EXP-009）
        throw new UnsupportedOperationException("TODO: API-FBK-01");
    }
}
