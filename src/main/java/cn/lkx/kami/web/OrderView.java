package cn.lkx.kami.web;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;

/**
 * 对外订单视图。
 *
 * <p>刻意不包含：卡密明文、卡密密文、Session、上游 nonce。
 * nonce 只存在服务端，客户确认时由后端从库里取，前端拿不到也就无法伪造。
 * provider/providerName 标注 @JsonIgnore，对外仅通过 channelId 整数暴露渠道。
 */
public record OrderView(
        String orderNo,
        String status,
        String statusText,
        boolean terminal,
        String productName,
        String emailMasked,
        @JsonIgnore String kamiOrderNo,
        ConfirmationView confirmation,
        QueueView queue,
        String message,
        Instant createdAt,
        Instant updatedAt,
        Integer usdValue,
        String cardMasked,
        Instant completedAt,
        @JsonIgnore String provider,
        @JsonIgnore String providerName) {

    public record ConfirmationView(String kind, String warning, String requiredText, String expiresAt) {
    }

    public record QueueView(Boolean canStart, Boolean canStop, Integer intervalSeconds,
                            Boolean paidAckSupported, Boolean enabled) {
    }
}
