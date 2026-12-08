package com.beat.pay.validator;

import com.beat.pay.common.ChangeRejectedException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.dto.record.GoalDTO;
import com.beat.pay.dto.record.NotificationDTO;
import com.beat.pay.dto.record.PayrollDTO;
import com.beat.pay.dto.record.ScheduleDTO;
import com.beat.pay.dto.record.SettingsDTO;
import com.beat.pay.dto.record.WorkRecordDTO;
import com.beat.pay.dto.record.WorkSegmentDTO;
import com.beat.pay.dto.sync.SyncChange;
import com.beat.pay.enums.EntityType;
import com.beat.pay.enums.NotificationType;
import com.beat.pay.enums.PayMode;
import com.beat.pay.enums.Shift;
import com.beat.pay.enums.SyncOp;
import com.beat.pay.model.PayRule;
import com.beat.pay.model.PricingPart;
import com.beat.pay.enums.RateType;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.validation.Validation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * UT-01：SyncPayloadValidator 单元测试，覆盖测试用例表 VAL-01 ~ VAL-23、SYN-09、SYN-15 的校验边界。
 */
class SyncPayloadValidatorTest {

    private static final long MIN = 60_000L;
    private static final long HOUR = 3_600_000L;
    private static final long DAY = 24 * HOUR;

    private final ObjectMapper om = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .registerModule(new JavaTimeModule());
    private SyncPayloadValidator validator;

    @BeforeEach
    void setUp() {
        validator = new SyncPayloadValidator(om,
                Validation.buildDefaultValidatorFactory().getValidator(),
                new BizProperties());
    }

    @Test
    void val01_endAtWithinFutureTolerancePasses() {
        long now = System.currentTimeMillis();
        WorkRecordDTO dto = baseRecord();
        long start = now - HOUR;
        long end = now + 5 * MIN - 1_000L;
        dto.setStartAt(start);
        dto.setEndAt(end);
        dto.setDurationMs(end - start);
        dto.setWorkDate(utcDate(start));
        dto.setTotalEarnCents(3500L);
        dto.getSegments().clear();
        dto.getSegments().add(segment("seg-0001", 1, start, end, 3500L));

        Object parsed = validator.validateAndParse(change(dto));
        assertInstanceOf(WorkRecordDTO.class, parsed);
    }

    @Test
    void val02_endAtBeyondFutureToleranceRejected() {
        long now = System.currentTimeMillis();
        WorkRecordDTO dto = baseRecord();
        long start = now - HOUR;
        long end = now + 5 * MIN + 1_000L;
        dto.setStartAt(start);
        dto.setEndAt(end);
        dto.setDurationMs(end - start);
        dto.setWorkDate(utcDate(start));
        dto.getSegments().clear();
        dto.getSegments().add(segment("seg-0001", 1, start, end, 3000L));

        assertEquals(ErrorCode.TIMER_TIME_INVALID, assertRejected(dto));
    }

    @Test
    void val03_endAtBeforeStartRejected() {
        WorkRecordDTO dto = baseRecord();
        long start = dto.getStartAt();
        long end = start - 1;
        dto.setEndAt(end);
        dto.setDurationMs(0L);
        dto.getSegments().clear();
        dto.getSegments().add(segment("seg-0001", 1, start, end, 3000L));

        assertEquals(ErrorCode.TIMER_TIME_INVALID, assertRejected(dto));
    }

    @Test
    void val04_startAtNotPositiveRejected() {
        WorkRecordDTO dto = baseRecord();
        dto.setStartAt(0L);
        dto.getSegments().clear();
        dto.getSegments().add(segment("seg-0001", 1, 0L, dto.getEndAt(), 3000L));

        assertEquals(ErrorCode.TIMER_TIME_INVALID, assertRejected(dto));
    }

    @Test
    void val05_spanExactly48HoursPasses() {
        long now = System.currentTimeMillis();
        WorkRecordDTO dto = baseRecord();
        long start = now - 48 * HOUR;
        long end = now;
        dto.setStartAt(start);
        dto.setEndAt(end);
        dto.setDurationMs(48 * HOUR);
        dto.setWorkDate(utcDate(start));
        dto.setTotalEarnCents(144_000L);
        dto.getSegments().clear();
        dto.getSegments().add(segment("seg-0001", 1, start, end, 144_000L));

        Object parsed = validator.validateAndParse(change(dto));
        assertInstanceOf(WorkRecordDTO.class, parsed);
    }

    @Test
    void val06_spanBeyond48HoursRejected() {
        long now = System.currentTimeMillis();
        WorkRecordDTO dto = baseRecord();
        long start = now - 48 * HOUR - 1;
        long end = now;
        dto.setStartAt(start);
        dto.setEndAt(end);
        dto.setDurationMs(end - start);
        dto.setWorkDate(utcDate(start));
        dto.getSegments().clear();
        dto.getSegments().add(segment("seg-0001", 1, start, end, 3000L));

        assertEquals(ErrorCode.TIMER_TIME_INVALID, assertRejected(dto));
    }

    @Test
    void val07_workDateTooFarFromStartRejected() {
        WorkRecordDTO dto = baseRecord();
        dto.setWorkDate(utcDate(dto.getStartAt()).minusDays(2));

        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(dto));
    }

    @Test
    void val08_overlappingSegmentsRejected() {
        long start = System.currentTimeMillis() - 2 * HOUR;
        WorkRecordDTO dto = baseRecord();
        dto.setStartAt(start);
        dto.setWorkDate(utcDate(start));
        dto.getSegments().clear();
        dto.getSegments().add(segment("seg-0001", 1, start, start + HOUR, 3000L));
        dto.getSegments().add(segment("seg-0002", 2, start + HOUR - MIN, start + 2 * HOUR, 3000L));

        assertEquals(ErrorCode.TIMER_TIME_INVALID, assertRejected(dto));
    }

    @Test
    void val09_segmentNoNotIncreasingRejected() {
        long start = System.currentTimeMillis() - 2 * HOUR;
        WorkRecordDTO dto = baseRecord();
        dto.setStartAt(start);
        dto.setWorkDate(utcDate(start));
        dto.getSegments().clear();
        dto.getSegments().add(segment("seg-0001", 1, start, start + HOUR, 3000L));
        dto.getSegments().add(segment("seg-0002", 1, start + HOUR, start + 2 * HOUR, 3000L));

        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(dto));
    }

    @Test
    void val10_duplicateSegmentIdRejected() {
        long start = System.currentTimeMillis() - 2 * HOUR;
        WorkRecordDTO dto = baseRecord();
        dto.setStartAt(start);
        dto.setWorkDate(utcDate(start));
        dto.getSegments().clear();
        dto.getSegments().add(segment("seg-0001", 1, start, start + HOUR, 3000L));
        dto.getSegments().add(segment("seg-0001", 2, start + HOUR, start + 2 * HOUR, 3000L));

        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(dto));
    }

    @Test
    void val11_segmentCountLimit200Passes201Rejected() {
        long now = System.currentTimeMillis();

        WorkRecordDTO ok = minuteSegmentRecord(now, 200);
        assertInstanceOf(WorkRecordDTO.class, validator.validateAndParse(change(ok)));

        WorkRecordDTO tooMany = minuteSegmentRecord(now, 201);
        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(tooMany));
    }

    @Test
    void val12_segmentDurationToleranceBoundary() {
        long now = System.currentTimeMillis();
        WorkRecordDTO within = baseRecord();
        within.getSegments().get(0).setDurationMs(within.getSegments().get(0).getDurationMs() + 1000L);
        assertInstanceOf(WorkRecordDTO.class, validator.validateAndParse(change(within)));

        WorkRecordDTO beyond = baseRecord();
        beyond.getSegments().get(0).setDurationMs(beyond.getSegments().get(0).getDurationMs() + 1001L);
        assertEquals(ErrorCode.TIMER_TIME_INVALID, assertRejected(beyond));
    }

    @Test
    void val13_recordDurationVsSegmentSumTolerance() {
        WorkRecordDTO within = baseRecord();
        within.setDurationMs(within.getDurationMs() + 1000L);
        assertInstanceOf(WorkRecordDTO.class, validator.validateAndParse(change(within)));

        WorkRecordDTO beyond = baseRecord();
        beyond.setDurationMs(beyond.getDurationMs() + 1001L);
        assertEquals(ErrorCode.TIMER_TIME_INVALID, assertRejected(beyond));
    }

    @Test
    void val14_emptySegmentsRejected() {
        WorkRecordDTO dto = baseRecord();
        dto.setSegments(new ArrayList<>());

        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(dto));
    }

    @Test
    void val15_totalEarnMismatchRejected() {
        WorkRecordDTO dto = baseRecord();
        dto.setTotalEarnCents(dto.getTotalEarnCents() - 1);

        assertEquals(ErrorCode.AMOUNT_OUT_OF_RANGE, assertRejected(dto));
    }

    @Test
    void val16_amountBoundsEnforced() {
        long now = System.currentTimeMillis();
        long duration = HOUR;

        WorkRecordDTO below = boundedRecord(now, duration, 2_997L);
        assertEquals(ErrorCode.AMOUNT_OUT_OF_RANGE, assertRejected(below));

        WorkRecordDTO above = boundedRecord(now, duration, 9_003L);
        assertEquals(ErrorCode.AMOUNT_OUT_OF_RANGE, assertRejected(above));

        assertInstanceOf(WorkRecordDTO.class, validator.validateAndParse(change(boundedRecord(now, duration, 3_000L))));
        assertInstanceOf(WorkRecordDTO.class, validator.validateAndParse(change(boundedRecord(now, duration, 9_000L))));
    }

    @Test
    void val17_invalidPricingPartsRejected() {
        WorkRecordDTO negative = baseRecord();
        WorkSegmentDTO seg = negative.getSegments().get(0);
        seg.setParts(new ArrayList<>());
        PricingPart part = new PricingPart();
        part.setRateType(RateType.NORMAL);
        part.setDurationMs(seg.getDurationMs());
        part.setRateCentsPerHour(3000);
        part.setAmountCents(-1L);
        seg.getParts().add(part);
        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(negative));

        WorkRecordDTO tooManyParts = baseRecord();
        WorkSegmentDTO seg2 = tooManyParts.getSegments().get(0);
        seg2.setParts(new ArrayList<>());
        for (int i = 0; i <= 10; i++) {
            PricingPart p = new PricingPart();
            p.setRateType(RateType.NORMAL);
            p.setDurationMs(0L);
            p.setRateCentsPerHour(3000);
            p.setAmountCents(0L);
            seg2.getParts().add(p);
        }
        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(tooManyParts));
    }

    @Test
    void val18_tagLimitsEnforced() {
        WorkRecordDTO ok = baseRecord();
        List<String> tags = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tags.add("t" + i);
        }
        ok.setTags(tags);
        assertInstanceOf(WorkRecordDTO.class, validator.validateAndParse(change(ok)));

        WorkRecordDTO tooMany = baseRecord();
        List<String> tags21 = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            tags21.add("t" + i);
        }
        tooMany.setTags(tags21);
        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(tooMany));

        WorkRecordDTO tooLong = baseRecord();
        tooLong.setTags(List.of("x".repeat(51)));
        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(tooLong));

        WorkRecordDTO maxTag = baseRecord();
        maxTag.setTags(List.of("x".repeat(50)));
        assertInstanceOf(WorkRecordDTO.class, validator.validateAndParse(change(maxTag)));
    }

    @Test
    void val19_idLengthLimit36Passes37Rejected() {
        String id36 = "0123456789abcdef0123456789abcdef0123";
        WorkRecordDTO ok = baseRecord();
        ok.setId(id36);
        assertInstanceOf(WorkRecordDTO.class, validator.validateAndParse(change(ok)));

        WorkRecordDTO bad = baseRecord();
        bad.setId(id36 + "x");
        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(bad));
    }

    @Test
    void val20_payrollValidation() {
        assertEquals(ErrorCode.INVALID_PARAM,
                assertRejected(change(EntityType.PAYROLL, "pay-0001", payroll("2026-13", 1000L))));
        assertEquals(ErrorCode.INVALID_PARAM,
                assertRejected(change(EntityType.PAYROLL, "pay-0001", payroll("2026-1", 1000L))));
        assertEquals(ErrorCode.AMOUNT_OUT_OF_RANGE,
                assertRejected(change(EntityType.PAYROLL, "pay-0001", payroll("2026-01", -1L))));
        assertEquals(ErrorCode.AMOUNT_OUT_OF_RANGE,
                assertRejected(change(EntityType.PAYROLL, "pay-0001", payroll("2026-01", 1_000_000_001L))));

        PayrollDTO valid = payroll("2026-01", 1_000_000_000L);
        Object parsed = validator.validateAndParse(change(EntityType.PAYROLL, valid.getId(), valid));
        assertInstanceOf(PayrollDTO.class, parsed);
    }

    @Test
    void val21_notificationLengthLimits() {
        NotificationDTO ok = notification(100, 500);
        assertInstanceOf(NotificationDTO.class,
                validator.validateAndParse(change(EntityType.NOTIFICATION, "ntf-0001", ok)));

        assertEquals(ErrorCode.INVALID_PARAM,
                assertRejected(change(EntityType.NOTIFICATION, "ntf-0001", notification(101, 10))));
        assertEquals(ErrorCode.INVALID_PARAM,
                assertRejected(change(EntityType.NOTIFICATION, "ntf-0001", notification(10, 501))));
    }

    @Test
    void val23_unknownPayloadFieldIgnored() {
        WorkRecordDTO dto = baseRecord();
        ObjectNode payload = (ObjectNode) om.valueToTree(dto);
        payload.put("unknownExtraField", "whatever");

        SyncChange c = change(EntityType.WORK_RECORD, dto.getId(), dto);
        c.setPayload(payload);
        Object parsed = validator.validateAndParse(c);
        assertInstanceOf(WorkRecordDTO.class, parsed);
    }

    @Test
    void syn09_settingsDeleteRejected() {
        SyncChange c = new SyncChange();
        c.setChangeId("chg-1");
        c.setEntityType(EntityType.SETTINGS);
        c.setEntityId("settings");
        c.setOp(SyncOp.DELETE);
        c.setBaseVersion(0);

        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(c));
    }

    @Test
    void syn15_payloadIdMismatchRejected() {
        WorkRecordDTO dto = baseRecord();
        SyncChange c = change(EntityType.WORK_RECORD, "someone-else-id", dto);
        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(c));

        GoalDTO goal = new GoalDTO();
        goal.setId("goal-0001");
        goal.setName("test");
        goal.setTargetAmountCents(100_00L);
        SyncChange goalChange = change(EntityType.GOAL, "not-goal-0001", goal);
        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(goalChange));
    }

    @Test
    void scheduleEntityIdMustBeIsoDate() {
        ScheduleDTO dto = new ScheduleDTO();
        dto.setId("2026-12-08");
        dto.setDate(LocalDate.of(2026, 12, 8));
        dto.setShift(Shift.MORNING);

        Object parsed = validator.validateAndParse(change(EntityType.SCHEDULE, "2026-12-08", dto));
        assertInstanceOf(ScheduleDTO.class, parsed);

        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(change(EntityType.SCHEDULE, "not-a-date", dto)));
    }

    @Test
    void settingsValidation() {
        SettingsDTO ok = settings(3000);
        Object parsed = validator.validateAndParse(change(EntityType.SETTINGS, "settings", ok));
        assertInstanceOf(SettingsDTO.class, parsed);

        SettingsDTO tooExpensive = settings(10_000_001);
        assertEquals(ErrorCode.AMOUNT_OUT_OF_RANGE, assertRejected(
                change(EntityType.SETTINGS, "settings", tooExpensive)));

        SettingsDTO wrongEntityId = settings(3000);
        assertEquals(ErrorCode.INVALID_PARAM, assertRejected(
                change(EntityType.SETTINGS, "not-settings", wrongEntityId)));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private ErrorCode assertRejected(WorkRecordDTO dto) {
        return assertRejected(change(dto));
    }

    private ErrorCode assertRejected(SyncChange c) {
        ChangeRejectedException ex = assertThrows(ChangeRejectedException.class,
                () -> validator.validateAndParse(c));
        return ex.getErrorCode();
    }

    private SyncChange change(WorkRecordDTO dto) {
        return change(EntityType.WORK_RECORD, dto.getId(), dto);
    }

    private SyncChange change(EntityType type, String entityId, Object payloadDto) {
        SyncChange c = new SyncChange();
        c.setChangeId("chg-" + UUID.randomUUID());
        c.setEntityType(type);
        c.setEntityId(entityId);
        c.setOp(SyncOp.UPSERT);
        c.setBaseVersion(0);
        c.setClientUpdatedAt(System.currentTimeMillis());
        c.setPayload(om.valueToTree(payloadDto));
        return c;
    }

    private WorkRecordDTO baseRecord() {
        long now = System.currentTimeMillis();
        long start = now - HOUR;
        long end = now - 1_000L;
        WorkRecordDTO dto = new WorkRecordDTO();
        dto.setId("rec-0001");
        dto.setWorkDate(utcDate(start));
        dto.setStartAt(start);
        dto.setEndAt(end);
        dto.setDurationMs(end - start);
        dto.setTotalEarnCents(3000L);
        dto.setRuleSnapshot(statutoryRule());
        dto.setSegments(new ArrayList<>());
        dto.getSegments().add(segment("seg-0001", 1, start, end, 3000L));
        return dto;
    }

    private WorkSegmentDTO segment(String id, int no, long start, long end, long earn) {
        WorkSegmentDTO s = new WorkSegmentDTO();
        s.setId(id);
        s.setSegmentNo(no);
        s.setStartAt(start);
        s.setEndAt(end);
        s.setDurationMs(Math.max(0L, end - start));
        s.setEarnCents(earn);
        return s;
    }

    private PayRule statutoryRule() {
        PayRule r = new PayRule();
        r.setPayMode(PayMode.STATUTORY);
        r.setBaseRateCents(3000);
        r.setOvertimeThresholdMinutes(480);
        return r;
    }

    private WorkRecordDTO minuteSegmentRecord(long now, int count) {
        long start = now - count * MIN - 1000L;
        long end = start + count * MIN;
        WorkRecordDTO dto = new WorkRecordDTO();
        dto.setId("rec-" + count);
        dto.setWorkDate(utcDate(start));
        dto.setStartAt(start);
        dto.setEndAt(end);
        dto.setDurationMs((long) count * MIN);
        dto.setTotalEarnCents((long) count * 100L);
        dto.setRuleSnapshot(statutoryRule());
        dto.setSegments(new ArrayList<>());
        for (int i = 1; i <= count; i++) {
            dto.getSegments().add(segment("seg-" + i, i, start + (i - 1) * MIN, start + i * MIN, 100L));
        }
        return dto;
    }

    private WorkRecordDTO boundedRecord(long now, long duration, long totalEarn) {
        long start = now - duration - 1000L;
        long end = start + duration;
        WorkRecordDTO dto = new WorkRecordDTO();
        dto.setId("rec-bounded");
        dto.setWorkDate(utcDate(start));
        dto.setStartAt(start);
        dto.setEndAt(end);
        dto.setDurationMs(duration);
        dto.setTotalEarnCents(totalEarn);
        dto.setRuleSnapshot(statutoryRule());
        dto.setSegments(new ArrayList<>());
        dto.getSegments().add(segment("seg-0001", 1, start, end, totalEarn));
        return dto;
    }

    private PayrollDTO payroll(String payMonth, long grossCents) {
        PayrollDTO dto = new PayrollDTO();
        dto.setId("pay-0001");
        dto.setPayMonth(payMonth);
        dto.setGrossCents(grossCents);
        dto.setNetCents(Math.max(0L, grossCents));
        return dto;
    }

    private NotificationDTO notification(int titleLen, int contentLen) {
        NotificationDTO dto = new NotificationDTO();
        dto.setId("ntf-0001");
        dto.setType(NotificationType.GOAL_ACHIEVED);
        dto.setTitle("t".repeat(titleLen));
        dto.setContent("c".repeat(contentLen));
        return dto;
    }

    private SettingsDTO settings(int baseRateCents) {
        SettingsDTO dto = new SettingsDTO();
        dto.setPayRule(statutoryRule());
        dto.getPayRule().setBaseRateCents(baseRateCents);
        return dto;
    }

    private LocalDate utcDate(long epochMilli) {
        return Instant.ofEpochMilli(epochMilli).atZone(ZoneOffset.UTC).toLocalDate();
    }
}
