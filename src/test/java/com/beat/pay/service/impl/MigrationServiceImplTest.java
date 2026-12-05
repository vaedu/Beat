package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.dto.migration.MigrationCommitRequest;
import com.beat.pay.dto.migration.MigrationCommitResult;
import com.beat.pay.dto.migration.Totals;
import com.beat.pay.entity.BeatMigrationTask;
import com.beat.pay.entity.SysUser;
import com.beat.pay.enums.MigrationStatus;
import com.beat.pay.enums.ReceiptType;
import com.beat.pay.mapper.BeatGoalMapper;
import com.beat.pay.mapper.BeatMigrationTaskMapper;
import com.beat.pay.mapper.BeatNotificationMapper;
import com.beat.pay.mapper.BeatPayrollMapper;
import com.beat.pay.mapper.BeatScheduleMapper;
import com.beat.pay.mapper.BeatUserSettingsMapper;
import com.beat.pay.mapper.BeatWorkRecordMapper;
import com.beat.pay.mapper.SysUserMapper;
import com.beat.pay.model.EntityCounts;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.util.IdempotencyHelper;
import com.beat.pay.validator.SyncPayloadValidator;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MigrationServiceImplTest {

    private static final Long USER_ID = 1001L;
    private static final String MIGRATION_ID = "mig-001";
    private static final String IDEM_KEY = "idem-001";

    @Mock private BeatMigrationTaskMapper migrationTaskMapper;
    @Mock private SyncPayloadValidator payloadValidator;
    @Mock private SysUserMapper userMapper;
    @Mock private IdempotencyHelper idempotencyHelper;
    @Mock private BizProperties bizProps;
    @Mock private SyncWriteSupport syncWriteSupport;
    @Mock private BeatGoalMapper goalMapper;
    @Mock private BeatScheduleMapper scheduleMapper;
    @Mock private BeatWorkRecordMapper recordMapper;
    @Mock private BeatUserSettingsMapper settingsMapper;
    @Mock private BeatNotificationMapper notificationMapper;
    @Mock private BeatPayrollMapper payrollMapper;

    @InjectMocks
    private MigrationServiceImpl migrationService;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, BeatMigrationTask.class);
        TableInfoHelper.initTableInfo(assistant, SysUser.class);
    }

    @BeforeEach
    void stubIdempotencyPassThrough() {
        lenient().when(idempotencyHelper.execute(
                        eq(USER_ID), eq(ReceiptType.REQUEST), any(), any(), eq(MigrationCommitResult.class), any()))
                .thenAnswer(invocation -> {
                    Supplier<MigrationCommitResult> action = invocation.getArgument(5);
                    return action.get();
                });
    }

    @Test
    void commitSucceedsWhenAllSevenCountsAndTotalsMatch() {
        BeatMigrationTask uploading = baseTask(MigrationStatus.UPLOADING, counts(1, 10, 15, 2, 5, 3, 4), 120_000L, 50_000L);
        BeatMigrationTask completed = baseTask(MigrationStatus.COMPLETED, counts(1, 10, 15, 2, 5, 3, 4), 120_000L, 50_000L);
        when(migrationTaskMapper.selectOne(any())).thenReturn(uploading, completed);
        when(migrationTaskMapper.update(any(BeatMigrationTask.class), any())).thenReturn(1);
        EntityCounts serverCounts = counts(1, 12, 18, 2, 5, 3, 4);
        when(syncWriteSupport.countEntities(USER_ID)).thenReturn(serverCounts);
        when(syncWriteSupport.maxCursor(USER_ID)).thenReturn("99");

        MigrationCommitRequest req = commitReq(counts(1, 10, 15, 2, 5, 3, 4), 120_000L, 50_000L);
        MigrationCommitResult res = migrationService.commit(USER_ID, IDEM_KEY, MIGRATION_ID, req);

        assertEquals(MigrationStatus.COMPLETED, res.getStatus());
        assertNotNull(res.getTask());
        assertEquals(MigrationStatus.COMPLETED, res.getTask().getStatus());
        assertEquals(serverCounts, res.getServerCounts());
        assertEquals("99", res.getSyncCursor());
        assertNotNull(res.getMismatches());
        assertTrue(res.getMismatches().isEmpty());

        ArgumentCaptor<BeatMigrationTask> captor = ArgumentCaptor.forClass(BeatMigrationTask.class);
        verify(migrationTaskMapper).update(captor.capture(), any());
        assertEquals(MigrationStatus.COMPLETED, captor.getValue().getStatus());
        assertNull(captor.getValue().getFailureReason());
    }

    @Test
    void commitReplaysCompletedEvenIfExpired() {
        BeatMigrationTask completed = baseTask(MigrationStatus.COMPLETED, counts(0, 0, 0, 0, 0, 0, 0), 0L, 0L);
        completed.setExpiresAt(System.currentTimeMillis() - 10_000L);
        when(migrationTaskMapper.selectOne(any())).thenReturn(completed);
        when(syncWriteSupport.countEntities(USER_ID)).thenReturn(counts(0, 0, 0, 0, 0, 0, 0));
        when(syncWriteSupport.maxCursor(USER_ID)).thenReturn("0");

        MigrationCommitRequest req = commitReq(counts(9, 9, 9, 9, 9, 9, 9), 999L, 999L);
        MigrationCommitResult res = migrationService.commit(USER_ID, "new-idem-key", MIGRATION_ID, req);

        assertEquals(MigrationStatus.COMPLETED, res.getStatus());
        assertEquals("0", res.getSyncCursor());
        assertNotNull(res.getMismatches());
        assertTrue(res.getMismatches().isEmpty());
        verify(migrationTaskMapper, never()).update(any(), any());
    }

    @Test
    void commitThrowsNotFoundWhenMissingOrExpired() {
        when(migrationTaskMapper.selectOne(any())).thenReturn(null);
        MigrationCommitRequest req = commitReq(counts(0, 0, 0, 0, 0, 0, 0), null, null);
        BizException exMissing = assertThrows(BizException.class,
                () -> migrationService.commit(USER_ID, IDEM_KEY, MIGRATION_ID, req));
        assertEquals(ErrorCode.MIGRATION_NOT_FOUND, exMissing.getErrorCode());

        BeatMigrationTask expired = baseTask(MigrationStatus.UPLOADING, counts(0, 0, 0, 0, 0, 0, 0), 0L, 0L);
        expired.setExpiresAt(System.currentTimeMillis() - 1L);
        when(migrationTaskMapper.selectOne(any())).thenReturn(expired);
        BizException exExpired = assertThrows(BizException.class,
                () -> migrationService.commit(USER_ID, IDEM_KEY, MIGRATION_ID, req));
        assertEquals(ErrorCode.MIGRATION_NOT_FOUND, exExpired.getErrorCode());
    }

    @Test
    void commitThrowsStateInvalidWhenAlreadyFailed() {
        BeatMigrationTask failed = baseTask(MigrationStatus.FAILED, counts(0, 0, 0, 0, 0, 0, 0), 0L, 0L);
        when(migrationTaskMapper.selectOne(any())).thenReturn(failed);
        MigrationCommitRequest req = commitReq(counts(0, 0, 0, 0, 0, 0, 0), null, null);

        BizException ex = assertThrows(BizException.class,
                () -> migrationService.commit(USER_ID, IDEM_KEY, MIGRATION_ID, req));
        assertEquals(ErrorCode.MIGRATION_STATE_INVALID, ex.getErrorCode());
        verify(migrationTaskMapper, never()).update(any(), any());
    }

    @Test
    void commitMarksFailedWithoutThrowingWhenAnyOfSevenCountsMismatches() {
        BeatMigrationTask uploading = baseTask(MigrationStatus.UPLOADING, counts(0, 0, 0, 0, 0, 0, 0), 0L, 0L);
        BeatMigrationTask failed = baseTask(MigrationStatus.FAILED, counts(0, 0, 0, 0, 0, 0, 0), 0L, 0L);
        when(migrationTaskMapper.selectOne(any())).thenReturn(uploading, failed);
        when(migrationTaskMapper.update(any(BeatMigrationTask.class), any())).thenReturn(1);

        MigrationCommitRequest req = commitReq(counts(1, 2, 3, 4, 5, 6, 7), null, null);
        MigrationCommitResult res = migrationService.commit(USER_ID, IDEM_KEY, MIGRATION_ID, req);

        assertEquals(MigrationStatus.FAILED, res.getStatus());
        assertNull(res.getServerCounts());
        assertNull(res.getSyncCursor());
        assertNotNull(res.getTask());
        List<String> mismatches = res.getMismatches();
        assertEquals(7, mismatches.size());
        assertTrue(mismatches.get(0).contains("设置"));
        assertTrue(mismatches.get(1).contains("工时记录"));
        assertTrue(mismatches.get(2).contains("分段"));
        assertTrue(mismatches.get(3).contains("目标"));
        assertTrue(mismatches.get(4).contains("排班"));
        assertTrue(mismatches.get(5).contains("台账"));
        assertTrue(mismatches.get(6).contains("通知"));

        ArgumentCaptor<BeatMigrationTask> captor = ArgumentCaptor.forClass(BeatMigrationTask.class);
        verify(migrationTaskMapper).update(captor.capture(), any());
        assertEquals(MigrationStatus.FAILED, captor.getValue().getStatus());
        assertTrue(captor.getValue().getFailureReason().contains("设置"));
        assertTrue(captor.getValue().getFailureReason().contains("通知"));
    }

    @Test
    void commitMarksFailedWhenTotalsMismatchAndSkipsNullTotalFields() {
        BeatMigrationTask uploading = baseTask(MigrationStatus.CREATED, counts(0, 1, 1, 0, 0, 0, 0), 1000L, 200L);
        BeatMigrationTask failed = baseTask(MigrationStatus.FAILED, counts(0, 1, 1, 0, 0, 0, 0), 1000L, 200L);
        when(migrationTaskMapper.selectOne(any())).thenReturn(uploading, failed);
        when(migrationTaskMapper.update(any(BeatMigrationTask.class), any())).thenReturn(1);

        // totalDurationMs is null (skipped), totalEarnCents mismatches
        MigrationCommitRequest req = commitReq(counts(0, 1, 1, 0, 0, 0, 0), null, 300L);
        MigrationCommitResult res = migrationService.commit(USER_ID, IDEM_KEY, MIGRATION_ID, req);

        assertEquals(MigrationStatus.FAILED, res.getStatus());
        assertEquals(1, res.getMismatches().size());
        assertTrue(res.getMismatches().get(0).contains("总金额"));
        assertNull(res.getServerCounts());
        assertNull(res.getSyncCursor());
    }

    @Test
    void commitTruncatesFailureReasonTo500Chars() {
        // Large expected values ensure joined mismatches can be verified <= 500 chars if ever long
        BeatMigrationTask uploading = baseTask(MigrationStatus.UPLOADING, counts(0, 0, 0, 0, 0, 0, 0), 0L, 0L);
        BeatMigrationTask failed = baseTask(MigrationStatus.FAILED, counts(0, 0, 0, 0, 0, 0, 0), 0L, 0L);
        when(migrationTaskMapper.selectOne(any())).thenReturn(uploading, failed);
        when(migrationTaskMapper.update(any(BeatMigrationTask.class), any())).thenReturn(1);

        MigrationCommitRequest req = commitReq(
                counts(10000, 10000, 10000, 10000, 10000, 10000, 10000),
                1234567890123456789L, 987654321098765432L);
        migrationService.commit(USER_ID, IDEM_KEY, MIGRATION_ID, req);

        ArgumentCaptor<BeatMigrationTask> captor = ArgumentCaptor.forClass(BeatMigrationTask.class);
        verify(migrationTaskMapper).update(captor.capture(), any());
        assertTrue(captor.getValue().getFailureReason().length() <= 500);
    }

    private static BeatMigrationTask baseTask(MigrationStatus status, EntityCounts received,
                                              Long totalDurationMs, Long totalEarnCents) {
        BeatMigrationTask t = new BeatMigrationTask();
        t.setMigrationId(MIGRATION_ID);
        t.setUserId(USER_ID);
        t.setStatus(status);
        t.setReceivedCounts(received);
        t.setTotalDurationMs(totalDurationMs);
        t.setTotalEarnCents(totalEarnCents);
        t.setExpiresAt(System.currentTimeMillis() + 60_000L);
        return t;
    }

    private static EntityCounts counts(int settings, int workRecords, int segments, int goals,
                                       int schedules, int payrolls, int notifications) {
        EntityCounts c = new EntityCounts();
        c.setSettings(settings);
        c.setWorkRecords(workRecords);
        c.setSegments(segments);
        c.setGoals(goals);
        c.setSchedules(schedules);
        c.setPayrolls(payrolls);
        c.setNotifications(notifications);
        return c;
    }

    private static MigrationCommitRequest commitReq(EntityCounts expected, Long durationMs, Long earnCents) {
        MigrationCommitRequest req = new MigrationCommitRequest();
        req.setExpectedCounts(expected);
        if (durationMs != null || earnCents != null) {
            Totals totals = new Totals();
            totals.setTotalDurationMs(durationMs);
            totals.setTotalEarnCents(earnCents);
            req.setTotals(totals);
        }
        return req;
    }
}
