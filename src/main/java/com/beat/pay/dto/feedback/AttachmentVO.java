package com.beat.pay.dto.feedback;

import lombok.Data;

/** API-FBK-01 响应 data（对应接口文档 Schema Attachment） */
@Data
public class AttachmentVO {
    private String attachmentId;
    private Long size;
    private Long expiresAt;
}
