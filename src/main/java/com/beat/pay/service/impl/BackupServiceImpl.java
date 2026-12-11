package com.beat.pay.service.impl;

import com.beat.pay.dto.backup.BackupFileVO;
import com.beat.pay.service.BackupService;
import org.springframework.stereotype.Service;

@Service
public class BackupServiceImpl implements BackupService {

    @Override
    public BackupFileVO exportAll(Long userId) {
        // TODO: API-BAK-01（需求：EXP-001 云端扩展）
        throw new UnsupportedOperationException("TODO: API-BAK-01");
    }
}
