package com.beat.pay.controller;

import com.beat.pay.common.Result;
import com.beat.pay.dto.backup.BackupFileVO;
import com.beat.pay.security.UserContext;
import com.beat.pay.service.BackupService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v2")
@RequiredArgsConstructor
public class BackupController {

    private final BackupService backupService;

    /** API-BAK-01（需求：EXP-001 云端扩展） */
    @GetMapping("/backup/export")
    public Result<BackupFileVO> export() {
        return Result.ok(backupService.exportAll(UserContext.userId()));
    }
}
