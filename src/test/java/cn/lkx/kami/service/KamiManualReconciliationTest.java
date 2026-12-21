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
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class KamiManualReconciliationTest {
    @Test void confirmsUpstreamSuccessForTheMatchingMaskedAccount() {
        var repo=mock(OrderRepository.class);
        var kami=mock(KamiClient.class);
        var properties=new KamiProperties();properties.setDataKey("synthetic-manual-reconcile-key");
        var crypto=new CryptoService(properties);
        var local=new Order();local.setId(30);local.setOrderNo("LOCAL-30");local.setProvider("kami");
        local.setStatus(OrderStatus.FAILED);local.setEmailMasked("first@example.com");
        local.setCardEnc(crypto.encrypt("KAMI-CARD-30"));
        when(repo.findByOrderNo("LOCAL-30")).thenReturn(Optional.of(local));
        when(kami.queryCard("KAMI-CARD-30")).thenReturn(new KamiDtos.CardQueryResp(
                new KamiDtos.Voucher("KAMI****30","Pro-100","available"),
                new KamiDtos.Order(1056L,"K1056","success","f***t@example.com",null,
                        "2026-12-11T12:50:00+00:00","2026-12-11T12:49:58+00:00",null,null,null)));
        when(repo.confirmKamiSuccess(eq(30L),eq(OrderStatus.FAILED),eq(1056L),eq("K1056"),
                any(byte[].class),eq("admin"),any(Instant.class),any(Instant.class)))
                .thenReturn(true);

        var result=new KamiManualReconciliation(repo,kami,crypto).confirmSuccess("LOCAL-30","admin");
        assertEquals("SUCCESS",result.status());
        assertEquals(Instant.parse("2026-12-11T12:49:58Z"),result.upstreamCompletedAt());
        verify(repo).confirmKamiSuccess(eq(30L),eq(OrderStatus.FAILED),eq(1056L),eq("K1056"),
                any(byte[].class),eq("admin"),any(Instant.class),any(Instant.class));
    }

    @Test void refusesSuccessWhenTheUpstreamAccountDoesNotMatch() {
        var repo=mock(OrderRepository.class);
        var kami=mock(KamiClient.class);
        var properties=new KamiProperties();properties.setDataKey("synthetic-manual-reconcile-key-2");
        var crypto=new CryptoService(properties);
        var local=new Order();local.setId(31);local.setOrderNo("LOCAL-31");local.setProvider("kami");
        local.setStatus(OrderStatus.MANUAL_REVIEW);local.setEmailMasked("first@example.com");
        local.setCardEnc(crypto.encrypt("KAMI-CARD-31"));
        when(repo.findByOrderNo("LOCAL-31")).thenReturn(Optional.of(local));
        when(kami.queryCard("KAMI-CARD-31")).thenReturn(new KamiDtos.CardQueryResp(
                new KamiDtos.Voucher("KAMI****31","Pro-100","used"),
                new KamiDtos.Order(1057L,"K1057","success","other@example.com",null,null,null,null,null,null)));

        assertThrows(BizException.class,()->new KamiManualReconciliation(repo,kami,crypto)
                .confirmSuccess("LOCAL-31","admin"));
        verify(repo,never()).confirmKamiSuccess(anyLong(),any(),anyLong(),anyString(),any(byte[].class),anyString(),any(),any());
    }

    @Test void onlyAcceptsMatchingFullOrMaskedEmailPatterns() {
        assertTrue(KamiManualReconciliation.accountsMatch("first@example.com","f***t@example.com"));
        assertTrue(KamiManualReconciliation.accountsMatch("f***@example.com","f****@example.com"));
        assertFalse(KamiManualReconciliation.accountsMatch("first@example.com","other@example.com"));
        assertFalse(KamiManualReconciliation.accountsMatch("first@example.com","f***@another.com"));
    }

    @Test void scheduledReconciliationConfirmsFailedOrderWithoutAdminAction() {
        var repo=mock(OrderRepository.class);
        var kami=mock(KamiClient.class);
        var limits=mock(RateLimitRegistry.class);
        var properties=new KamiProperties();properties.setDataKey("synthetic-auto-reconcile-key");
        var crypto=new CryptoService(properties);
        var local=new Order();local.setId(32);local.setOrderNo("LOCAL-32");local.setProvider("kami");
        local.setStatus(OrderStatus.FAILED);local.setEmailMasked("f***t@example.com");
        local.setCardEnc(crypto.encrypt("KAMI-CARD-32"));
        when(repo.findDueKamiReconciliation(any(Instant.class),eq(20))).thenReturn(List.of(local));
        when(repo.claimKamiReconciliation(eq(32L),any(Instant.class))).thenReturn(true);
        when(repo.findByOrderNo("LOCAL-32")).thenReturn(Optional.of(local));
        when(limits.tryAcquire(RateLimitRegistry.CARD_QUERY)).thenReturn(true);
        when(kami.queryCard("KAMI-CARD-32")).thenReturn(new KamiDtos.CardQueryResp(
                new KamiDtos.Voucher("KAMI****32","Pro-100","used"),
                new KamiDtos.Order(1058L,"K1058","success","f***t@example.com",null,
                        "2026-12-11T12:50:00+00:00","2026-12-11T12:49:58+00:00",null,null,null)));
        when(repo.confirmKamiSuccess(eq(32L),eq(OrderStatus.FAILED),eq(1058L),eq("K1058"),
                any(byte[].class),eq("system:auto-kami-reconcile"),any(Instant.class),any(Instant.class)))
                .thenReturn(true);
        var service=new KamiManualReconciliation(repo,kami,crypto);
        ReflectionTestUtils.setField(service,"limits",limits);

        service.reconcileFailedOrders();

        verify(repo).confirmKamiSuccess(eq(32L),eq(OrderStatus.FAILED),eq(1058L),eq("K1058"),
                any(byte[].class),eq("system:auto-kami-reconcile"),any(Instant.class),any(Instant.class));
    }
}
