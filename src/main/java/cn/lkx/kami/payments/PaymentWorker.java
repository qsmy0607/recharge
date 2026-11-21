package cn.lkx.kami.payments;

import cn.lkx.kami.service.ChannelDetector;
import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.concurrent.locks.ReentrantLock;

@Component
public class PaymentWorker {
    private static final Logger log = LoggerFactory.getLogger(PaymentWorker.class);
    private final ReentrantLock allocationLock = new ReentrantLock();
    private final PaymentService payments;
    private final ChannelDetector detector;
    private final CryptoService crypto;

    @Value("${kami.poll.enabled:true}")
    private boolean enabled = true;

    public PaymentWorker(PaymentService payments, ChannelDetector detector, CryptoService crypto) {
        this.payments = payments;
        this.detector = detector;
        this.crypto = crypto;
    }

    @Scheduled(fixedDelayString = "${kami.payment-poll-delay:10000}")
    public void tick() {
        process(false);
    }

    @EventListener(PaymentService.PaidEvent.class)
    public void onPaid(PaymentService.PaidEvent event) {
        log.info("收到到账事件 orderNo={}", event.orderNo());
        process(true);
    }

    private void process(boolean waitForCurrent) {
        if (!enabled) return;
        boolean locked;
        if (waitForCurrent) {
            try {
                allocationLock.lockInterruptibly();
                locked = true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        } else {
            locked = allocationLock.tryLock();
            if (!locked) return;
        }
        try {
            outer:
            for (PaymentService.Waiting order : payments.waiting()) {
                HashSet<String> unavailable = new HashSet<>();
                for (PaymentService.Candidate card : payments.candidates(order)) {
                    if (unavailable.contains(card.provider())) continue;
                    try {
                        String cardCode = crypto.decrypt(card.encrypted());
                        ChannelDetector.Detection result = detector.detect(cardCode);
                        if (!card.provider().equals(result.provider())) {
                            unavailable.add(card.provider());
                            continue;
                        }
                        if (!("available".equalsIgnoreCase(result.status()) || "unused".equalsIgnoreCase(result.status()))) continue;
                        if (!ProductKinds.matchesPlan(order.expectedProduct(), result.productName())) continue;
                        if (payments.assign(order, card)) continue outer;
                    } catch (BizException e) {
                        if (e.getStatus() == 429) continue outer;
                        if (e.getStatus() == 404 || e.getStatus() == 422) continue;
                        unavailable.add(card.provider());
                    } catch (Exception e) {
                        log.warn("分配卡密异常 provider={} type={}", card.provider(), e.getClass().getSimpleName());
                        unavailable.add(card.provider());
                    }
                }
            }
        } catch (Exception e) {
            log.error("支付分配阶段异常 type={}", e.getClass().getSimpleName());
        } finally {
            allocationLock.unlock();
        }
    }
}
