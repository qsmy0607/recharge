package cn.lkx.kami.service;

import cn.lkx.kami.client.*;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.*;
import cn.lkx.kami.provider.*;
import cn.lkx.kami.support.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.util.List;
import static org.mockito.Mockito.*;

class SubmissionReviewTest {
    final OrderRepository repo=mock(OrderRepository.class);
    final KamiClient kami=mock(KamiClient.class);
    final CharlesClient charles=mock(CharlesClient.class);
    final Order order=new Order();
    final PollingWorker worker;

    SubmissionReviewTest(){
        var props=new KamiProperties();
        var crypto=mock(CryptoService.class);
        var limits=mock(RateLimitRegistry.class);
        when(limits.tryAcquire(anyString())).thenReturn(true);
        order.setId(9L);
        order.setProvider("charles");
        order.setCardEnc(new byte[]{1});
        order.setSessionEnc(new byte[]{2});
        when(crypto.decrypt(order.getCardEnc())).thenReturn("ORIGINAL");
        when(crypto.decrypt(order.getSessionEnc())).thenReturn("{}");
        when(repo.submissionTime(9L)).thenReturn(Instant.now());
        worker=new PollingWorker(repo,kami,crypto,limits,new OrderUpdater(repo,new ObjectMapper(),props),props);
        ReflectionTestUtils.setField(worker,"charles",charles);
    }

    @Test void easySubTimeoutNeverResubmits(){
        var easy=mock(EasySubClient.class);
        ReflectionTestUtils.setField(worker,"easySub",easy);
        order.setProvider("easysub");
        order.setEmailMasked("user@example.com");
        when(repo.findDue(anyList(),any(),anyInt())).thenReturn(List.of(order),List.of(order));
        when(repo.claimSubmission(eq(9L),any())).thenReturn(true);
        when(easy.submitPrepared("ORIGINAL","{}")).thenThrow(new IllegalStateException());
        when(easy.query("ORIGINAL",null)).thenReturn(new ChannelOrder("E9","E9",ChannelOrderStatus.SUCCESS,"user@example.com"));
        worker.tick();
        verify(easy).submitPrepared("ORIGINAL","{}");
        verify(easy).query("ORIGINAL",null);
        verify(repo).updateChannel(9L,OrderStatus.SUCCESS,"E9",null,"easysub");
        verifyNoMoreInteractions(easy);
    }

    @Test void liuliPrepareTimeoutRetriesSameIdempotencyKeyAndConfirms(){
        var liuli=mock(LiuliClient.class);
        ReflectionTestUtils.setField(worker,"liuli",liuli);
        order.setProvider("liuli");
        order.setOrderNo("0123456789abcdef0123456789abcdef");
        order.setEmailMasked("user@example.com");
        when(repo.findDue(anyList(),any(),anyInt())).thenReturn(List.of(order),List.of(order));
        when(repo.claimSubmission(eq(9L),any())).thenReturn(true);
        when(liuli.prepare("ORIGINAL","{}","0123456789abcdef0123456789abcdef"))
                .thenThrow(new IllegalStateException("timeout"))
                .thenReturn(new ChannelOrder("rt_1","rt_1",ChannelOrderStatus.RESERVED,"user@example.com"));
        when(liuli.confirm("rt_1")).thenReturn(new ChannelOrder("rt_1","rt_1",ChannelOrderStatus.PROCESSING,"user@example.com"));
        worker.tick();
        verify(liuli,times(2)).prepare("ORIGINAL","{}","0123456789abcdef0123456789abcdef");
        verify(repo).recordLiuliTask(9L,"rt_1");
        verify(liuli).confirm("rt_1");
        verify(repo).updateChannel(9L,OrderStatus.PROCESSING,"rt_1",null,"liuli");
        verifyNoMoreInteractions(liuli);
    }

    @Test void liuliPreparedTaskResumesWithConfirmThenQueriesSuccess(){
        var liuli=mock(LiuliClient.class);
        ReflectionTestUtils.setField(worker,"liuli",liuli);
        order.setProvider("liuli");
        order.setUpstreamOrderId("rt_9");
        order.setEmailMasked("user@example.com");
        when(repo.findDue(anyList(),any(),anyInt())).thenReturn(List.of(),List.of(order));
        when(liuli.query("ORIGINAL","rt_9")).thenReturn(new ChannelOrder("rt_9","rt_9",ChannelOrderStatus.RESERVED,"user@example.com"));
        when(liuli.confirm("rt_9")).thenReturn(new ChannelOrder("rt_9","rt_9",ChannelOrderStatus.SUCCESS,"user@example.com"));
        worker.tick();
        verify(liuli).query("ORIGINAL","rt_9");
        verify(liuli).confirm("rt_9");
        verify(repo).updateChannel(9L,OrderStatus.SUCCESS,"rt_9",null,"liuli");
        verifyNoMoreInteractions(liuli);
    }

    @Test void charlesTimeoutQueriesOnlyOriginalAndEscalatesFailure(){
        when(repo.findDue(anyList(),any(),anyInt())).thenReturn(List.of(order),List.of(order));
        when(repo.claimSubmission(eq(9L),any())).thenReturn(true);
        when(charles.submit("ORIGINAL","{}")).thenThrow(new IllegalStateException());
        when(charles.query("ORIGINAL",null)).thenReturn(new ChannelOrder("C9","C9",ChannelOrderStatus.FAILED,null));
        worker.tick();
        verify(charles).submit("ORIGINAL","{}");
        verify(charles).query("ORIGINAL",null);
        verify(repo).updateCharles(9L,OrderStatus.MANUAL_REVIEW,"C9",null);
        verifyNoMoreInteractions(charles);
    }

    @Test void activeKamiQueueRetainsPollingBeyondFiveMinutes(){
        order.setProvider("kami");
        order.setQueueState("{\"enabled\":true}");
        var updater=new OrderUpdater(repo,new ObjectMapper(),new KamiProperties());
        when(repo.submissionTime(9L)).thenReturn(Instant.now().minusSeconds(3600));
        org.junit.jupiter.api.Assertions.assertFalse(updater.expireReview(order));
        when(repo.submissionTime(9L)).thenReturn(Instant.now().minusSeconds(7600));
        org.junit.jupiter.api.Assertions.assertTrue(updater.expireReview(order));
    }

    @Test void expiredProcessingGoesToReviewWithoutSubmitting(){
        when(repo.findDue(anyList(),any(),anyInt())).thenReturn(List.of(),List.of(order));
        when(repo.submissionTime(9L)).thenReturn(Instant.now().minusSeconds(301));
        worker.tick();
        verify(repo).updateStatus(eq(9L),eq(OrderStatus.MANUAL_REVIEW),anyString(),any());
        verifyNoInteractions(kami,charles);
    }

    private void initialKamiSubmission(){
        order.setProvider("kami");
        order.setCardHash("original-hash");
        when(repo.findDue(anyList(),any(),anyInt())).thenReturn(List.of(order),List.of());
        when(repo.claimSubmission(eq(9L),any())).thenReturn(true);
        when(kami.queryCard("ORIGINAL")).thenReturn(new KamiDtos.CardQueryResp(
                new KamiDtos.Voucher("masked","Plus","available"),null));
    }

    @Test void explicitFailureCanOnlyRetryOriginalOnce() throws Exception {
        initialKamiSubmission();
        var failed=new ObjectMapper().readValue("{\"id\":44,\"status\":\"failed\"}",KamiDtos.Order.class);
        when(kami.submit("ORIGINAL","{}")).thenReturn(new KamiDtos.SubmitResp(failed));
        when(repo.claimSameCardRetry(eq(order),eq(44L),any())).thenReturn(true);
        worker.tick();
        verify(kami,times(2)).submit("ORIGINAL","{}");
        verify(kami).queryCard("ORIGINAL");
        verifyNoMoreInteractions(kami);
        verify(repo).updateFromUpstream(eq(9L),eq(OrderStatus.MANUAL_REVIEW),eq(44L),
                any(),any(),any(),any(),any(),any(),anyInt());
    }

    @Test void timeoutWithAvailableCardStillOnlyPolls(){
        initialKamiSubmission();
        when(kami.submit("ORIGINAL","{}")).thenThrow(new IllegalStateException());
        worker.tick();
        verify(kami).submit("ORIGINAL","{}");
        verify(kami).queryCard("ORIGINAL");
        verify(repo,never()).claimSameCardRetry(any(),anyLong(),any());
        verifyNoMoreInteractions(kami);
    }

    @Test void retryClaimChecksOriginalCardAndCannotRepeat(){
        var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:retry;MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("orders-test-schema.sql")).execute(ds);
        var db=new org.springframework.jdbc.core.JdbcTemplate(ds);
        db.update("INSERT INTO orders(id,order_no,card_hash,channel,card_enc,session_enc,status,kami_order_id,next_poll_at,created_at,updated_at) VALUES(9,'O9','original','kami',?,?,'PROCESSING',44,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",new byte[]{1},new byte[]{2});
        var repository=new OrderRepository(db);
        order.setStatus(OrderStatus.PROCESSING);
        order.setCardHash("other");
        org.junit.jupiter.api.Assertions.assertFalse(repository.claimSameCardRetry(order,44,Instant.now()));
        order.setCardHash("original");
        org.junit.jupiter.api.Assertions.assertFalse(repository.claimSameCardRetry(order,45,Instant.now()));
        org.junit.jupiter.api.Assertions.assertTrue(repository.claimSameCardRetry(order,44,Instant.now()));
        order.setStatus(OrderStatus.SUBMIT_UNKNOWN);
        org.junit.jupiter.api.Assertions.assertFalse(repository.claimSameCardRetry(order,44,Instant.now()));
        org.junit.jupiter.api.Assertions.assertEquals("original",db.queryForObject("SELECT card_hash FROM orders",String.class));
    }

    @Test void legacyQueuedRetryNeverSubmits(){
        order.setProvider("kami");
        order.setKamiAutoRetryCount(1);
        when(repo.findDue(anyList(),any(),anyInt())).thenReturn(List.of(order),List.of());
        worker.tick();
        verify(repo).updateStatus(eq(9L),eq(OrderStatus.MANUAL_REVIEW),anyString(),any());
        verifyNoInteractions(kami,charles);
    }
}
