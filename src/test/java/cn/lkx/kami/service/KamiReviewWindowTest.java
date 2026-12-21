package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.Order;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.domain.OrderStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class KamiReviewWindowTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"manual_review","failed","update_required"})
    void abnormalResultKeepsUpstreamOrderAndRequiresReview(String result) throws Exception {
        var repo = mock(OrderRepository.class);
        var mapper = new ObjectMapper();
        var updater = new OrderUpdater(repo, mapper, new KamiProperties());
        var order = new Order();
        order.setProvider("kami");
        order.setId(27L);
        Instant now = Instant.now();
        when(repo.submissionTime(27L)).thenReturn(now.minusSeconds(17));
        var response = mapper.readValue("""
                {"id":1042,"status":"%s"}
                """.formatted(result), KamiDtos.Order.class);

        updater.apply(order, response);

        verify(repo).updateFromUpstream(eq(27L), eq(OrderStatus.MANUAL_REVIEW), eq(1042L),
                isNull(), isNull(), isNull(), isNull(), anyString(),
                any(), eq(1));
        verify(repo).clearSensitive(27L);
    }

    @Test
    void expiredWindowUsesFirstSubmissionTime() {
        var repo = mock(OrderRepository.class);
        var updater = new OrderUpdater(repo, new ObjectMapper(), new KamiProperties());
        var order = new Order();
        order.setId(27L);
        when(repo.submissionTime(27L)).thenReturn(Instant.now().minusSeconds(300));

        assertTrue(updater.expireReview(order));
        verify(repo).updateStatus(eq(27L), eq(OrderStatus.MANUAL_REVIEW), contains("300 秒"), any());
        verify(repo).clearSensitive(27L);
    }
}
