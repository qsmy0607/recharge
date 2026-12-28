package cn.lkx.kami.service;

import cn.lkx.kami.provider.Channel;
import cn.lkx.kami.provider.ChannelCard;
import cn.lkx.kami.provider.ChannelClient;
import cn.lkx.kami.provider.ChannelOrder;
import cn.lkx.kami.provider.ChannelRegistry;
import cn.lkx.kami.provider.ChannelSelection;
import cn.lkx.kami.provider.ChannelSession;
import org.springframework.stereotype.Service;
import cn.lkx.kami.support.RateLimitRegistry;
import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.ProductNames;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/** 三渠道统一业务入口；持久化仍由现有 OrderService 负责。 */
@Service
public final class ChannelOrderService {
    @org.springframework.beans.factory.annotation.Autowired private PlatformCards platformCards;
    private final ChannelRegistry registry;
    @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.domain.OrderRepository orders;
    @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.support.CryptoService crypto;
    @org.springframework.beans.factory.annotation.Autowired private RechargeHistory rechargeHistory;
    @org.springframework.beans.factory.annotation.Autowired private CardInventory inventory;
    @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.client.KamiClient kami;
    @org.springframework.beans.factory.annotation.Autowired private RateLimitRegistry limits;

    public ChannelOrderService(ChannelRegistry registry) {
        this.registry = registry;
    }

    public ChannelCard verifyCard(String channel,String cardCode){
        var checks=new java.util.HashMap<PlatformCards.MappedCard,ChannelCard>();
        java.util.function.Function<PlatformCards.MappedCard,ChannelCard> verify =
                c -> checks.computeIfAbsent(c, key -> verifyRawCard(key.provider(),key.upstreamCode()));
        return RedemptionFifo.trace("verify",()->platformCards.forRedemption(cardCode,verify, mapping -> {
        var card = verify.apply(mapping);
        if ("available".equalsIgnoreCase(card.status()))
            ProductNames.checkDenomination(mapping.provider(),card.productName(),mapping.usdValue());
        return new ChannelCard("charles".equals(mapping.provider()) ? ProductNames.display(mapping.provider(),card.productName()) : card.productName(), card.status(), CardInventory.mask(cardCode),
            card.emailMasked(), card.rechargeStatus(), mapping.usdValue(), card.completedAt(),"easysub".equals(mapping.provider()),allowsExistingPlus(mapping.provider()));
    }));}
    public ChannelCard verifyRawCard(String channel, String cardCode) {
        cardCode=CardInventory.card(cardCode);
        Channel selected=ChannelSelection.parse(channel);
        var local=orders.findByCardHash(crypto.fingerprint(cardCode));
        if(local.isPresent()) {
            var order=local.get();
            if(!selected.name().equalsIgnoreCase(order.getProvider()))throw new cn.lkx.kami.support.BizException(409,"Card belongs to another channel");
            String state=order.getStatus()==cn.lkx.kami.domain.OrderStatus.SUCCESS?"used":order.getStatus().name().toLowerCase(java.util.Locale.ROOT);
            String email=order.getEmailMasked();
            if(email!=null&&email.contains("@")){int at=email.indexOf('@');email=email.substring(0,Math.min(2,at))+"***"+email.substring(at);}
            Integer usd=order.getUsdValue()==null?platformCards.denominationForOrder(order.getCardHash()):order.getUsdValue();
            Instant completed=order.getStatus()==cn.lkx.kami.domain.OrderStatus.SUCCESS
                    ?(rechargeHistory==null?order.getUpdatedAt():rechargeHistory.succeededAt(order.getId()).orElse(order.getUpdatedAt()))
                    :null;
            return new ChannelCard(order.getProductName(),state,CardInventory.mask(cardCode),email,
                    order.getStatus().name(),usd,completed);
        }
        inventory.assertRechargeAllowed(cardCode);
        if(selected==Channel.KAMI){
            requireKamiLimit(RateLimitRegistry.CARD_QUERY);
            var result=kami.queryCard(cardCode);
            if(result==null||result.voucher()==null)throw new cn.lkx.kami.support.BizException(422,"Kami card unavailable");
            var voucher=result.voucher();
            var order=result.order();
            if(order!=null && "available".equalsIgnoreCase(order.status()))
                throw new BizException(409,"上游已有订单，请核实");
            Instant completed=order==null?null:parseUpstreamTime(order.completedAt());
            return new ChannelCard(voucher.productName(),order==null?voucher.status():order.status(),voucher.masked(),
                    order==null?null:order.emailMasked(),order==null?null:order.status(),null,completed);
        }
        ChannelClient adapter=client(channel);
        ChannelCard card=adapter.verifyCard(cardCode);
        if(adapter.channel()==Channel.CHARLES && "used".equals(card.status())) {
            try {
                ChannelOrder order=adapter.query(cardCode,null);
                String email=order.emailMasked();
                if(email!=null && email.contains("@")) {
                    int at=email.indexOf('@');
                    email=email.substring(0,Math.min(2,at))+"***"+email.substring(at);
                } else {email=null;}
                return new ChannelCard(card.productName(),card.status(),card.masked(),email,order.status().name());
            } catch(RuntimeException unavailable) {
                // A lookup failure must not turn a known used card into an available card.
                return card;
            }
        }
        return card;
    }

    public ChannelSession verifySession(String channel, String cardCode, String sessionJson) {
        return platformCards.useMapped(cardCode,(provider,raw)->{
            var preview=verifyRawSession(provider,raw,sessionJson);
            checkExistingPlus(provider,sessionJson,preview);
            return preview;
        });
    }

    private static final com.fasterxml.jackson.databind.ObjectReader SESSION_READER =
        new com.fasterxml.jackson.databind.ObjectMapper().reader();

    static boolean allowsExistingPlus(String provider) {
        return "kami".equalsIgnoreCase(provider);
    }

    static void checkExistingPlus(String provider,String session,ChannelSession preview) {
        if (allowsExistingPlus(provider)) return;
        boolean plus=preview!=null && "plus".equalsIgnoreCase(preview.planType());
        // Some adapters return no plan. Apply the same local check as the redemption page.
        if (!plus && session!=null) {
            try {
                var account=SESSION_READER.readTree(session).path("account");
                String plan=account.path("plan_type").asText("");
                plus="plus".equalsIgnoreCase(plan.isEmpty()?account.path("planType").asText(""):plan);
            } catch (java.io.IOException ignored) {
                // Session validity remains the adapter's responsibility.
            }
        }
        if (plus) throw new BizException(409,"当前账号已是 Plus，无法充值");
    }

    public ChannelSession verifyRawSession(String provider,String raw,String sessionJson) {
        if (!"kami".equalsIgnoreCase(provider)) return client(provider).verifySession(raw,sessionJson);
        if (sessionJson == null || sessionJson.getBytes(StandardCharsets.UTF_8).length > 128 * 1024)
            throw new BizException(413,"Session exceeds 128 KiB");
        requireKamiLimit(RateLimitRegistry.SESSION_VERIFY);
        var result=kami.verifySession(raw,sessionJson);
        if(result==null||result.preview()==null)throw new cn.lkx.kami.support.BizException(422,"Kami session verification failed");
        var preview=result.preview();
        return new ChannelSession(preview.email(),preview.accountId(),preview.planType());
    }

    public ChannelOrder submit(String channel, String cardCode, String sessionJson) {
        throw new cn.lkx.kami.support.BizException(403,"Use persisted order API");
    }

    public ChannelOrder query(String channel, String cardCode, String upstreamOrderId) {
        return platformCards.useMapped(cardCode,(provider,raw)->{
            var result=client(provider).query(raw,"liuli".equals(provider)?upstreamOrderId:null);
            if("easysub".equals(provider) || "liuli".equals(provider))
                return new ChannelOrder(result.upstreamId(),result.upstreamOrderNo(),result.status(),null);
            return result;
        });
    }

    private void requireKamiLimit(String route) {
        if (!limits.tryAcquire(route)) throw new BizException(429,"Kami request limit reached");
    }

    private static Instant parseUpstreamTime(String value) {
        if(value==null||value.isBlank())return null;
        try{return java.time.OffsetDateTime.parse(value).toInstant();}
        catch(java.time.format.DateTimeParseException invalid){return null;}
    }

    private ChannelClient client(String raw) {
        Channel channel = ChannelSelection.parse(raw);
        return registry.get(channel);
    }
}
