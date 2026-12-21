package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.Order;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.domain.OrderStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OrderUpdaterSafetyTest {
    private final OrderRepository repo = mock(OrderRepository.class);
    private final OrderUpdater updater = new OrderUpdater(repo, new ObjectMapper(), new KamiProperties());

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"unrecognized", "PENDING_SUBMIT", "unknown_success"})
    void unrecognizedSnapshotMustNotResolveSubmitUncertainty(String status) {
        Order order = new Order();
        order.setId(1L);
        order.setStatus(OrderStatus.valueOf("SUBMIT_UNKNOWN"));
        updater.apply(order, new KamiDtos.Order(123L, "UPSTREAM", status, null, null, null, null, null, null, null));
        verify(repo, never()).updateFromUpstream(anyLong(), eq(OrderStatus.PENDING_SUBMIT), any(), any(), any(), any(), any(), any(), any(), anyInt());
        verify(repo, never()).updateFromUpstream(anyLong(), eq(OrderStatus.SUCCESS), any(), any(), any(), any(), any(), any(), any(), anyInt());
        verify(repo, never()).updateFromUpstream(anyLong(), eq(OrderStatus.FAILED), any(), any(), any(), any(), any(), any(), any(), anyInt());
        verify(repo, never()).updateFromUpstream(anyLong(), eq(OrderStatus.PROCESSING), any(), any(), any(), any(), any(), any(), any(), anyInt());
        verify(repo, never()).clearSensitive(anyLong());
    }

    @Test
    void absentSnapshotNeverChangesStateOrClearsSession() {
        Order order = new Order();
        order.setId(1L);
        order.setStatus(OrderStatus.PENDING_SUBMIT);
        updater.apply(order, null);
        verify(repo, never()).updateFromUpstream(anyLong(), any(), any(), any(), any(), any(), any(), any(), any(), anyInt());
        verify(repo, never()).clearSensitive(anyLong());
    }
}
