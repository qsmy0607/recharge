package cn.lkx.kami.domain;

import java.time.Instant;

/**
 * 订单实体。
 *
 * <p>刻意不实现 toString()：默认的 Object.toString 只输出类名+hashCode，
 * 这样任何日志打印都不会意外泄漏卡密密文或 Session 密文。
 * 如果后续加了 Lombok，禁止在本类上使用 @Data / @ToString。
 */
public class Order {

    private long id;
    private String orderNo;
    private String cardHash;
    private Integer usdValue;

    public Integer getUsdValue() { return usdValue; }
    public void setUsdValue(Integer usdValue) { this.usdValue = usdValue; }

    private String provider = "kami";
    private byte[] cardEnc;
    private byte[] sessionEnc;
    private String productName;
    private String emailMasked;
    private OrderStatus status;
    private Long kamiOrderId;
    private String kamiOrderNo;
    private String upstreamOrderId;
    private String upstreamOrderNo;
    private String confirmation;
    private String queueState;
    private int attempts;
    private int kamiAutoRetryCount;
    private Long kamiVerifiedOrderId;
    private String kamiVerifiedBy;
    private Instant kamiVerifiedAt;
    private Instant kamiAutoReconcileAt;
    private String lastError;
    private Instant nextPollAt;
    private Instant createdAt;
    private Instant updatedAt;

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
    }

    public String getCardHash() {
        return cardHash;
    }

    public void setCardHash(String cardHash) {
        this.cardHash = cardHash;
    }

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    /** @deprecated use getProvider()/setProvider() */
    public String getChannel() { return provider; }
    public void setChannel(String channel) { this.provider = channel; }

    public byte[] getCardEnc() {
        return cardEnc;
    }

    public void setCardEnc(byte[] cardEnc) {
        this.cardEnc = cardEnc;
    }

    public byte[] getSessionEnc() {
        return sessionEnc;
    }

    public void setSessionEnc(byte[] sessionEnc) {
        this.sessionEnc = sessionEnc;
    }

    public String getProductName() {
        return productName;
    }

    public void setProductName(String productName) {
        this.productName = productName;
    }

    public String getEmailMasked() {
        return emailMasked;
    }

    public void setEmailMasked(String emailMasked) {
        this.emailMasked = emailMasked;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public void setStatus(OrderStatus status) {
        this.status = status;
    }

    public Long getKamiOrderId() {
        return kamiOrderId;
    }

    public void setKamiOrderId(Long kamiOrderId) {
        this.kamiOrderId = kamiOrderId;
    }

    public String getKamiOrderNo() {
        return kamiOrderNo;
    }

    public void setKamiOrderNo(String kamiOrderNo) {
        this.kamiOrderNo = kamiOrderNo;
    }

    public String getUpstreamOrderId() { return upstreamOrderId; }
    public void setUpstreamOrderId(String upstreamOrderId) { this.upstreamOrderId = upstreamOrderId; }
    public String getUpstreamOrderNo() { return upstreamOrderNo; }
    public void setUpstreamOrderNo(String upstreamOrderNo) { this.upstreamOrderNo = upstreamOrderNo; }

    public String getConfirmation() {
        return confirmation;
    }

    public void setConfirmation(String confirmation) {
        this.confirmation = confirmation;
    }

    public String getQueueState() {
        return queueState;
    }

    public void setQueueState(String queueState) {
        this.queueState = queueState;
    }

    public int getAttempts() {
        return attempts;
    }

    public void setAttempts(int attempts) {
        this.attempts = attempts;
    }

    public int getKamiAutoRetryCount() {
        return kamiAutoRetryCount;
    }

    public void setKamiAutoRetryCount(int count) {
        this.kamiAutoRetryCount = count;
    }

    public Long getKamiVerifiedOrderId() { return kamiVerifiedOrderId; }
    public void setKamiVerifiedOrderId(Long id) { this.kamiVerifiedOrderId = id; }
    public String getKamiVerifiedBy() { return kamiVerifiedBy; }
    public void setKamiVerifiedBy(String actor) { this.kamiVerifiedBy = actor; }
    public Instant getKamiVerifiedAt() { return kamiVerifiedAt; }
    public void setKamiVerifiedAt(Instant at) { this.kamiVerifiedAt = at; }
    public Instant getKamiAutoReconcileAt() { return kamiAutoReconcileAt; }
    public void setKamiAutoReconcileAt(Instant at) { this.kamiAutoReconcileAt = at; }

    public String getLastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError;
    }

    public Instant getNextPollAt() {
        return nextPollAt;
    }

    public void setNextPollAt(Instant nextPollAt) {
        this.nextPollAt = nextPollAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
