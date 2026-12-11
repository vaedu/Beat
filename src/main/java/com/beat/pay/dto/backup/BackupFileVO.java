package com.beat.pay.dto.backup;

import com.beat.pay.dto.record.GoalDTO;
import com.beat.pay.dto.record.NotificationDTO;
import com.beat.pay.dto.record.PayrollDTO;
import com.beat.pay.dto.record.ScheduleDTO;
import com.beat.pay.dto.record.SettingsDTO;
import com.beat.pay.dto.record.WorkRecordDTO;
import java.util.List;
import lombok.Data;

/** API-BAK-01 响应 data（对应接口文档 Schema BackupFile，结构对齐本地 JSON 备份） */
@Data
public class BackupFileVO {
    private Integer schemaVersion;
    private Long exportedAt;
    private SettingsDTO settings;
    private List<WorkRecordDTO> workRecords;
    private List<GoalDTO> goals;
    private List<ScheduleDTO> schedules;
    private List<PayrollDTO> payrolls;
    private List<NotificationDTO> notifications;
}
