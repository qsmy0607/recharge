package cn.lkx.kami.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 上游接口配置。限额必须与官方文档保持一致，调高只会换来 429。
 */
@ConfigurationProperties(prefix = "kami")
public class KamiProperties {

    private String baseUrl = "https://kami.l-kx.cn";
    private Duration connectTimeout = Duration.ofSeconds(5);
    private Duration readTimeout = Duration.ofSeconds(15);
    private String buyerSecret;
    public String getBuyerSecret() { return buyerSecret; }
    public void setBuyerSecret(String value) { buyerSecret = value; }

    private String dataKey;
    private String adminToken;
    private int sessionMaxBytes = 128 * 1024;
    private long paymentPollDelay = 10_000L;
    private String paymentPublicBase = "https://example.invalid";
    private boolean pollEnabled = true;

    private final Poll poll = new Poll();
    private final Limits limits = new Limits();

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
    }

    public String getDataKey() {
        return dataKey;
    }

    public void setDataKey(String dataKey) {
        this.dataKey = dataKey;
    }

    public String getAdminToken() {
        return adminToken;
    }

    public void setAdminToken(String adminToken) {
        this.adminToken = adminToken;
    }

    public int getSessionMaxBytes() {
        return sessionMaxBytes;
    }

    public void setSessionMaxBytes(int sessionMaxBytes) {
        this.sessionMaxBytes = sessionMaxBytes;
    }

    public long getPaymentPollDelay() {
        return paymentPollDelay;
    }

    public void setPaymentPollDelay(long paymentPollDelay) {
        this.paymentPollDelay = paymentPollDelay;
    }

    public String getPaymentPublicBase() {
        return paymentPublicBase;
    }

    public void setPaymentPublicBase(String paymentPublicBase) {
        this.paymentPublicBase = paymentPublicBase;
    }

    public boolean isPollEnabled() {
        return pollEnabled;
    }

    public void setPollEnabled(boolean pollEnabled) {
        this.pollEnabled = pollEnabled;
    }

    public Poll getPoll() {
        return poll;
    }

    public Limits getLimits() {
        return limits;
    }

    public static class Poll {
        private long fixedDelay = 10_000L;
        private int batchSize = 20;
        private int maxAttempts = 180;

        public long getFixedDelay() {
            return fixedDelay;
        }

        public void setFixedDelay(long fixedDelay) {
            this.fixedDelay = fixedDelay;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }
    }

    public static class Limits {
        private int cardQuery = 120;
        private int sessionVerify = 60;
        private int submit = 10;
        private int orderQuery = 120;
        private int confirm = 10;
        private int queue = 20;

        public int getCardQuery() {
            return cardQuery;
        }

        public void setCardQuery(int cardQuery) {
            this.cardQuery = cardQuery;
        }

        public int getSessionVerify() {
            return sessionVerify;
        }

        public void setSessionVerify(int sessionVerify) {
            this.sessionVerify = sessionVerify;
        }

        public int getSubmit() {
            return submit;
        }

        public void setSubmit(int submit) {
            this.submit = submit;
        }

        public int getOrderQuery() {
            return orderQuery;
        }

        public void setOrderQuery(int orderQuery) {
            this.orderQuery = orderQuery;
        }

        public int getConfirm() {
            return confirm;
        }

        public void setConfirm(int confirm) {
            this.confirm = confirm;
        }

        public int getQueue() {
            return queue;
        }

        public void setQueue(int queue) {
            this.queue = queue;
        }
    }
}
