package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** beat_feedback_attachment（二批，EXP-009）；所有查询必须带 user_id */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("beat_feedback_attachment")
public class BeatFeedbackAttachment extends CreatedOnlyEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private String feedbackId;
    private String storageKey;
    private String contentType;
    private Integer sizeBytes;
    private String sha256;
}
