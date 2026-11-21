package cn.lkx.kami.service;

import cn.lkx.kami.domain.OrderRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SubmissionClaimSafetyTest {
    @Test
    void claimUsesIndependentTransactionAndConditionalUpdate() throws Exception {
        Transactional transaction = OrderRepository.class
                .getMethod("claimSubmission", long.class, Instant.class).getAnnotation(Transactional.class);
        assertNotNull(transaction);
        assertEquals(Propagation.REQUIRES_NEW, transaction.propagation());
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), eq("SUBMIT_UNKNOWN"), any(), any(), eq(1L), eq("PENDING_SUBMIT")))
                .thenReturn(1, 0);
        OrderRepository repo = new OrderRepository(jdbc);
        assertTrue(repo.claimSubmission(1L, Instant.now()));
        assertFalse(repo.claimSubmission(1L, Instant.now()));
        verify(jdbc, times(2)).update(contains("WHERE id=? AND status=?"), eq("SUBMIT_UNKNOWN"),
                any(), any(), eq(1L), eq("PENDING_SUBMIT"));
    }
}
