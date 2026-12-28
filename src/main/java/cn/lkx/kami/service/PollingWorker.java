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

/** 结果不明只回查。Kami 明确失败且原卡可用时，仅允许原单同卡重试一次。 */
@Component
public class PollingWorker {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private cn.lkx.kami.provider.EasySubClient easySub;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private cn.lkx.kami.provider.LiuliClient liuli;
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

    @Scheduled(fixedDelayString = "${kami.poll.fixed-delay:5000}")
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
        // Old workers could leave a retry queued across a deployment.
        if(order.getKamiAutoRetryCount()>0 || order.getKamiOrderId()!=null || order.getUpstreamOrderId()!=null){
            markManual(order,"历史重试任务或已有上游订单，禁止重复提交");
            return;
        }
        if("charles".equalsIgnoreCase(order.getProvider())) {
            if(charles==null){markManual(order,"Charles 渠道不可用，请人工核验");return;}
            String card=crypto.decrypt(order.getCardEnc());
            String session=crypto.decrypt(order.getSessionEnc());
            if(session==null){markManual(order,"Session 已丢失，请人工核验");return;}
            if(!repo.claimSubmission(order.getId(),Instant.now().plusSeconds(60))) return;
            try{ applyUpstream(order,charles.submit(card,session)); }
            catch(Exception e){backoff(order,30,"Charles 提交结果未知，仅回查原单");}
            return;
        }
        if("easysub".equalsIgnoreCase(order.getProvider())) {
            if(easySub==null){markManual(order,"EasySub 渠道不可用，请人工核验");return;}
            if(!repo.claimSubmission(order.getId(),Instant.now().plusSeconds(60)))return;
            try {
                var accepted=easySub.submitPrepared(crypto.decrypt(order.getCardEnc()),crypto.decrypt(order.getSessionEnc()));
                repo.acceptEasySub(order.getId(),accepted.order().upstreamId(),crypto.encrypt("query:"+accepted.queryToken()));
            } catch(Exception e){backoff(order,30,"提交结果未知，仅回查原单");}
            return;
        }
        if("liuli".equalsIgnoreCase(order.getProvider())) {
            if(liuli==null){markManual(order,"liuli 渠道不可用，请人工核验");return;}
            String card=crypto.decrypt(order.getCardEnc());
            String session=crypto.decrypt(order.getSessionEnc());
            if(session==null){markManual(order,"Session 已丢失，请人工核验");return;}
            if(!repo.claimSubmission(order.getId(),Instant.now().plusSeconds(60)))return;
            try {
                var prepared=liuli.prepare(card,session,order.getOrderNo());
                repo.recordLiuliTask(order.getId(),prepared.upstreamId());
                order.setUpstreamOrderId(prepared.upstreamId());
                if(prepared.status()==cn.lkx.kami.provider.ChannelOrderStatus.RESERVED){
                    applyUpstream(order,liuli.confirm(prepared.upstreamId()));
                }else{
                    applyUpstream(order,prepared);
                }
            } catch(Exception e){backoff(order,30,"liuli 提交结果未知，等待回查");}
            return;
        }
        if(!"kami".equalsIgnoreCase(order.getProvider())) return;
        String cardCode = crypto.decrypt(order.getCardEnc());
        String session = crypto.decrypt(order.getSessionEnc());
        if (session == null) {
            markManual(order, "Session 已丢失，无法提交");
            return;
        }
        // CAS在独立事务中提交成功后才允许网络调用；崩溃即留在未知状态。
        if (!repo.claimSubmission(order.getId(), Instant.now().plusSeconds(60))) return;
        order.setStatus(OrderStatus.SUBMIT_UNKNOWN);
        sendKami(order,cardCode,session);
    }

    private void sendKami(Order order,String cardCode,String session) {
        try {
            KamiDtos.SubmitResp resp = client.submit(cardCode, session);
            handleKami(order,cardCode,resp == null ? null : resp.order());
            if (resp == null || resp.order() == null
                    || resp.order().id() == null || resp.order().id() <= 0) {
                reconcile(order, cardCode);
            }
        } catch (Exception e) {
            // 包括409、5xx、超时、解析和未知客户端异常，不推断换卡或失败。
            log.warn("提交结果待核验 类型={}", e.getClass().getSimpleName());
            reconcile(order, cardCode);
        }
    }

    private void handleKami(Order order,String originalCard,KamiDtos.Order result) {
        if(result!=null && "failed".equalsIgnoreCase(result.status())
                && result.id()!=null && result.id()>0 && order.getKamiAutoRetryCount()==0
                && order.getSessionEnc()!=null && order.getCardHash()!=null
                && (order.getKamiOrderId()==null || order.getKamiOrderId().equals(result.id()))
                && (order.getUpstreamOrderId()==null || order.getUpstreamOrderId().equals(result.id().toString()))
                && (order.getEmailMasked()==null || result.emailMasked()==null
                    || order.getEmailMasked().equalsIgnoreCase(result.emailMasked()))
                && limits.tryAcquire(RateLimitRegistry.CARD_QUERY)) {
            KamiDtos.CardQueryResp check;
            try {
                check=client.queryCard(originalCard);
            } catch(RuntimeException unavailable) {
                updater.apply(order,result);
                return;
            }
            if(check!=null && check.voucher()!=null && "available".equalsIgnoreCase(check.voucher().status())
                    && (check.order()==null || (result.id().equals(check.order().id())
                        && "failed".equalsIgnoreCase(check.order().status())))
                    && limits.tryAcquire(RateLimitRegistry.SUBMIT)) {
                String session=crypto.decrypt(order.getSessionEnc());
                if(session!=null && !session.isBlank()){
                    if(!repo.claimSameCardRetry(order,result.id(),Instant.now().plusSeconds(60))) return;
                    order.setKamiAutoRetryCount(1);
                    order.setStatus(OrderStatus.SUBMIT_UNKNOWN);
                    order.setKamiOrderId(null);
                    order.setKamiOrderNo(null);
                    order.setUpstreamOrderId(null);
                    order.setUpstreamOrderNo(null);
                    order.setAttempts(0);
                    sendKami(order,originalCard,session);
                    return;
                }
            }
        }
        updater.apply(order,result);
    }

    private void reconcile(Order order, String cardCode) {
        if (!limits.tryAcquire(RateLimitRegistry.CARD_QUERY)) {
            updater.retryKami(order, "结果未知，等待卡密回查额度");
            return;
        }
        try {
            KamiDtos.CardQueryResp resp = client.queryCard(cardCode);
            if (resp != null && resp.order() != null) {
                handleKami(order,cardCode,resp.order());
            } else {
                // available也不能证明之前的请求不会稍后受理。
                updater.retryKami(order, "结果未知，尚未查到订单，禁止重复提交");
            }
        } catch (Exception e) {
            updater.retryKami(order, "结果未知，卡密回查暂不可用");
        }
    }

    private void refreshStage() {
        List<Order> due = repo.findDue(List.of(OrderStatus.SUBMIT_UNKNOWN, OrderStatus.RESERVED,
                OrderStatus.SUBMITTED, OrderStatus.PROCESSING, OrderStatus.AWAITING_CONFIRMATION),
                Instant.now(), batchSize);
        for (Order order : due) {
            try {
                if (updater.expireReview(order)) continue;
                if("easysub".equalsIgnoreCase(order.getProvider())){
                    if(easySub==null)backoff(order,60,"渠道不可用，等待回查");
                    else {
                        String card=crypto.decrypt(order.getCardEnc());
                        String id=order.getUpstreamOrderId();
                        String secret=id==null || order.getSessionEnc()==null?null:crypto.decrypt(order.getSessionEnc());
                        applyUpstream(order,secret!=null && secret.startsWith("query:")
                                ?easySub.poll(card,id,secret.substring(6)):easySub.query(card,id));
                    }
                    continue;
                }
                if("liuli".equalsIgnoreCase(order.getProvider())){
                    if(liuli==null)backoff(order,60,"渠道不可用，等待回查");
                    else {
                        String card=crypto.decrypt(order.getCardEnc());
                        String taskId=order.getUpstreamOrderId();
                        if(taskId==null || taskId.isBlank()){
                            String session=order.getSessionEnc()==null?null:crypto.decrypt(order.getSessionEnc());
                            if(session==null){
                                markManual(order,"liuli 缺少任务编号且 Session 已丢失，请人工核验");
                                continue;
                            }
                            var prepared=liuli.prepare(card,session,order.getOrderNo());
                            repo.recordLiuliTask(order.getId(),prepared.upstreamId());
                            order.setUpstreamOrderId(prepared.upstreamId());
                            if(prepared.status()==cn.lkx.kami.provider.ChannelOrderStatus.RESERVED){
                                applyUpstream(order,liuli.confirm(prepared.upstreamId()));
                            }else{
                                applyUpstream(order,prepared);
                            }
                        }else{
                            var queried=liuli.query(card,taskId);
                            if(queried.status()==cn.lkx.kami.provider.ChannelOrderStatus.RESERVED){
                                queried=liuli.confirm(taskId);
                            }
                            applyUpstream(order,queried);
                        }
                    }
                    continue;
                }
                if("charles".equalsIgnoreCase(order.getProvider())) {
                    if(charles!=null) applyUpstream(order,charles.query(crypto.decrypt(order.getCardEnc()),order.getUpstreamOrderId()));
                    continue;
                }
                if(!"kami".equalsIgnoreCase(order.getProvider())) continue;
                String cardCode = crypto.decrypt(order.getCardEnc());
                if (order.getKamiOrderId() == null) {
                    reconcile(order, cardCode);
                } else if (limits.tryAcquire(RateLimitRegistry.ORDER_QUERY)) {
                    KamiDtos.OrderQueryResp resp = client.queryOrder(cardCode, order.getKamiOrderId());
                    handleKami(order,cardCode,resp == null ? null : resp.order());
                } else {
                    updater.retryKami(order, "结果未知，等待订单回查额度");
                }
            } catch (cn.lkx.kami.client.KamiException e) {
                if (e.getStatus() == 403 && e.getMessage() != null && e.getMessage().contains("卡密不匹配")) {
                    markManual(order, "上游订单与卡密不匹配，请人工核验");
                } else {
                    updater.retryKami(order, "订单回查暂不可用，禁止重复提交");
                }
            } catch (Exception e) {
                if ("kami".equalsIgnoreCase(order.getProvider())) updater.retryKami(order, "订单回查暂不可用，禁止重复提交");
                else backoff(order, 60, "订单回查暂不可用，禁止重复提交");
            }
        }
    }

    private void applyUpstream(Order order, cn.lkx.kami.provider.ChannelOrder upstream) {
        if(upstream!=null && upstream.upstreamId()==null && upstream.status()!=null
                && upstream.status()!=cn.lkx.kami.provider.ChannelOrderStatus.SUCCESS
                && OrderStatus.valueOf(upstream.status().name()).isTerminal()){
            markManual(order,"上游返回异常，请人工核验，禁止重复提交");return;
        }
        if(upstream==null || upstream.status()==null || upstream.upstreamId()==null || upstream.status()==cn.lkx.kami.provider.ChannelOrderStatus.SUBMIT_UNKNOWN){
            backoff(order,30,"尚未查到原单，继续回查");return;
        }
        if(order.getUpstreamOrderId()!=null && !order.getUpstreamOrderId().equals(upstream.upstreamId())){markManual(order,"上游订单编号不匹配，请人工核验");return;}
        if(upstream.emailMasked()!=null && order.getEmailMasked()!=null && !upstream.emailMasked().equalsIgnoreCase(order.getEmailMasked())){markManual(order,"充值账号不匹配，请人工核验");return;}
        var status=OrderStatus.valueOf(upstream.status().name());
        if(status==OrderStatus.FAILED || status==OrderStatus.UPDATE_REQUIRED) status=OrderStatus.MANUAL_REVIEW;
        if("easysub".equalsIgnoreCase(order.getProvider()) || "liuli".equalsIgnoreCase(order.getProvider()))
            repo.updateChannel(order.getId(),status,upstream.upstreamId(),null,order.getProvider().toLowerCase(java.util.Locale.ROOT));
        else repo.updateCharles(order.getId(),status,upstream.upstreamId(),null);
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
