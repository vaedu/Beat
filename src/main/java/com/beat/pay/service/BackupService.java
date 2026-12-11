package com.beat.pay.service;

import com.beat.pay.dto.backup.BackupFileVO;

public interface BackupService {

    /** API-BAK-01（需求：EXP-001 云端扩展）：导出当前用户全部云端业务数据（deleted=0），结构对齐 App 的 JSON 备份 */
    BackupFileVO exportAll(Long userId);
}
