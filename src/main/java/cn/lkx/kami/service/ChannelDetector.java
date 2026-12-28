package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiClient;
import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.client.KamiException;
import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.ProductNames;
import cn.lkx.kami.support.RateLimitRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 渠道检测服务。
 * 优先使用库存绑定渠道；未绑定时逐渠道探测，多命中则停止（需人工确认）。
 * 任何第三方探测都在合作授权范围内使用，网络异常不能假装卡密不存在。
 */
@Service
public class ChannelDetector {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private cn.lkx.kami.provider.EasySubClient easySub;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private cn.lkx.kami.provider.LiuliClient liuli;
    private static final Logger log = LoggerFactory.getLogger(ChannelDetector.class);

    private final KamiClient kami;
    private final RateLimitRegistry limits;

    @Autowired(required = false)
    private CardInventory inventory;

    @Autowired(required = false)
    private cn.lkx.kami.provider.XiaoxinClient xiaoxinProvider;

    @Autowired(required = false)
    private cn.lkx.kami.provider.CharlesClient charlesProvider;

    public ChannelDetector(KamiClient kami, RateLimitRegistry limits) {
        this.kami = kami;
        this.limits = limits;
    }

    public Detection detect(String raw) {
        String cardCode = CardInventory.card(raw);
        if (!limits.tryAcquire(RateLimitRegistry.CARD_QUERY)) {
            throw new BizException(429, "检测过于频繁，请稍后重试");
        }
        if (inventory != null) {
            String bound = inventory.boundProvider(cardCode);
            if (bound != null) {
                try {
                    return validate(bound, cardCode, "inventory");
                } catch (RuntimeException e) {
                    if (rejectedCard(e)) throw new BizException(404, "卡密不正确，请检查后重新输入。");
                    throw e;
                }
            }
        }
        List<Detection> hits = new ArrayList<>();
        int rejected = 0;
        for (String channel : List.of("kami", "xiaoxin", "charles")) {
            try {
                hits.add(validate(channel, cardCode, "verified"));
            } catch (Exception e) {
                if (rejectedCard(e)) {
                    rejected++;
                } else {
                    log.warn("渠道探测异常 channel={} type={} msg={}", channel, e.getClass().getSimpleName(), e.getMessage());
                }
            }
        }
        if (hits.size() > 1) {
            throw new BizException(409, "多个渠道同时识别到该卡密，已停止自动充值，请联系管理员确认归属");
        }
        if (hits.isEmpty()) {
            if (rejected == 3) throw new BizException(404, "卡密不正确，请检查后重新输入。");
            if (rejected > 0) throw new BizException(503, "卡密不正确或暂时无法验证，请检查卡密是否完整；如确认无误，请稍后重试或联系管理员核验。");
            throw new BizException(503, "卡密验证服务暂不可用，请稍后重试或联系管理员。");
        }
        return hits.get(0);
    }

    private static boolean rejectedCard(Exception e) {
        int status = 0;
        if (e instanceof KamiException ke) status = ke.getStatus();
        else if (e instanceof BizException be) status = be.getStatus();
        if (status != 400 && status != 404 && status != 422) return false;
        String text = Objects.toString(e.getMessage(), "").toLowerCase(Locale.ROOT);
        return text.contains("卡密不存在") || text.contains("卡密不正确") || text.contains("卡密无效")
                || text.contains("无效卡密") || text.contains("卡密错误") || text.contains("卡密不合法")
                || text.contains("invalid card") || text.contains("card not found")
                || text.contains("invalid voucher") || text.contains("voucher not found");
    }

    private Detection validate(String channel, String cardCode, String source) {
        return switch (channel) {
            case "kami" -> validateKami(cardCode, source);
            case "xiaoxin" -> validateXiaoxin(cardCode, source);
            case "easysub" -> {
                if(easySub==null)throw new BizException(503,"EasySub 渠道未启用");
                var card=easySub.verifyCard(cardCode);
                yield new Detection(channel,"EasySub",CardInventory.mask(cardCode),card.productName(),card.status(),source);
            }
            case "liuli" -> {
                if(liuli==null)throw new BizException(503,"liuli 渠道未启用");
                var card=liuli.verifyCard(cardCode);
                yield new Detection(channel,"liuli",CardInventory.mask(cardCode),card.productName(),card.status(),source);
            }
            case "charles" -> validateCharles(cardCode, source);
            default -> throw new BizException(422, "未知渠道: " + channel);
        };
    }

    private Detection validateKami(String cardCode, String source) {
        KamiDtos.CardQueryResp r = kami.queryCard(cardCode);
        if (r == null || r.voucher() == null || r.voucher().productName() == null) {
            throw new BizException(502, "Kami 未返回有效卡密信息");
        }
        return new Detection("kami", "plus-88", CardInventory.mask(cardCode),
                r.voucher().productName(), r.voucher().status(), source);
    }

    private Detection validateXiaoxin(String cardCode, String source) {
        if (xiaoxinProvider == null) {
            throw new BizException(503, "Xiaoxin 渠道未启用");
        }
        cn.lkx.kami.provider.ChannelCard card = xiaoxinProvider.verifyCard(cardCode);
        return new Detection("xiaoxin", "北辰(十二点醒)", CardInventory.mask(cardCode),
                card.productName(), card.status(), source);
    }

    private Detection validateCharles(String cardCode, String source) {
        if (charlesProvider == null) {
            throw new BizException(503, "Charles 渠道未启用");
        }
        cn.lkx.kami.provider.ChannelCard card = charlesProvider.verifyCard(cardCode);
        return new Detection("charles", "Charles", CardInventory.mask(cardCode),
                card.productName(), card.status(), source);
    }

    public record Detection(String provider, String providerName, String masked,
                            String productName, String status, String source) {
        public Detection {
            productName = ProductNames.display(provider, productName);
        }
    }
}
