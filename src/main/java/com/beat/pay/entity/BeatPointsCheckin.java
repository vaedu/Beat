package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.IdType;
import java.time.LocalDate;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("beat_points_checkin")
public class BeatPointsCheckin extends CreatedOnlyEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private LocalDate checkinDate;
    private LocalDate clientDate;
    private Integer cycleDay;
    private Boolean vipAtCheckin;
    private Integer dailyPoints;
    private Integer milestonePoints;
    private Integer totalPoints;
}
