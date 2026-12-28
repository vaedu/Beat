package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.LocalDate;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("beat_points_account")
public class BeatPointsAccount extends BaseEntity {
    @TableId(type = IdType.INPUT)
    private Long userId;
    private Long balance;
    private Long frozen;
    private Integer cycleDay;
    private LocalDate lastCheckinDate;
}
