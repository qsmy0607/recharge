package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiClient;
import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.Order;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.support.CryptoService;
import cn.lkx.kami.support.RateLimitRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/** 提交先持久化未知状态，任何不确定结果都只回查，绝不自动重提。 */
@Component
public class PollingWorker {
    private static final Logger log = LoggerFactory.getLogger(PollingWorker.class);
    private final OrderRepository repo;
    private final KamiClient client;
    private final CryptoService crypto;
    private final RateLimitRegistry limits;
    private final OrderUpdater updater;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private cn.lkx.kami.provider.CharlesClient charles;
    private final int batchSize;
    private final int maxAttempts;

    @Value("${kami.poll.enabled:true}")
    private boolean pollingEnabled = true;

    public PollingWorker(OrderRepository repo, KamiClient client, CryptoService crypto,
                         RateLimitRegistry limits, OrderUpdater updater, KamiProperties props) {
        this.repo = repo;
        this.client = client;
        this.crypto = crypto;
        this.limits = limits;
        this.updater = updater;
        this.batchSize = props.getPoll().getBatchSize();
        this.maxAttempts = props.getPoll().getMaxAttempts();
    }

    @Scheduled(fixedDelayString = "${kami.poll.fixed-delay:10000}")
    public void tick() {
        if (!pollingEnabled) return;
        try {
            submitStage();
        } catch (Exception e) {
            log.error("提交阶段异常 类型={}", e.getClass().getSimpleName());
        }
        try {
            refreshStage();
        } catch (Exception e) {
            log.error("轮询阶段异常 类型={}", e.getClass().getSimpleName());
        }
    }

    private void submitStage() {
        for (Order order : repo.findDue(List.of(OrderStatus.PENDING_SUBMIT), Instant.now(), batchSize)) {
            if (!limits.tryAcquire(RateLimitRegistry.SUBMIT)) return;
            try {
                submit(order);
            } catch (Exception e) {
                log.error("提交处理异常 类型={}", e.getClass().getSimpleName());
            }
        }
    }

    private void submit(Order order) {
        if("charles".equalsIgnoreCase(order.getProvider())) {
            if(charles==null) return;
            String card=crypto.decrypt(order.getCardEnc());
            String session=crypto.decrypt(order.getSessionEnc());
            if(session==null){markManual(order,"Session ??");return;}
            if(!repo.claimSubmission(order.getId(),Instant.now().plusSeconds(60))) return;
            try{ applyCharles(order,charles.submit(card,session)); }
            catch(Exception e){backoff(order,30,"Charles ??????????????");}
            return;
        }
        // Other channels are disabled in Charles-only mode.
        if(charles!=null) return;
        String cardCode = crypto.decrypt(order.getCardEnc());
        String session = crypto.decrypt(order.getSessionEnc());
        if (session == null) {
            markManual(order, "Session 已丢失，无法提交");
            return;
        }
        // CAS在独立事务中提交成功后才允许网络调用；崩溃即留在未知状态。
        if (!repo.claimSubmission(order.getId(), Instant.now().plusSeconds(60))) return;
        order.setStatus(OrderStatus.SUBMIT_UNKNOWN);
        try {
            KamiDtos.SubmitResp resp = client.submit(cardCode, session);
            updater.apply(order, resp == null ? null : resp.order());
            if (resp == null || resp.order() == null
                    || OrderStatus.fromUpstream(resp.order().status()) == OrderStatus.SUBMIT_UNKNOWN) {
                reconcile(order, cardCode);
            }
        } catch (Exception e) {
            // 包括409、5xx、超时、解析和未知客户端异常，不推断换卡或失败。
            log.warn("提交结果待核验 类型={}", e.getClass().getSimpleName());
            reconcile(order, cardCode);
        }
    }

    private void reconcile(Order order, String cardCode) {
        if (!limits.tryAcquire(RateLimitRegistry.CARD_QUERY)) {
            repo.touch(order.getId(), Instant.now().plusSeconds(30), "结果未知，等待卡密回查额度", order.getAttempts());
            return;
        }
        try {
            KamiDtos.CardQueryResp resp = client.queryCard(cardCode);
            if (resp != null && resp.order() != null) {
                updater.apply(order, resp.order());
            } else {
                // available也不能证明之前的请求不会稍后受理。
                backoff(order, 30, "结果未知，尚未查到订单，禁止重复提交");
            }
        } catch (Exception e) {
            backoff(order, 60, "结果未知，卡密回查暂不可用");
        }
    }

    private void refreshStage() {
        List<Order> due = repo.findDue(List.of(OrderStatus.SUBMIT_UNKNOWN, OrderStatus.RESERVED,
                OrderStatus.SUBMITTED, OrderStatus.PROCESSING, OrderStatus.AWAITING_CONFIRMATION),
                Instant.now(), batchSize);
        for (Order order : due) {
            try {
                if("charles".equalsIgnoreCase(order.getProvider())) {
                    if(charles!=null) applyCharles(order,charles.query(crypto.decrypt(order.getCardEnc()),order.getUpstreamOrderId()));
                    continue;
                }
                if(charles!=null) continue;
                String cardCode = crypto.decrypt(order.getCardEnc());
                if (order.getStatus() == OrderStatus.SUBMIT_UNKNOWN || order.getKamiOrderId() == null) {
                    reconcile(order, cardCode);
                } else if (limits.tryAcquire(RateLimitRegistry.ORDER_QUERY)) {
                    KamiDtos.OrderQueryResp resp = client.queryOrder(cardCode, order.getKamiOrderId());
                    updater.apply(order, resp == null ? null : resp.order());
                }
            } catch (Exception e) {
                backoff(order, 60, "订单回查暂不可用，禁止重复提交");
            }
        }
    }

    private void applyCharles(Order order, cn.lkx.kami.provider.ChannelOrder upstream) {
        if(upstream!=null && upstream.status()==cn.lkx.kami.provider.ChannelOrderStatus.MANUAL_REVIEW){markManual(order,"Charles requires manual review");return;}
        if(upstream==null || upstream.upstreamId()==null || upstream.status()==cn.lkx.kami.provider.ChannelOrderStatus.SUBMIT_UNKNOWN){
            backoff(order,30,"Charles ????????????");return;
        }
        if(order.getUpstreamOrderId()!=null && !order.getUpstreamOrderId().equals(upstream.upstreamId())){markManual(order,"???????");return;}
        if(upstream.emailMasked()!=null && order.getEmailMasked()!=null && !upstream.emailMasked().equalsIgnoreCase(order.getEmailMasked())){markManual(order,"???????");return;}
        repo.updateCharles(order.getId(),OrderStatus.valueOf(upstream.status().name()),upstream.upstreamId(),null);
    }

    private void backoff(Order order, int seconds, String message) {
        if (order.getAttempts() + 1 > maxAttempts) {
            markManual(order, "多次回查仍无法确认结果，请人工核验，禁止重复提交");
        } else {
            repo.touch(order.getId(), Instant.now().plusSeconds(seconds), message, order.getAttempts() + 1);
        }
    }

    private void markManual(Order order, String message) {
        repo.updateStatus(order.getId(), OrderStatus.MANUAL_REVIEW, message, Instant.now().plusSeconds(86400));
        repo.clearSensitive(order.getId());
    }
}
