package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.FieldStrategy;

@Data
@TableName("beat_membership")
public class BeatMembership {
    @TableId(type = IdType.INPUT)
    private Long userId;
    private Boolean permanent;
    /** 允许更新为 NULL（永久或权益被撤销） */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long expiresAt;
    private Long updatedAt;
}
