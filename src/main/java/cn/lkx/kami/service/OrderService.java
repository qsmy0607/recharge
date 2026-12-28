package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiClient;
import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.Order;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import cn.lkx.kami.support.Ids;
import cn.lkx.kami.support.ProductNames;
import cn.lkx.kami.support.RateLimitRegistry;
import cn.lkx.kami.web.OrderView;
import cn.lkx.kami.web.PublicMessages;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;

/**
 * 对外业务编排。
 *
 * <p>两条铁律：
 * 1. 一张卡一辈子只对应本地一条订单（card_hash 唯一索引），并发重复提交靠数据库兜底。
 * 2. 提交走 worker 异步执行，前台请求只建单，绝不在这里同步打上游 ——
 *    submit 只有 10 次/分钟，同步调必炸。
 */
@Service
public class OrderService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private cn.lkx.kami.provider.EasySubClient easySub;

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository repo;
    private final KamiClient client;
    private final CryptoService crypto;
    private final RateLimitRegistry limits;
    private final OrderUpdater updater;
    private final ObjectMapper mapper;
    private final int sessionMaxBytes;

    @Autowired(required = false)
    private ChannelDetector detector;
    @Autowired private PlatformCards platformCards;
    @Autowired(required=false) private RechargeHistory rechargeHistory;
    @Autowired private ChannelOrderService channelOrders;
    @Autowired(required=false) private cn.lkx.kami.provider.CharlesClient charles;

    public OrderService(OrderRepository repo, KamiClient client, CryptoService crypto,
                        RateLimitRegistry limits, OrderUpdater updater, ObjectMapper mapper,
                        KamiProperties props) {
        this.repo = repo;
        this.client = client;
        this.crypto = crypto;
        this.limits = limits;
        this.updater = updater;
        this.mapper = mapper;
        this.sessionMaxBytes = props.getSessionMaxBytes();
    }

    // ---------------------------------------------------------------- 卡密查询

    public KamiDtos.Voucher queryCard(String rawCardCode) {
        String cardCode = normalizeCard(rawCardCode);
        // 通过 ChannelDetector 识别渠道，返回统一卡密信息
        if (platformCards != null) {
            var c = channelOrders.verifyCard("charles",cardCode);
            return new KamiDtos.Voucher(c.masked(), c.productName(), c.status());
        }
        if (detector != null) {
            ChannelDetector.Detection d = detector.detect(cardCode);
            return new KamiDtos.Voucher(d.masked(), d.productName(), d.status());
        }
        KamiDtos.CardQueryResp resp = queryCardWithLimit(cardCode);
        if (resp.voucher() == null) {
            throw new BizException(422, "卡密查询失败，请确认卡密是否正确");
        }
        return resp.voucher();
    }

    // ------------------------------------------------------------ Session 校验

    /**
     * 只解析、不提交。返回的账号预览含完整邮箱，属于敏感数据，
     * 只能展示给正在操作的这个客户自己。
     */
    public KamiDtos.Preview verifySession(String rawCardCode, String rawSession) {
        String cardCode = normalizeCard(rawCardCode);
        String session = normalizeSession(rawSession);
        if(platformCards!=null){var preview=channelOrders.verifySession("charles",cardCode,session);return new KamiDtos.Preview(preview.email(),preview.accountId(),preview.planType(),null,true);}


        requireLimit(RateLimitRegistry.SESSION_VERIFY);
        KamiDtos.SessionVerifyResp resp = client.verifySession(cardCode, session);
        if (resp.preview() == null) {
            throw new BizException(422, "Session 校验失败，请确认复制是否完整");
        }
        String product = resp.voucher() == null ? "-" : resp.voucher().productName();
        log.info("Session 校验通过 商品={} 账号邮箱已隐藏", product);
        return resp.preview();
    }

    // ---------------------------------------------------------------- 建单

    public OrderView create(String rawCardCode,String rawSession) {
        var checks = new java.util.HashMap<PlatformCards.MappedCard,cn.lkx.kami.provider.ChannelCard>();
        java.util.function.Function<PlatformCards.MappedCard,cn.lkx.kami.provider.ChannelCard> verify =
                card -> checks.computeIfAbsent(card, c -> channelOrders.verifyRawCard(c.provider(), c.upstreamCode()));
        return RedemptionFifo.trace("create",()->platformCards.forRedemption(rawCardCode, verify,
                card -> createMapped(card,rawSession,rawCardCode,verify)));
    }

    private OrderView createMapped(PlatformCards.MappedCard mapping, String rawSession, String platformCode,
            java.util.function.Function<PlatformCards.MappedCard,cn.lkx.kami.provider.ChannelCard> verify) {
        String provider=mapping.provider();
        String rawCardCode=mapping.upstreamCode();
        Integer usdValue=mapping.usdValue();
        String cardCode = normalizeCard(rawCardCode);
        String session = normalizeSession(rawSession);
        String cardHash = crypto.fingerprint(cardCode);

        Optional<Order> found = repo.findByCardHash(cardHash);
        if (found.isPresent()) {
            if(!provider.equalsIgnoreCase(found.get().getProvider())) throw new BizException(409,"Order channel mismatch");
            return toView(found.get());
        }

        if (usdValue == null || !java.util.Set.of(20,100,200,500).contains(usdValue))
            throw new BizException(409, "套餐额度待核实，请联系客服");
        var card=verify.apply(mapping);
        String productName=card.productName();
        String voucherStatus=card.status();
        if (!"available".equalsIgnoreCase(voucherStatus)) {
            throw new BizException(409, describeVoucherStatus(voucherStatus));
        }

        ProductNames.checkDenomination(provider,productName,usdValue);
        if ("charles".equals(provider)) productName=ProductNames.display(provider,productName);
        cn.lkx.kami.provider.ChannelSession preview;
        if("easysub".equals(provider)){
            if(easySub==null)throw new BizException(503,"EasySub 渠道未启用");
            if(easySub.hasOrderAfterVerification(cardCode))throw new BizException(409,"上游卡已有订单");
            var prepared=easySub.prepare(cardCode,session);
            preview=prepared.preview();
            session=prepared.payload();
        }else preview=channelOrders.verifyRawSession(provider,cardCode,session);
        ChannelOrderService.checkExistingPlus(provider,rawSession,preview);
        Instant now = Instant.now();
        Order order = new Order();
        order.setProvider(provider);
        order.setUsdValue(usdValue);
        order.setEmailMasked(preview.email());
        order.setOrderNo(Ids.newOrderNo());
        order.setCardHash(cardHash);
        order.setCardEnc(crypto.encrypt(cardCode));
        order.setSessionEnc(crypto.encrypt(session));
        order.setProductName(productName);
        order.setStatus(OrderStatus.PENDING_SUBMIT);
        order.setAttempts(0);
        order.setCreatedAt(now);
        order.setUpdatedAt(now);
        order.setNextPollAt(now);

        try {
            repo.insert(order);
        } catch (DuplicateKeyException e) {
            return repo.findByCardHash(cardHash).map(this::toView)
                    .orElseThrow(() -> new BizException(409, "订单创建冲突，请重试"));
        }

        if(rechargeHistory!=null)rechargeHistory.created(order.getId(),platformCode,preview.email());

        log.info("建单 id={} provider={} status={}", order.getId(), provider, order.getStatus());
        return toView(order);
    }

    // ---------------------------------------------------------------- 查询

    public OrderView find(String orderNo) {
        return toView(load(orderNo));
    }

    // ------------------------------------------------------------ 风险确认

    public OrderView confirm(String orderNo, boolean accepted, String ackText) {
        Order order = load(orderNo);
        if (!"kami".equalsIgnoreCase(order.getProvider())) throw new BizException(409,"This operation is only supported for Kami orders");
        if (order.getStatus() != OrderStatus.AWAITING_CONFIRMATION) {
            throw new BizException(409, "当前订单状态无需确认");
        }
        if (order.getKamiOrderId() == null) {
            throw new BizException(409, "订单缺少上游编号，请稍后重试");
        }

        KamiDtos.Confirmation confirmation = parse(order.getConfirmation(), KamiDtos.Confirmation.class);
        if (confirmation == null || confirmation.nonce() == null || confirmation.nonce().isBlank()) {
            throw new BizException(409, "确认凭证缺失，请稍后重试");
        }

        String required = confirmation.requiredText() == null ? "" : confirmation.requiredText();
        String ack = ackText == null ? "" : ackText;
        if (accepted && !required.isEmpty() && !required.equals(ack)) {
            throw new BizException(422, "请完整输入确认文字：" + required);
        }

        requireLimit(RateLimitRegistry.CONFIRM);
        String cardCode = crypto.decrypt(order.getCardEnc());
        claimOperation(order);
        try {
            KamiDtos.OrderQueryResp resp = client.confirm(
                    cardCode, order.getKamiOrderId(), accepted, confirmation.nonce(), ack);
            updater.apply(order, resp == null ? null : resp.order());
        } catch (Exception e) {
            // 确认结果未知：回查，不重发
            log.warn("确认结果未知，改为回查 id={}", order.getId());
            refreshQuietly(order, cardCode);
        }
        return toView(load(orderNo));
    }

    // ---------------------------------------------------------------- 排队

    public OrderView queue(String orderNo, boolean enabled, boolean ackPaid) {
        Order order = load(orderNo);
        if (!"kami".equalsIgnoreCase(order.getProvider())) throw new BizException(409,"This operation is only supported for Kami orders");
        if (order.getKamiOrderId() == null) {
            throw new BizException(409, "订单尚未提交，无法操作排队");
        }

        KamiDtos.Queue queue = parse(order.getQueueState(), KamiDtos.Queue.class);
        if (order.getStatus().isTerminal() || order.getStatus() == OrderStatus.SUBMIT_UNKNOWN
                || queue == null || (enabled ? !Boolean.TRUE.equals(queue.canStart())
                : !Boolean.TRUE.equals(queue.canStop()))) {
            throw new BizException(409, "当前订单不允许操作排队，请先查询订单");
        }
        Boolean upstreamAckPaid = enabled && Boolean.TRUE.equals(queue.paidAckSupported()) ? ackPaid : null;

        requireLimit(RateLimitRegistry.QUEUE);
        String cardCode = crypto.decrypt(order.getCardEnc());
        claimOperation(order);
        try {
            KamiDtos.OrderQueryResp resp = client.queue(cardCode, order.getKamiOrderId(), enabled, upstreamAckPaid);
            updater.apply(order, resp == null ? null : resp.order());
        } catch (Exception e) {
            log.warn("排队操作结果未知，改为回查 id={}", order.getId());
            refreshQuietly(order, cardCode);
        }
        return toView(load(orderNo));
    }

    // ---------------------------------------------------------------- 工具

    public OrderView toView(Order order) {
        KamiDtos.Confirmation c = parse(order.getConfirmation(), KamiDtos.Confirmation.class);
        KamiDtos.Queue q = parse(order.getQueueState(), KamiDtos.Queue.class);

        OrderView.ConfirmationView cv = c == null ? null
                : new OrderView.ConfirmationView(c.kind(), c.warning(), c.requiredText(), c.expiresAt());
        OrderView.QueueView qv = q == null ? null
                : new OrderView.QueueView(q.canStart(), q.canStop(), q.intervalSeconds(), q.paidAckSupported(), q.enabled());

        String provider = order.getProvider() == null ? "kami" : order.getProvider();
        String providerName = switch (provider) {
            case "easysub" -> "EasySub";
            case "liuli" -> "liuli";
            case "charles" -> "Charles";
            case "xiaoxin" -> "北辰(十二点醒)";
            default -> "plus-88";
        };

        Integer usdValue = order.getUsdValue();
        if (usdValue == null && platformCards != null && order.getCardHash() != null) {
            usdValue = platformCards.denominationForOrder(order.getCardHash());
        }
        String cardMasked;
        try {
            String card=crypto.decrypt(order.getCardEnc());
            cardMasked=card==null?"—":CardInventory.mask(card);
        } catch(RuntimeException unavailable) {
            cardMasked="—";
        }
        Instant completedAt=order.getStatus()==OrderStatus.SUCCESS
                ?(rechargeHistory==null?order.getUpdatedAt():rechargeHistory.succeededAt(order.getId()).orElse(order.getUpdatedAt()))
                :null;
        return new OrderView(
                order.getOrderNo(),
                order.getStatus().name(),
                order.getStatus().getText(),
                order.getStatus().isTerminal(),
                ProductNames.display(provider, order.getProductName()),
                order.getEmailMasked(),
                order.getKamiOrderNo(),
                cv,
                qv,
                PublicMessages.clean(order.getLastError()),
                order.getCreatedAt(),
                order.getUpdatedAt(),
                usdValue,
                cardMasked,
                completedAt,
                provider,
                providerName);
    }

    private void claimOperation(Order order) {
        if (!repo.claimOperation(order.getId(), order.getStatus(), Instant.now().plusSeconds(60))) {
            throw new BizException(409, "订单状态已变化，请先查询，勿重复操作");
        }
        order.setStatus(OrderStatus.SUBMIT_UNKNOWN);
    }

    private void refreshQuietly(Order order, String cardCode) {
        if (!limits.tryAcquire(RateLimitRegistry.CARD_QUERY)) {
            return;
        }
        try {
            KamiDtos.CardQueryResp resp = client.queryCard(cardCode);
            updater.apply(order, resp == null ? null : resp.order());
        } catch (Exception e) {
            log.warn("结果回查暂不可用 类型={}", e.getClass().getSimpleName());
            repo.touch(order.getId(), Instant.now().plusSeconds(30), "结果未知，等待卡密回查", order.getAttempts() + 1);
        }
    }

    private KamiDtos.CardQueryResp queryCardWithLimit(String cardCode) {
        requireLimit(RateLimitRegistry.CARD_QUERY);
        return client.queryCard(cardCode);
    }

    private void requireLimit(String route) {
        if (limits.tryAcquire(route)) {
            return;
        }
        long waitSeconds = Math.max(1, limits.waitMillis(route) / 1000);
        throw new BizException(429, "请求过于频繁，请 " + waitSeconds + " 秒后重试");
    }

    private Order load(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new BizException(422, "订单号不能为空");
        }
        if (orderNo.trim().matches("L[0-9]{20}")) {
            throw new BizException(409, "旧订单凭据已停用，请使用原卡密重新获取订单");
        }
        return repo.findByOrderNo(orderNo.trim())
                .orElseThrow(() -> new BizException(404, "订单不存在"));
    }

    private String normalizeCard(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new BizException(422, "请填写卡密");
        }
        if (value.length() > 64 || !value.matches("[A-Za-z0-9_-]+")) {
            throw new BizException(422, "卡密格式不正确");
        }
        return value;
    }

    private String normalizeSession(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new BizException(422, "请粘贴完整的 Session JSON");
        }
        int bytes = value.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > sessionMaxBytes) {
            throw new BizException(413, "Session 数据过大（" + bytes + " 字节），上限 " + sessionMaxBytes + " 字节");
        }
        try {
            mapper.readTree(value);
        } catch (Exception e) {
            throw new BizException(422, "Session 不是合法的 JSON，请确认复制完整");
        }
        return value;
    }

    private String describeVoucherStatus(String status) {
        String s = status == null ? "" : status.toLowerCase();
        return switch (s) {
            case "success" -> "该卡密已完成兑换";
            case "manual_review" -> "该卡密订单正在人工核验中，请联系客服";
            case "disabled", "reclaimed", "replaced" -> "该卡密已失效，无法继续使用";
            case "update_required" -> "该卡密需要更换，请联系管理员处理";
            case "reserved", "submitted", "processing", "awaiting_confirmation" -> "该卡密已有进行中的订单，请查询原订单";
            default -> "该卡密当前不可用（状态：" + status + "）";
        };
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    private <T> T parse(String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return mapper.readValue(json, type);
        } catch (Exception e) {
            return null;
        }
    }
}
