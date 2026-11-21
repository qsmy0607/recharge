package cn.lkx.kami.service;

import cn.lkx.kami.provider.Channel;
import cn.lkx.kami.provider.ChannelCard;
import cn.lkx.kami.provider.ChannelClient;
import cn.lkx.kami.provider.ChannelOrder;
import cn.lkx.kami.provider.ChannelRegistry;
import cn.lkx.kami.provider.ChannelSelection;
import cn.lkx.kami.provider.ChannelSession;
import org.springframework.stereotype.Service;

/** 三渠道统一业务入口；持久化仍由现有 OrderService 负责。 */
@Service
public final class ChannelOrderService {
    @org.springframework.beans.factory.annotation.Autowired private PlatformCards platformCards;
    private final ChannelRegistry registry;
    @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.domain.OrderRepository orders;
    @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.support.CryptoService crypto;
    @org.springframework.beans.factory.annotation.Autowired private CardInventory inventory;

    public ChannelOrderService(ChannelRegistry registry) {
        this.registry = registry;
    }

    public ChannelCard verifyCard(String channel,String cardCode){return platformCards.use(cardCode,raw->{var card=verifyRawCard(channel,raw);return new ChannelCard(card.productName(),card.status(),CardInventory.mask(cardCode),card.emailMasked(),card.rechargeStatus());});}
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
            return new ChannelCard(order.getProductName(),state,CardInventory.mask(cardCode),email,order.getStatus().name());
        }
        inventory.assertRechargeAllowed(cardCode);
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
        return platformCards.use(cardCode,raw->client(channel).verifySession(raw,sessionJson));
    }

    public ChannelOrder submit(String channel, String cardCode, String sessionJson) {
        throw new cn.lkx.kami.support.BizException(403,"Use persisted order API");
    }

    public ChannelOrder query(String channel, String cardCode, String upstreamOrderId) {
        return platformCards.use(cardCode,raw->client(channel).query(raw,null));
    }

    private ChannelClient client(String raw) {
        Channel channel = ChannelSelection.parse(raw);
        return registry.get(channel);
    }
}
