package com.beat.pay.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.dto.record.WorkRecordDTO;
import com.beat.pay.dto.record.WorkSegmentDTO;
import com.beat.pay.dto.timer.TimerActionRequest;
import com.beat.pay.dto.timer.TimerConflictData;
import com.beat.pay.dto.timer.TimerSessionVO;
import com.beat.pay.dto.timer.TimerStartRequest;
import com.beat.pay.dto.timer.TimerStopRequest;
import com.beat.pay.dto.timer.TimerStopResult;
import com.beat.pay.entity.BeatTimerSession;
import com.beat.pay.entity.BeatWorkRecord;
import com.beat.pay.entity.BeatWorkSegment;
import com.beat.pay.entity.SysUserDevice;
import com.beat.pay.enums.PayMode;
import com.beat.pay.enums.ReceiptType;
import com.beat.pay.enums.TimerStatus;
import com.beat.pay.mapper.BeatTimerSessionMapper;
import com.beat.pay.mapper.BeatWorkRecordMapper;
import com.beat.pay.mapper.BeatWorkSegmentMapper;
import com.beat.pay.model.PayRule;
import com.beat.pay.model.TimerSegmentData;
import com.beat.pay.service.support.SyncWriteSupport;
import com.beat.pay.util.IdempotencyHelper;
import com.beat.pay.validator.SyncPayloadValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UT-02（checkRecordMatchesSession 容差边界）+ UT-04（计时状态机 操作 × 状态矩阵），
 * 覆盖测试用例表 TMR-02/05/06/08/11/12/13/14/17/18/20/24/25/26/27/36/37/39/44。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TimerServiceImplTest {

    private static final Long USER_ID = 1001L;
    private static final String SESSION_ID = "session-0001";
    private static final String IDEM_KEY = "idem-0001";
    private static final String DEVICE_A = "device-A";
    private static final String DEVICE_B = "device-B";
    private static final long MIN = 60_000L;

    @Mock private BeatTimerSessionMapper timerSessionMapper;
    @Mock private IdempotencyHelper idempotencyHelper;
    @Mock private SyncWriteSupport syncWriteSupport;
    @Mock private SyncPayloadValidator payloadValidator;
    @Mock private BeatWorkRecordMapper recordMapper;
    @Mock private BeatWorkSegmentMapper segmentMapper;

    private TimerServiceImpl service;
    private final long now = System.currentTimeMillis();

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, BeatTimerSession.class);
        TableInfoHelper.initTableInfo(assistant, BeatWorkRecord.class);
        TableInfoHelper.initTableInfo(assistant, BeatWorkSegment.class);
    }

    @BeforeEach
    void setUp() {
        service = new TimerServiceImpl(timerSessionMapper, idempotencyHelper, new BizProperties(),
                syncWriteSupport, payloadValidator, recordMapper, segmentMapper,
                new ObjectMapper().registerModule(new JavaTimeModule()));

        SysUserDevice device = new SysUserDevice();
        device.setId(1L);
        device.setUserId(USER_ID);
        device.setDeviceId(DEVICE_A);
        device.setDeviceName("测试设备");
        lenient().when(syncWriteSupport.chkDevice(any(), any())).thenReturn(device);
        lenient().when(idempotencyHelper.execute(eq(USER_ID), eq(ReceiptType.REQUEST), any(), any(),
                eq(TimerSessionVO.class), any())).thenAnswer(inv -> {
            Supplier<TimerSessionVO> action = inv.getArgument(5);
            return action.get();
        });
        lenient().when(idempotencyHelper.execute(eq(USER_ID), eq(ReceiptType.REQUEST), any(), any(),
                eq(TimerStopResult.class), any())).thenAnswer(inv -> {
            Supplier<TimerStopResult> action = inv.getArgument(5);
            return action.get();
        });
    }

    // ------------------------------------------------------------------
    // UT-04：状态机矩阵
    // ------------------------------------------------------------------

    @Test
    void tmr02_startCreatesRunningSessionWithOneOpenSegment() {
        when(timerSessionMapper.selectOne(any())).thenReturn(null, runningSession());
        when(timerSessionMapper.selectCount(any())).thenReturn(0L);
        when(timerSessionMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(timerSessionMapper.insert(any(BeatTimerSession.class))).thenReturn(1);

        TimerSessionVO vo = service.start(USER_ID, IDEM_KEY, startRequest());

        assertNotNull(vo);
        assertEquals(TimerStatus.RUNNING, vo.getStatus());
        assertEquals(1, vo.getSegments().size());
        assertEquals(Integer.valueOf(1), vo.getVersion());

        ArgumentCaptor<BeatTimerSession> captor = ArgumentCaptor.forClass(BeatTimerSession.class);
        verify(timerSessionMapper).insert(captor.capture());
        assertEquals(TimerStatus.RUNNING, captor.getValue().getStatus());
        assertEquals(Integer.valueOf(1), captor.getValue().getVersion());
        assertEquals(DEVICE_A, captor.getValue().getLastOperatorDeviceId());
    }

    @Test
    void tmr05_startRejectedWhenSessionIdTakenByOtherUser() {
        when(timerSessionMapper.selectOne(any())).thenReturn(null);
        when(timerSessionMapper.selectCount(any())).thenReturn(1L);

        BizException ex = assertThrows(BizException.class,
                () -> service.start(USER_ID, IDEM_KEY, startRequest()));
        assertEquals(ErrorCode.INVALID_PARAM, ex.getErrorCode());
        verify(timerSessionMapper, never()).insert(any(BeatTimerSession.class));
    }

    @Test
    void tmr06_startRejectedWhenActiveSessionExists() {
        when(timerSessionMapper.selectOne(any())).thenReturn(null);
        when(timerSessionMapper.selectCount(any())).thenReturn(0L);
        when(timerSessionMapper.selectList(any())).thenReturn(List.of(runningSession()));

        BizException ex = assertThrows(BizException.class,
                () -> service.start(USER_ID, IDEM_KEY, startRequest()));
        assertEquals(ErrorCode.TIMER_ALREADY_RUNNING, ex.getErrorCode());
        TimerConflictData data = (TimerConflictData) ex.getData();
        assertNotNull(data);
        assertNotNull(data.getCurrentSession());
        verify(timerSessionMapper, never()).insert(any(BeatTimerSession.class));
    }

    @Test
    void tmr08_startRejectedWhenStartedAtOutsideAllowedWindow() {
        when(timerSessionMapper.selectOne(any())).thenReturn(null);
        when(timerSessionMapper.selectCount(any())).thenReturn(0L);

        TimerStartRequest tooLate = startRequest();
        tooLate.setStartedAt(now + 5 * MIN + 1_000L);
        BizException exLate = assertThrows(BizException.class,
                () -> service.start(USER_ID, IDEM_KEY, tooLate));
        assertEquals(ErrorCode.TIMER_TIME_INVALID, exLate.getErrorCode());

        TimerStartRequest tooEarly = startRequest();
        tooEarly.setStartedAt(now - 48 * 60 * MIN - 1_000L);
        BizException exEarly = assertThrows(BizException.class,
                () -> service.start(USER_ID, IDEM_KEY, tooEarly));
        assertEquals(ErrorCode.TIMER_TIME_INVALID, exEarly.getErrorCode());
    }

    @Test
    void tmr10_pauseRunningSucceedsAndClosesLastSegment() {
        BeatTimerSession running = runningSession();
        BeatTimerSession paused = pausedSession();
        when(timerSessionMapper.selectOne(any())).thenReturn(running, paused);
        when(timerSessionMapper.update(any(), any())).thenReturn(1);

        TimerSessionVO vo = service.pause(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, now - 1_000L));

        assertEquals(TimerStatus.PAUSED, vo.getStatus());
        assertEquals(Integer.valueOf(2), vo.getVersion());

        ArgumentCaptor<BeatTimerSession> captor = ArgumentCaptor.forClass(BeatTimerSession.class);
        verify(timerSessionMapper).update(captor.capture(), any());
        assertEquals(TimerStatus.PAUSED, captor.getValue().getStatus());
        assertEquals(Integer.valueOf(2), captor.getValue().getVersion());
        assertNotNull(captor.getValue().getSegments().get(0).getEndAt());
    }

    @Test
    void tmr11_pauseByOtherDeviceRejected() {
        when(timerSessionMapper.selectOne(any())).thenReturn(runningSession());

        BizException ex = assertThrows(BizException.class,
                () -> service.pause(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_B, now - 1_000L)));
        assertEquals(ErrorCode.TIMER_NOT_OWNER_DEVICE, ex.getErrorCode());
    }

    @Test
    void tmr12_pauseTwiceRejected() {
        when(timerSessionMapper.selectOne(any())).thenReturn(pausedSession());

        BizException ex = assertThrows(BizException.class,
                () -> service.pause(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, now - 1_000L)));
        assertEquals(ErrorCode.TIMER_STATE_INVALID, ex.getErrorCode());
    }

    @Test
    void tmr13_pauseWithInvalidOccurredAtRejected() {
        BeatTimerSession running = runningSession();
        long segStart = running.getSegments().get(0).getStartAt();
        when(timerSessionMapper.selectOne(any())).thenReturn(running);

        BizException exPast = assertThrows(BizException.class,
                () -> service.pause(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, segStart - 1)));
        assertEquals(ErrorCode.TIMER_TIME_INVALID, exPast.getErrorCode());

        BizException exFuture = assertThrows(BizException.class,
                () -> service.pause(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, now + 5 * MIN + 1_000L)));
        assertEquals(ErrorCode.TIMER_TIME_INVALID, exFuture.getErrorCode());
    }

    @Test
    void tmr14_pauseWithWrongExpectedVersionRejected() {
        when(timerSessionMapper.selectOne(any())).thenReturn(runningSession());
        TimerActionRequest req = actionRequest(DEVICE_A, now - 1_000L);
        req.setExpectedVersion(99);

        BizException ex = assertThrows(BizException.class,
                () -> service.pause(USER_ID, IDEM_KEY, SESSION_ID, req));
        assertEquals(ErrorCode.TIMER_STATE_INVALID, ex.getErrorCode());
    }

    @Test
    void tmr15_resumePausedAppendsNewSegment() {
        BeatTimerSession paused = pausedSession();
        BeatTimerSession resumed = resumedSession();
        when(timerSessionMapper.selectOne(any())).thenReturn(paused, resumed);
        when(timerSessionMapper.update(any(), any())).thenReturn(1);

        long occurredAt = paused.getSegments().get(0).getEndAt() + MIN;
        TimerSessionVO vo = service.resume(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, occurredAt));

        assertEquals(TimerStatus.RUNNING, vo.getStatus());
        assertEquals(2, vo.getSegments().size());
        assertEquals(Integer.valueOf(2), vo.getSegments().get(1).getSegmentNo());

        ArgumentCaptor<BeatTimerSession> captor = ArgumentCaptor.forClass(BeatTimerSession.class);
        verify(timerSessionMapper).update(captor.capture(), any());
        assertEquals(TimerStatus.RUNNING, captor.getValue().getStatus());
        assertEquals(2, captor.getValue().getSegments().size());
        assertEquals(occurredAt, captor.getValue().getSegments().get(1).getStartAt());
    }

    @Test
    void tmr17_resumeWhileRunningRejected() {
        when(timerSessionMapper.selectOne(any())).thenReturn(runningSession());

        BizException ex = assertThrows(BizException.class,
                () -> service.resume(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, now - 1_000L)));
        assertEquals(ErrorCode.TIMER_STATE_INVALID, ex.getErrorCode());
    }

    @Test
    void tmr18_resumeBeforeLastPauseRejected() {
        BeatTimerSession paused = pausedSession();
        when(timerSessionMapper.selectOne(any())).thenReturn(paused);

        long lastEnd = paused.getSegments().get(0).getEndAt();
        BizException ex = assertThrows(BizException.class,
                () -> service.resume(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, lastEnd - 1)));
        assertEquals(ErrorCode.TIMER_TIME_INVALID, ex.getErrorCode());
    }

    @Test
    void tmr20_stopRunningCreatesRecordAndStopsSession() {
        long occurredAt = now - 1_000L;
        BeatTimerSession running = runningSession();
        BeatTimerSession stopped = stoppedSession();
        when(timerSessionMapper.selectOne(any())).thenReturn(running, stopped);
        when(timerSessionMapper.update(any(), any())).thenReturn(1);
        WorkRecordDTO record = matchingStopRecord(running, occurredAt);
        when(syncWriteSupport.insertWorkRecord(eq(USER_ID), eq(DEVICE_A), any(), eq(record), any()))
                .thenReturn(record);
        when(syncWriteSupport.maxCursor(USER_ID)).thenReturn("7");

        TimerStopResult result = service.stop(USER_ID, IDEM_KEY, SESSION_ID, stopRequest(occurredAt, record));

        assertEquals(TimerStatus.STOPPED, result.getSession().getStatus());
        assertEquals(record.getId(), result.getRecord().getId());
        assertEquals("7", result.getSyncCursor());

        ArgumentCaptor<BeatTimerSession> captor = ArgumentCaptor.forClass(BeatTimerSession.class);
        verify(timerSessionMapper).update(captor.capture(), any());
        assertEquals(TimerStatus.STOPPED, captor.getValue().getStatus());
        assertEquals(record.getId(), captor.getValue().getRecordId());
        assertEquals(occurredAt, captor.getValue().getEndedAt());
    }

    @Test
    void tmr24_stopStoppedSessionWithDifferentRecordRejected() {
        BeatTimerSession stopped = stoppedSession();
        stopped.setRecordId("rec-existing");
        when(timerSessionMapper.selectOne(any())).thenReturn(stopped);

        long occurredAt = now - 1_000L;
        WorkRecordDTO record = matchingStopRecord(runningSession(), occurredAt);
        BizException ex = assertThrows(BizException.class,
                () -> service.stop(USER_ID, IDEM_KEY, SESSION_ID, stopRequest(occurredAt, record)));
        assertEquals(ErrorCode.TIMER_STATE_INVALID, ex.getErrorCode());
        verify(syncWriteSupport, never()).insertWorkRecord(any(), any(), any(), any(), any());
    }

    @Test
    void tmr25_stopCanceledSessionRejected() {
        when(timerSessionMapper.selectOne(any())).thenReturn(canceledSession());

        long occurredAt = now - 1_000L;
        WorkRecordDTO record = matchingStopRecord(runningSession(), occurredAt);
        BizException ex = assertThrows(BizException.class,
                () -> service.stop(USER_ID, IDEM_KEY, SESSION_ID, stopRequest(occurredAt, record)));
        assertEquals(ErrorCode.TIMER_STATE_INVALID, ex.getErrorCode());
    }

    @Test
    void tmr26_stopWithSegmentCountMismatchRejected() {
        BeatTimerSession running = runningSession();
        when(timerSessionMapper.selectOne(any())).thenReturn(running);

        long occurredAt = now - 1_000L;
        WorkRecordDTO record = matchingStopRecord(running, occurredAt);
        WorkSegmentDTO extra = new WorkSegmentDTO();
        extra.setId("seg-extra");
        extra.setSegmentNo(2);
        extra.setStartAt(occurredAt);
        extra.setEndAt(occurredAt + MIN);
        extra.setDurationMs(MIN);
        extra.setEarnCents(0L);
        record.getSegments().add(extra);

        BizException ex = assertThrows(BizException.class,
                () -> service.stop(USER_ID, IDEM_KEY, SESSION_ID, stopRequest(occurredAt, record)));
        assertEquals(ErrorCode.TIMER_TIME_INVALID, ex.getErrorCode());
        verify(syncWriteSupport, never()).insertWorkRecord(any(), any(), any(), any(), any());
        verify(timerSessionMapper, never()).update(any(), any());
    }

    @Test
    void tmr27_stopToleranceBoundary1000Passes1001Rejected() {
        long occurredAt = now - 1_000L;

        BeatTimerSession running1 = runningSession();
        BeatTimerSession stopped1 = stoppedSession();
        when(timerSessionMapper.selectOne(any())).thenReturn(running1, stopped1);
        when(timerSessionMapper.update(any(), any())).thenReturn(1);
        WorkRecordDTO within = matchingStopRecord(running1, occurredAt - 1_000L);
        when(syncWriteSupport.insertWorkRecord(eq(USER_ID), eq(DEVICE_A), any(), eq(within), any()))
                .thenReturn(within);
        when(syncWriteSupport.maxCursor(USER_ID)).thenReturn("1");
        TimerStopResult ok = service.stop(USER_ID, IDEM_KEY, SESSION_ID, stopRequest(occurredAt, within));
        assertEquals(TimerStatus.STOPPED, ok.getSession().getStatus());

        BeatTimerSession running2 = runningSession();
        when(timerSessionMapper.selectOne(any())).thenReturn(running2);
        WorkRecordDTO beyond = matchingStopRecord(running2, occurredAt - 1_001L);
        BizException ex = assertThrows(BizException.class,
                () -> service.stop(USER_ID, IDEM_KEY + "x", SESSION_ID, stopRequest(occurredAt, beyond)));
        assertEquals(ErrorCode.TIMER_TIME_INVALID, ex.getErrorCode());
        verify(syncWriteSupport, never()).insertWorkRecord(eq(USER_ID), eq(DEVICE_A), any(), eq(beyond), any());
    }

    @Test
    void tmr36_cancelRunningSucceeds() {
        BeatTimerSession running = runningSession();
        BeatTimerSession canceled = canceledSession();
        when(timerSessionMapper.selectOne(any())).thenReturn(running, canceled);
        when(timerSessionMapper.update(any(), any())).thenReturn(1);

        TimerSessionVO vo = service.cancel(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, now - 1_000L));

        assertEquals(TimerStatus.CANCELED, vo.getStatus());
        ArgumentCaptor<BeatTimerSession> captor = ArgumentCaptor.forClass(BeatTimerSession.class);
        verify(timerSessionMapper).update(captor.capture(), any());
        assertEquals(TimerStatus.CANCELED, captor.getValue().getStatus());
    }

    @Test
    void tmr37_cancelPausedSucceeds() {
        BeatTimerSession paused = pausedSession();
        BeatTimerSession canceled = canceledSession();
        when(timerSessionMapper.selectOne(any())).thenReturn(paused, canceled);
        when(timerSessionMapper.update(any(), any())).thenReturn(1);

        TimerSessionVO vo = service.cancel(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, now - 1_000L));

        assertEquals(TimerStatus.CANCELED, vo.getStatus());
    }

    @Test
    void tmr39_cancelStoppedOrCanceledRejected() {
        when(timerSessionMapper.selectOne(any())).thenReturn(stoppedSession());
        BizException exStopped = assertThrows(BizException.class,
                () -> service.cancel(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, now - 1_000L)));
        assertEquals(ErrorCode.TIMER_STATE_INVALID, exStopped.getErrorCode());

        when(timerSessionMapper.selectOne(any())).thenReturn(canceledSession());
        BizException exCanceled = assertThrows(BizException.class,
                () -> service.cancel(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, now - 1_000L)));
        assertEquals(ErrorCode.TIMER_STATE_INVALID, exCanceled.getErrorCode());
    }

    @Test
    void tmr44_operationsOnMissingSessionRejected() {
        when(timerSessionMapper.selectOne(any())).thenReturn(null);

        BizException exPause = assertThrows(BizException.class,
                () -> service.pause(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, now - 1_000L)));
        assertEquals(ErrorCode.TIMER_NOT_FOUND, exPause.getErrorCode());

        BizException exCancel = assertThrows(BizException.class,
                () -> service.cancel(USER_ID, IDEM_KEY, SESSION_ID, actionRequest(DEVICE_A, now - 1_000L)));
        assertEquals(ErrorCode.TIMER_NOT_FOUND, exCancel.getErrorCode());

        long occurredAt = now - 1_000L;
        WorkRecordDTO record = matchingStopRecord(runningSession(), occurredAt);
        BizException exStop = assertThrows(BizException.class,
                () -> service.stop(USER_ID, IDEM_KEY, SESSION_ID, stopRequest(occurredAt, record)));
        assertEquals(ErrorCode.TIMER_NOT_FOUND, exStop.getErrorCode());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private TimerStartRequest startRequest() {
        TimerStartRequest req = new TimerStartRequest();
        req.setSessionId(SESSION_ID);
        req.setDeviceId(DEVICE_A);
        req.setStartedAt(now - 1_000L);
        req.setWorkDate(LocalDate.now());
        PayRule rule = new PayRule();
        rule.setPayMode(PayMode.STATUTORY);
        rule.setBaseRateCents(3000);
        rule.setOvertimeThresholdMinutes(480);
        req.setRuleSnapshot(rule);
        return req;
    }

    private TimerActionRequest actionRequest(String deviceId, long occurredAt) {
        TimerActionRequest req = new TimerActionRequest();
        req.setDeviceId(deviceId);
        req.setOccurredAt(occurredAt);
        return req;
    }

    private TimerStopRequest stopRequest(long occurredAt, WorkRecordDTO record) {
        TimerStopRequest req = new TimerStopRequest();
        req.setDeviceId(DEVICE_A);
        req.setOccurredAt(occurredAt);
        req.setRecord(record);
        return req;
    }

    private BeatTimerSession runningSession() {
        return session(TimerStatus.RUNNING, 1, null, openSegments());
    }

    private BeatTimerSession pausedSession() {
        TimerSegmentData seg = new TimerSegmentData();
        seg.setSegmentNo(1);
        seg.setStartAt(now - 10 * MIN);
        seg.setEndAt(now - 5 * MIN);
        return session(TimerStatus.PAUSED, 2, null, new ArrayList<>(List.of(seg)));
    }

    private BeatTimerSession resumedSession() {
        TimerSegmentData seg1 = new TimerSegmentData();
        seg1.setSegmentNo(1);
        seg1.setStartAt(now - 10 * MIN);
        seg1.setEndAt(now - 5 * MIN);
        TimerSegmentData seg2 = new TimerSegmentData();
        seg2.setSegmentNo(2);
        seg2.setStartAt(now - 4 * MIN);
        seg2.setEndAt(null);
        return session(TimerStatus.RUNNING, 3, null, new ArrayList<>(List.of(seg1, seg2)));
    }

    private BeatTimerSession stoppedSession() {
        TimerSegmentData seg = new TimerSegmentData();
        seg.setSegmentNo(1);
        seg.setStartAt(now - 10 * MIN);
        seg.setEndAt(now - 2_000L);
        BeatTimerSession s = session(TimerStatus.STOPPED, 3, now - 2_000L, new ArrayList<>(List.of(seg)));
        s.setRecordId("rec-0001");
        return s;
    }

    private BeatTimerSession canceledSession() {
        TimerSegmentData seg = new TimerSegmentData();
        seg.setSegmentNo(1);
        seg.setStartAt(now - 10 * MIN);
        seg.setEndAt(now - 2_000L);
        return session(TimerStatus.CANCELED, 3, now - 2_000L, new ArrayList<>(List.of(seg)));
    }

    private BeatTimerSession session(TimerStatus status, int version, Long endedAt,
                                     List<TimerSegmentData> segments) {
        BeatTimerSession s = new BeatTimerSession();
        s.setId(SESSION_ID);
        s.setUserId(USER_ID);
        s.setStatus(status);
        s.setStartedAt(now - 10 * MIN);
        s.setWorkDate(LocalDate.now());
        s.setSegments(segments);
        s.setStartDeviceId(DEVICE_A);
        s.setStartDeviceName("测试设备");
        s.setLastOperatorDeviceId(DEVICE_A);
        s.setVersion(version);
        s.setEndedAt(endedAt);
        return s;
    }

    private List<TimerSegmentData> openSegments() {
        TimerSegmentData seg = new TimerSegmentData();
        seg.setSegmentNo(1);
        seg.setStartAt(now - 10 * MIN);
        seg.setEndAt(null);
        return new ArrayList<>(List.of(seg));
    }

    private WorkRecordDTO matchingStopRecord(BeatTimerSession session, long recordEndAt) {
        TimerSegmentData seg = session.getSegments().get(0);
        WorkRecordDTO record = new WorkRecordDTO();
        record.setId("rec-0001");
        record.setWorkDate(LocalDate.now());
        record.setStartAt(seg.getStartAt());
        record.setEndAt(recordEndAt);
        record.setDurationMs(Math.max(0L, recordEndAt - seg.getStartAt()));
        record.setTotalEarnCents(3000L);
        record.setSegments(new ArrayList<>());
        WorkSegmentDTO rs = new WorkSegmentDTO();
        rs.setId("seg-0001");
        rs.setSegmentNo(1);
        rs.setStartAt(seg.getStartAt());
        rs.setEndAt(recordEndAt);
        rs.setDurationMs(Math.max(0L, recordEndAt - seg.getStartAt()));
        rs.setEarnCents(3000L);
        record.getSegments().add(rs);
        return record;
    }
}
