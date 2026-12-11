package com.beat.pay.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import lombok.Data;

/** beat_holiday（二批，CFG-003） */
@Data
@TableName("beat_holiday")
public class BeatHoliday {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Integer year;
    private LocalDate holidayDate;
    /** HOLIDAY / MAKEUP_WORKDAY */
    private String type;
    private String name;
    private String dataVersion;
    @TableField(fill = FieldFill.INSERT)
    private Long createdAt;
}
