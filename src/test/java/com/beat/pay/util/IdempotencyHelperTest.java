package com.beat.pay.util;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.beat.pay.common.BizException;
import com.beat.pay.common.ErrorCode;
import com.beat.pay.config.BizProperties;
import com.beat.pay.entity.BeatSyncReceipt;
import com.beat.pay.enums.ReceiptType;
import com.beat.pay.mapper.BeatSyncReceiptMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.dao.DuplicateKeyException;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UT-06：IdempotencyHelper 单元测试，覆盖测试用例表 IDE-01 ~ IDE-04、IDE-06、IDE-08。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class IdempotencyHelperTest {

    private static final Long USER_ID = 1001L;
    private static final String IDEM_KEY = "idem-0001";

    @Mock
    private BeatSyncReceiptMapper receiptMapper;

    private final ObjectMapper om = new ObjectMapper();
    private IdempotencyHelper helper;

    @BeforeAll
    static void initMybatisLambdaCache() {
        MybatisConfiguration config = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, BeatSyncReceipt.class);
    }

    @BeforeEach
    void setUp() {
        helper = new IdempotencyHelper(receiptMapper, new BizProperties(), om);
    }

    @Test
    void ide03_blankOrNullKeyRejected() {
        Map<String, Object> req = request("a", 1);
        BizException exNull = assertThrows(BizException.class,
                () -> helper.execute(USER_ID, ReceiptType.REQUEST, null, req, String.class, () -> "x"));
        assertEquals(ErrorCode.IDEMPOTENCY_KEY_REQUIRED, exNull.getErrorCode());

        BizException exBlank = assertThrows(BizException.class,
                () -> helper.execute(USER_ID, ReceiptType.REQUEST, "   ", req, String.class, () -> "x"));
        assertEquals(ErrorCode.IDEMPOTENCY_KEY_REQUIRED, exBlank.getErrorCode());
    }

    @Test
    void ide04_keyLongerThan128CharsRejected() {
        Map<String, Object> req = request("a", 1);
        BizException ex = assertThrows(BizException.class,
                () -> helper.execute(USER_ID, ReceiptType.REQUEST, "k".repeat(129), req, String.class, () -> "x"));
        assertEquals(ErrorCode.IDEMPOTENCY_KEY_REQUIRED, ex.getErrorCode());
    }

    @Test
    void ide01_firstExecutionRunsActionAndReplayReturnsCachedResult() throws Exception {
        Map<String, Object> req = request("a", 1);
        AtomicInteger executions = new AtomicInteger();

        when(receiptMapper.insert(any(BeatSyncReceipt.class))).thenAnswer(inv -> {
            inv.getArgument(0, BeatSyncReceipt.class).setId(1L);
            return 1;
        });
        when(receiptMapper.update(isNull(), any())).thenReturn(1);

        String first = helper.execute(USER_ID, ReceiptType.REQUEST, IDEM_KEY, req, String.class,
                () -> "result-" + executions.incrementAndGet());
        assertEquals("result-1", first);

        ArgumentCaptor<BeatSyncReceipt> insertCaptor = ArgumentCaptor.forClass(BeatSyncReceipt.class);
        verify(receiptMapper).insert(insertCaptor.capture());
        BeatSyncReceipt inserted = insertCaptor.getValue();
        assertNotNull(inserted.getRequestHash());
        assertEquals(USER_ID, inserted.getUserId());
        assertEquals(IDEM_KEY, inserted.getIdemKey());
        assertEquals(ReceiptType.REQUEST, inserted.getReceiptType());

        when(receiptMapper.insert(any(BeatSyncReceipt.class)))
                .thenThrow(new DuplicateKeyException("duplicate"));
        BeatSyncReceipt existing = new BeatSyncReceipt();
        existing.setId(1L);
        existing.setUserId(USER_ID);
        existing.setReceiptType(ReceiptType.REQUEST);
        existing.setIdemKey(IDEM_KEY);
        existing.setRequestHash(inserted.getRequestHash());
        existing.setResponseBody(om.writeValueAsString("result-1"));
        existing.setHttpStatus(200);
        existing.setExpiresAt(System.currentTimeMillis() + 86_400_000L);
        when(receiptMapper.selectOne(any())).thenReturn(existing);

        String replayed = helper.execute(USER_ID, ReceiptType.REQUEST, IDEM_KEY, req, String.class,
                () -> "result-" + executions.incrementAndGet());
        assertEquals("result-1", replayed);
        assertEquals(1, executions.get());
    }

    @Test
    void ide02_sameKeyDifferentBodyRejected() {
        when(receiptMapper.insert(any(BeatSyncReceipt.class))).thenThrow(new DuplicateKeyException("duplicate"));
        BeatSyncReceipt existing = new BeatSyncReceipt();
        existing.setId(1L);
        existing.setUserId(USER_ID);
        existing.setReceiptType(ReceiptType.REQUEST);
        existing.setIdemKey(IDEM_KEY);
        existing.setRequestHash("hash-of-original-body");
        existing.setResponseBody("\"first-result\"");
        existing.setHttpStatus(200);
        existing.setExpiresAt(System.currentTimeMillis() + 86_400_000L);
        when(receiptMapper.selectOne(any())).thenReturn(existing);

        Map<String, Object> differentBody = request("b", 2);
        BizException ex = assertThrows(BizException.class,
                () -> helper.execute(USER_ID, ReceiptType.REQUEST, IDEM_KEY, differentBody, String.class, () -> "x"));
        assertEquals(ErrorCode.IDEMPOTENCY_KEY_REUSED, ex.getErrorCode());
    }

    @Test
    void ide06_actionFailureNotCachedAndPlaceholderDeleted() {
        Map<String, Object> req = request("a", 1);
        when(receiptMapper.insert(any(BeatSyncReceipt.class))).thenAnswer(inv -> {
            inv.getArgument(0, BeatSyncReceipt.class).setId(1L);
            return 1;
        });
        when(receiptMapper.delete(any())).thenReturn(1);

        IllegalStateException boom = new IllegalStateException("business failed");
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> helper.execute(USER_ID, ReceiptType.REQUEST, IDEM_KEY, req, String.class, () -> {
                    throw boom;
                }));
        assertEquals(boom, thrown);

        verify(receiptMapper).delete(any());
        verify(receiptMapper, never()).update(isNull(), any());
    }

    @Test
    void ide08_expiredReceiptTakenOverAndActionReexecuted() {
        Map<String, Object> req = request("a", 1);
        when(receiptMapper.insert(any(BeatSyncReceipt.class))).thenThrow(new DuplicateKeyException("duplicate"));
        BeatSyncReceipt expired = new BeatSyncReceipt();
        expired.setId(5L);
        expired.setUserId(USER_ID);
        expired.setReceiptType(ReceiptType.REQUEST);
        expired.setIdemKey(IDEM_KEY);
        expired.setRequestHash("old-hash");
        expired.setExpiresAt(System.currentTimeMillis() - 1_000L);
        when(receiptMapper.selectOne(any())).thenReturn(expired);
        when(receiptMapper.update(isNull(), any())).thenReturn(1);

        String result = helper.execute(USER_ID, ReceiptType.REQUEST, IDEM_KEY, req, String.class, () -> "fresh");
        assertEquals("fresh", result);

        verify(receiptMapper, never()).delete(any());
    }

    @Test
    void concurrentVanishedPlaceholderReturnsServiceUnavailable() {
        Map<String, Object> req = request("a", 1);
        when(receiptMapper.insert(any(BeatSyncReceipt.class))).thenThrow(new DuplicateKeyException("duplicate"));
        when(receiptMapper.selectOne(any())).thenReturn(null);

        BizException ex = assertThrows(BizException.class,
                () -> helper.execute(USER_ID, ReceiptType.REQUEST, IDEM_KEY, req, String.class, () -> "x"));
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, ex.getErrorCode());
    }

    private Map<String, Object> request(String name, int value) {
        Map<String, Object> req = new HashMap<>();
        req.put("name", name);
        req.put("value", value);
        return req;
    }
}
