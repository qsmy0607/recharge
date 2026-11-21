package cn.lkx.kami.support;

import cn.lkx.kami.config.KamiProperties;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 各上游 route 的限流器注册表。key 与 KamiClient 的方法一一对应。
 */
@Component
public class RateLimitRegistry {

    public static final String CARD_QUERY = "card-query";
    public static final String SESSION_VERIFY = "session-verify";
    public static final String SUBMIT = "submit";
    public static final String ORDER_QUERY = "order-query";
    public static final String CONFIRM = "confirm";
    public static final String QUEUE = "queue";

    private final Map<String, SlidingWindowLimiter> limiters;

    public RateLimitRegistry(KamiProperties props) {
        KamiProperties.Limits l = props.getLimits();
        this.limiters = Map.of(
                CARD_QUERY, new SlidingWindowLimiter(l.getCardQuery()),
                SESSION_VERIFY, new SlidingWindowLimiter(l.getSessionVerify()),
                SUBMIT, new SlidingWindowLimiter(l.getSubmit()),
                ORDER_QUERY, new SlidingWindowLimiter(l.getOrderQuery()),
                CONFIRM, new SlidingWindowLimiter(l.getConfirm()),
                QUEUE, new SlidingWindowLimiter(l.getQueue())
        );
    }

    public boolean tryAcquire(String route) {
        SlidingWindowLimiter limiter = limiters.get(route);
        return limiter == null || limiter.tryAcquire();
    }

    public long waitMillis(String route) {
        SlidingWindowLimiter limiter = limiters.get(route);
        return limiter == null ? 0L : limiter.waitMillis();
    }
}
