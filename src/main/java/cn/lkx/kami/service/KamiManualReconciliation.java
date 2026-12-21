package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiClient;
import cn.lkx.kami.domain.Order;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import cn.lkx.kami.support.RateLimitRegistry;

import java.time.Instant;
import java.util.Set;

@Service
public class KamiManualReconciliation {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(KamiManualReconciliation.class);
    private final OrderRepository orders;
    private final KamiClient kami;
    private final CryptoService crypto;
    @Autowired private RateLimitRegistry limits;
    @Value("${kami.reconcile.fixed-delay:300000}") private long reconcileDelayMillis;

    public KamiManualReconciliation(OrderRepository orders, KamiClient kami, CryptoService crypto) {
        this.orders = orders;
        this.kami = kami;
        this.crypto = crypto;
    }

    public record Result(String orderNo, String status, long verifiedUpstreamOrderId,
                         String matchedAccount, Instant upstreamCompletedAt, Instant verifiedAt) {}

    public Result confirmSuccess(String orderNo, String actor) {
        if (orderNo == null || orderNo.isBlank()
                || actor == null || actor.isBlank()) {
            throw new BizException(422, "缺少本站订单号或管理员身份");
        }
        Order local = orders.findByOrderNo(orderNo.trim())
                .orElseThrow(() -> new BizException(404, "本站充值订单不存在"));
        if (!"kami".equalsIgnoreCase(local.getProvider())) {
            throw new BizException(409, "该订单不属于 Kami 渠道");
        }
        if (!Set.of(OrderStatus.FAILED, OrderStatus.MANUAL_REVIEW, OrderStatus.SUBMIT_UNKNOWN)
                .contains(local.getStatus())) {
            throw new BizException(409, "只有失败或待核验的 Kami 订单可以人工确认");
        }

        String cardCode = crypto.decrypt(local.getCardEnc());
        var response = kami.queryCard(cardCode);
        var upstream = response == null ? null : response.order();
        if (upstream == null) throw new BizException(409, "Kami 卡查询未返回关联订单，本站状态未修改");
        if (upstream.id() == null || upstream.id() <= 0
                || !"success".equalsIgnoreCase(upstream.status())) {
            throw new BizException(409, "Kami 当前查询到的订单状态为 "
                    + (upstream.status() == null ? "未知" : upstream.status()) + "，本站状态未修改");
        }
        String expectedAccount = local.getEmailMasked();
        String actualAccount = upstream.emailMasked();
        if (!accountsMatch(expectedAccount, actualAccount)) {
            throw new BizException(409, "Kami 返回的充值账号与本站订单不一致，本站状态未修改");
        }

        Instant verifiedAt = Instant.now();
        Instant upstreamCompletedAt=parseUpstreamTime(upstream.completedAt());
        if(upstreamCompletedAt==null)upstreamCompletedAt=parseUpstreamTime(upstream.updatedAt());
        if(upstreamCompletedAt==null)upstreamCompletedAt=verifiedAt;
        if (!orders.confirmKamiSuccess(local.getId(), local.getStatus(), upstream.id(),
                upstream.orderNo(), crypto.encrypt(actualAccount), actor, upstreamCompletedAt, verifiedAt)) {
            throw new BizException(409, "订单状态已变化，请刷新记录后重试");
        }
        return new Result(local.getOrderNo(), OrderStatus.SUCCESS.name(), upstream.id(), actualAccount,
                upstreamCompletedAt, verifiedAt);
    }

    @Scheduled(fixedDelayString = "${kami.reconcile.fixed-delay:300000}")
    public void reconcileFailedOrders() {
        Instant now=Instant.now();
        for(Order order:orders.findDueKamiReconciliation(now,20)){
            if(!orders.claimKamiReconciliation(order.getId(),now.plusMillis(reconcileDelayMillis)))continue;
            if(!limits.tryAcquire(RateLimitRegistry.CARD_QUERY))continue;
            try{
                confirmSuccess(order.getOrderNo(),"system:auto-kami-reconcile");
            }catch(BizException expectedNotReady){
                // Most failures are not yet reconciled. Recheck them on the next scheduled pass.
            }catch(RuntimeException upstreamUnavailable){
                log.warn("Kami automatic reconciliation deferred orderId={} errorType={}",
                        order.getId(),upstreamUnavailable.getClass().getSimpleName());
            }
        }
    }

    private static Instant parseUpstreamTime(String value) {
        if(value==null||value.isBlank())return null;
        try{return java.time.OffsetDateTime.parse(value).toInstant();}
        catch(java.time.format.DateTimeParseException ignored){return null;}
    }

    static boolean accountsMatch(String expected, String actual) {
        if (expected == null || actual == null) return false;
        String[] left=expected.trim().toLowerCase(java.util.Locale.ROOT).split("@",2);
        String[] right=actual.trim().toLowerCase(java.util.Locale.ROOT).split("@",2);
        if(left.length!=2||right.length!=2||!left[1].equals(right[1]))return false;
        return compatibleLocalPart(left[0],right[0])||compatibleLocalPart(right[0],left[0]);
    }

    private static boolean compatibleLocalPart(String pattern,String value) {
        int first=pattern.indexOf('*');
        if(first<0)return pattern.equals(value);
        String prefix=pattern.substring(0,first);
        String suffix=pattern.substring(pattern.lastIndexOf('*')+1);
        return value.length()>prefix.length()+suffix.length()
                && value.startsWith(prefix)&&value.endsWith(suffix);
    }
}
