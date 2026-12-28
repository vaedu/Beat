package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("beat_user_skin")
public class BeatUserSkin extends CreatedOnlyEntity {
    private Long userId;
    private String skinCode;
    private Long redemptionId;
}
