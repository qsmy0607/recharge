package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.Order;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.domain.OrderStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * 把上游订单快照落到本地，并算出下次轮询时间。
 *
 * <p>单一状态映射入口：worker 和前台操作（confirm / queue）都走这里，
 * 保证任何一条路径拿到的上游状态都按同一套规则解释。
 */
@Component
public class OrderUpdater {

    private static final Logger log = LoggerFactory.getLogger(OrderUpdater.class);

    private static final int DEFAULT_INTERVAL_SECONDS = 10;
    private static final int AWAITING_CONFIRMATION_INTERVAL_SECONDS = 60;

    private final OrderRepository repo;
    private final ObjectMapper mapper;
    private final int maxAttempts;

    public OrderUpdater(OrderRepository repo, ObjectMapper mapper, KamiProperties props) {
        this.repo = repo;
        this.mapper = mapper;
        this.maxAttempts = props.getPoll().getMaxAttempts();
    }

    public void apply(Order order, KamiDtos.Order upstream) {
        if (upstream == null) {
            if (order.getAttempts() + 1 > maxAttempts) {
                repo.updateStatus(order.getId(), OrderStatus.MANUAL_REVIEW,
                        "多次回查未收到有效订单，请人工核验，禁止重复提交", Instant.now().plusSeconds(86400));
                repo.clearSensitive(order.getId());
            } else {
                repo.touch(order.getId(), Instant.now().plusSeconds(30), "未收到有效订单，继续回查，禁止重复提交", order.getAttempts() + 1);
            }
            return;
        }

        if (order.getKamiOrderId() != null && !order.getKamiOrderId().equals(upstream.id())) {
            repo.updateStatus(order.getId(), OrderStatus.MANUAL_REVIEW,
                    "回查订单编号不一致，请人工核验，禁止重复提交", Instant.now().plusSeconds(86400));
            repo.clearSensitive(order.getId());
            return;
        }
        OrderStatus status = OrderStatus.fromUpstream(upstream.status());
        if (upstream.id() == null || upstream.id() <= 0) {
            status = OrderStatus.SUBMIT_UNKNOWN;
        }
        int attempts = order.getAttempts() + 1;
        String lastError = upstream.message();

        // 轮询次数超限仍未终结，说明上游卡住了，转人工而不是无限打上游
        if (!status.isTerminal() && attempts > maxAttempts) {
            status = OrderStatus.MANUAL_REVIEW;
            lastError = "轮询超过 " + maxAttempts + " 次仍未终结，已转人工核验";
            log.error("订单转人工 id={} attempts={}", order.getId(), attempts);
        }

        repo.updateFromUpstream(
                order.getId(),
                status,
                upstream.id(),
                upstream.orderNo(),
                upstream.emailMasked(),
                toJson(upstream.confirmation()),
                toJson(upstream.queue()),
                lastError,
                nextPollAt(status, upstream.queue()),
                attempts);

        if (status.isTerminal()) {
            // 终态后 Session 没有保留价值，立刻抹掉
            repo.clearSensitive(order.getId());
            log.info("订单终结 id={} status={}", order.getId(), status);
        }
    }

    private Instant nextPollAt(OrderStatus status, KamiDtos.Queue queue) {
        int seconds = status == OrderStatus.AWAITING_CONFIRMATION
                ? AWAITING_CONFIRMATION_INTERVAL_SECONDS
                : (queue != null && queue.intervalSeconds() != null
                   ? queue.intervalSeconds()
                   : DEFAULT_INTERVAL_SECONDS);
        seconds = Math.max(5, Math.min(seconds, 300));
        return Instant.now().plusSeconds(seconds);
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            log.warn("上游附加信息序列化失败，已忽略：{}", e.getMessage());
            return null;
        }
    }
}
