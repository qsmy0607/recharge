package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiClient;
import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.Order;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import cn.lkx.kami.support.RateLimitRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OrderServiceConsentTest {
    private final OrderRepository repo = mock(OrderRepository.class);
    private final KamiClient client = mock(KamiClient.class);
    private final CryptoService crypto = mock(CryptoService.class);
    private final RateLimitRegistry limits = mock(RateLimitRegistry.class);
    private final OrderUpdater updater = mock(OrderUpdater.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private OrderService service;
    private Order order;

    @BeforeEach
    void setUp() throws Exception {
        order = new Order();
        order.setId(1L);
        order.setOrderNo("test-capability");
        order.setStatus(OrderStatus.AWAITING_CONFIRMATION);
        order.setKamiOrderId(123L);
        order.setCardEnc(new byte[]{1});
        order.setConfirmation(mapper.writeValueAsString(new KamiDtos.Confirmation(
                "test-nonce", "paid", "测试风险提示", "我确认充值", "2099-01-01T00:00:00Z")));
        order.setQueueState(mapper.writeValueAsString(new KamiDtos.Queue(true, true, 10, true, false)));
        when(repo.findByOrderNo(order.getOrderNo())).thenReturn(Optional.of(order));
        when(crypto.decrypt(order.getCardEnc())).thenReturn("TEST-CARD");
        when(limits.tryAcquire(anyString())).thenReturn(true);
        when(repo.claimOperation(anyLong(), any(OrderStatus.class), any())).thenReturn(true);
        when(client.confirm(anyString(), anyLong(), anyBoolean(), anyString(), anyString()))
                .thenReturn(new KamiDtos.OrderQueryResp(null));
        when(client.queue(anyString(), anyLong(), anyBoolean(), nullable(Boolean.class)))
                .thenReturn(new KamiDtos.OrderQueryResp(null));
        service = new OrderService(repo, client, crypto, limits, updater, mapper, new KamiProperties());
    }

    @Test
    void rejectionDoesNotRequireTypedAcknowledgement() {
        assertDoesNotThrow(() -> service.confirm(order.getOrderNo(), false, null));
        verify(client).confirm("TEST-CARD", 123L, false, "test-nonce", "");
    }

    @ParameterizedTest
    @ValueSource(strings = {" 我确认充值", "我确认充值 ", "\t我确认充值", "我确认充值\n"})
    void acceptingDoesNotTrimUserText(String text) {
        assertThrows(BizException.class, () -> service.confirm(order.getOrderNo(), true, text));
        verify(client, never()).confirm(anyString(), anyLong(), anyBoolean(), anyString(), anyString());
    }

    @Test
    void acceptingPreservesWhitespaceInRequiredText() throws Exception {
        String required = " 我确认充值 ";
        order.setConfirmation(mapper.writeValueAsString(new KamiDtos.Confirmation(
                "test-nonce", "paid", "测试风险提示", required, "2099-01-01T00:00:00Z")));
        service.confirm(order.getOrderNo(), true, required);
        verify(client).confirm("TEST-CARD", 123L, true, "test-nonce", required);
    }

    @Test
    void acceptingRequiresExactWhitespaceEvenWhenRequiredTextIsWhitespace() throws Exception {
        order.setConfirmation(mapper.writeValueAsString(new KamiDtos.Confirmation(
                "test-nonce", "paid", "测试风险提示", " ", "2099-01-01T00:00:00Z")));
        assertThrows(BizException.class, () -> service.confirm(order.getOrderNo(), true, ""));
        verify(client, never()).confirm(anyString(), anyLong(), anyBoolean(), anyString(), anyString());
    }

    @Test
    void failedOperationClaimDoesNotSendConfirmation() {
        when(repo.claimOperation(anyLong(), any(OrderStatus.class), any())).thenReturn(false);
        assertThrows(BizException.class, () -> service.confirm(order.getOrderNo(), true, "我确认充值"));
        verify(client, never()).confirm(anyString(), anyLong(), anyBoolean(), anyString(), anyString());
    }

    @Test
    void exactAcknowledgementIsForwardedUnchanged() {
        service.confirm(order.getOrderNo(), true, "我确认充值");
        verify(client).confirm("TEST-CARD", 123L, true, "test-nonce", "我确认充值");
    }

    @Test
    void queueWithoutExplicitConsentNeverAcknowledgesPaidRisk() throws Exception {
        invokeQueue(false);
        verify(client).queue(eq("TEST-CARD"), eq(123L), eq(true),
                argThat(value -> !Boolean.TRUE.equals(value)));
    }

    @Test
    void queueAcceptsExplicitPaidConsentWhenSupported() throws Exception {
        invokeQueue(true);
        verify(client).queue("TEST-CARD", 123L, true, Boolean.TRUE);
    }

    private void invokeQueue(boolean ackPaid) throws Exception {
        service.queue(order.getOrderNo(), true, ackPaid);
    }
}
