package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiClient;
import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.client.KamiException;
import cn.lkx.kami.client.KamiTimeoutException;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.Order;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.support.CryptoService;
import cn.lkx.kami.support.RateLimitRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Answers;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PollingWorkerSafetyTest {
    private final AtomicReference<OrderStatus> persisted = new AtomicReference<>();
    private OrderRepository repo;
    private KamiClient client;
    private CryptoService crypto;
    private RateLimitRegistry limits;
    private OrderUpdater updater;
    private PollingWorker worker;
    private Order order;

    @BeforeEach
    void setUp() {
        order = new Order();
        order.setId(7L);
        order.setOrderNo("test-capability");
        order.setCardEnc(new byte[]{1});
        order.setSessionEnc(new byte[]{2});
        persisted.set(OrderStatus.PENDING_SUBMIT);
        // 模拟数据库保存的状态，避免仅修改内存对象也能通过测试。
        repo = mock(OrderRepository.class, invocation -> {
            String method = invocation.getMethod().getName();
            if (method.equals("findDue")) {
                Collection<?> states = invocation.getArgument(0);
                if (!states.contains(persisted.get())) return List.of();
                order.setStatus(persisted.get());
                return List.of(order);
            }
            if (method.equals("updateStatus") || method.toLowerCase().contains("claim")
                    || method.toLowerCase().contains("unknown")) {
                Arrays.stream(invocation.getArguments())
                        .filter(OrderStatus.class::isInstance).map(OrderStatus.class::cast)
                        .forEach(persisted::set);
                // 兼容通过条件更新领取任务的实现，但不允许没有持久化调用。
                if (method.toLowerCase().contains("claim") || method.toLowerCase().contains("unknown")) {
                    persisted.set(OrderStatus.valueOf("SUBMIT_UNKNOWN"));
                }
                if (invocation.getMethod().getReturnType() == boolean.class) return true;
                if (invocation.getMethod().getReturnType() == int.class) return 1;
            }
            return Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        client = mock(KamiClient.class);
        crypto = mock(CryptoService.class);
        limits = mock(RateLimitRegistry.class);
        updater = mock(OrderUpdater.class);
        when(crypto.decrypt(order.getCardEnc())).thenReturn("TEST-CARD");
        when(crypto.decrypt(order.getSessionEnc())).thenReturn("{}");
        when(limits.tryAcquire(anyString())).thenReturn(true);
        when(client.queryCard(anyString())).thenReturn(new KamiDtos.CardQueryResp(
                new KamiDtos.Voucher("TEST-***", "PLUS", "available"), null));
        worker = new PollingWorker(repo, client, crypto, limits, updater, new KamiProperties());
    }

    @Test
    void persistsUnknownBeforeNetworkAndSurvivesProcessCrash() {
        doAnswer(invocation -> {
            assertEquals("SUBMIT_UNKNOWN", persisted.get().name(), "必须在网络调用前持久化未知状态");
            throw new SimulatedProcessCrash();
        }).when(client).submit(anyString(), anyString());
        assertThrows(SimulatedProcessCrash.class, worker::tick);
        assertEquals("SUBMIT_UNKNOWN", persisted.get().name());
        worker = new PollingWorker(repo, client, crypto, limits, updater, new KamiProperties());
        worker.tick();
        verify(client, times(1)).submit(anyString(), anyString());
        verify(client, atLeastOnce()).queryCard("TEST-CARD");
        verify(client, never()).queryOrder(anyString(), anyLong());
    }

    @Test
    void failedClaimNeverCallsSubmit() {
        doReturn(false).when(repo).claimSubmission(anyLong(), any());
        worker.tick();
        verify(client, never()).submit(anyString(), anyString());
    }

    @Test
    void timeoutAndAvailableCardWithoutOrderNeverPermitResubmit() {
        when(client.submit(anyString(), anyString())).thenThrow(new KamiTimeoutException("v1/recharge/submit", "测试超时"));
        worker.tick();
        worker.tick();
        verify(client, times(1)).submit(anyString(), anyString());
        assertUnknownOrManual();
        verify(client, never()).queryOrder(anyString(), anyLong());
    }

    @Test
    void exhaustedCardQueryQuotaRetainsUnknown() {
        when(limits.tryAcquire(RateLimitRegistry.CARD_QUERY)).thenReturn(false);
        when(client.submit(anyString(), anyString())).thenThrow(new KamiTimeoutException("v1/recharge/submit", "测试超时"));
        worker.tick();
        worker.tick();
        assertEquals("SUBMIT_UNKNOWN", persisted.get().name());
        verify(client, times(1)).submit(anyString(), anyString());
        verify(client, never()).queryCard(anyString());
    }

    @ParameterizedTest
    @ValueSource(ints = {409, 500, 502, 503, 504, 599})
    void conflictAndServerErrorsStopSubmissionAndReconcile(int status) {
        when(client.submit(anyString(), anyString())).thenThrow(new KamiException(status, "v1/recharge/submit", "测试错误"));
        worker.tick();
        worker.tick();
        assertUnknownOrManual();
        verify(client, times(1)).submit(anyString(), anyString());
        verify(client, atLeastOnce()).queryCard("TEST-CARD");
        verify(repo, never()).updateStatus(anyLong(), eq(OrderStatus.UPDATE_REQUIRED), any(), any());
        verify(repo, never()).updateStatus(anyLong(), eq(OrderStatus.FAILED), any(), any());
    }

    @Test
    void missingOrderInSubmitResponseDoesNotResubmit() {
        when(client.submit(anyString(), anyString())).thenReturn(new KamiDtos.SubmitResp(null));
        worker.tick();
        worker.tick();
        assertUnknownOrManual();
        verify(client, times(1)).submit(anyString(), anyString());
        verify(client, atLeastOnce()).queryCard("TEST-CARD");
    }

    @Test
    void unexpectedResponseExceptionDoesNotResubmit() {
        when(client.submit(anyString(), anyString())).thenThrow(new IllegalStateException("测试解析异常"));
        worker.tick();
        worker.tick();
        assertUnknownOrManual();
        verify(client, times(1)).submit(anyString(), anyString());
        verify(client, atLeastOnce()).queryCard("TEST-CARD");
    }

    @Test
    void unknownReconciliationAdoptsExistingOrderWithoutSubmitting() {
        persisted.set(OrderStatus.valueOf("SUBMIT_UNKNOWN"));
        KamiDtos.Order upstream = new KamiDtos.Order(123L, "UPSTREAM", "processing", null, null, null, null, null, null);
        when(client.queryCard(anyString())).thenReturn(new KamiDtos.CardQueryResp(null, upstream));
        worker.tick();
        verify(client, never()).submit(anyString(), anyString());
        verify(client).queryCard("TEST-CARD");
        verify(updater).apply(order, upstream);
    }

    @Test
    void failedReconciliationNeverFallsBackToPending() {
        when(client.submit(anyString(), anyString())).thenThrow(new KamiTimeoutException("v1/recharge/submit", "测试超时"));
        when(client.queryCard(anyString())).thenThrow(new KamiException(503, "v1/card/query", "测试维护"));
        worker.tick();
        worker.tick();
        assertUnknownOrManual();
        verify(client, times(1)).submit(anyString(), anyString());
    }

    private void assertUnknownOrManual() {
        assertTrue(List.of("SUBMIT_UNKNOWN", "MANUAL_REVIEW").contains(persisted.get().name()),
                "未知结果不得恢复待提交、失败或无依据换卡：" + persisted.get());
    }

    private static final class SimulatedProcessCrash extends Error { }
}
