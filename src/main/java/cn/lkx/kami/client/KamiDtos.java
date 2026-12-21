package cn.lkx.kami.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 上游六个接口的请求/响应报文。字段名严格对齐官方文档的 snake_case。
 * 上游新增字段不会导致解析失败（Spring Boot 默认关闭 FAIL_ON_UNKNOWN_PROPERTIES）。
 */
public final class KamiDtos {

    private KamiDtos() {
    }

    /** 卡密摘要，卡密本身永远不会回传前端。 */
    public record Voucher(String masked,
                          @JsonProperty("product_name") String productName,
                          String status) {
    }

    /** 账号预览，含完整邮箱 —— 属于敏感数据，只在受保护的确认页使用。 */
    public record Preview(String email,
                          @JsonProperty("account_id") String accountId,
                          @JsonProperty("plan_type") String planType,
                          @JsonProperty("organization_id") String organizationId,
                          @JsonProperty("access_token_present") Boolean accessTokenPresent,
                          @JsonProperty("billing_status") String billingStatus,
                          @JsonProperty("billing_label") String billingLabel) {
        public Preview(String email,String accountId,String planType,String organizationId,Boolean accessTokenPresent) {
            this(email,accountId,planType,organizationId,accessTokenPresent,null,null);
        }
    }

    /** 风险确认对象。nonce 只落在服务端，不下发前端。 */
    public record Confirmation(String nonce,
                               String kind,
                               String warning,
                               @JsonProperty("required_text") String requiredText,
                               @JsonProperty("expires_at") String expiresAt) {
    }

    public record Queue(@JsonProperty("can_start") Boolean canStart,
                        @JsonProperty("can_stop") Boolean canStop,
                        @JsonProperty("interval_seconds") Integer intervalSeconds,
                        @JsonProperty("paid_ack_supported") Boolean paidAckSupported,
                        Boolean enabled) {
    }

    public record Order(Long id,
                        @JsonProperty("order_no") String orderNo,
                        String status,
                        @JsonProperty("email_masked") String emailMasked,
                        @JsonProperty("created_at") String createdAt,
                        @JsonProperty("updated_at") String updatedAt,
                        @JsonProperty("completed_at") String completedAt,
                        String message,
                        Confirmation confirmation,
                        Queue queue) {
    }

    public record CardQueryResp(Voucher voucher, Order order) {
    }

    public record SessionVerifyResp(Voucher voucher, Preview preview) {
    }

    public record SubmitResp(Order order) {
    }

    public record OrderQueryResp(Order order) {
    }
}
