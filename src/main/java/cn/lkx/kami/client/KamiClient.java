package cn.lkx.kami.client;

import cn.lkx.kami.config.KamiProperties;
import java.io.IOException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 上游 API 客户端。所有请求都从服务端发起，携带的是服务器的固定出口 IP。
 *
 * Gateway V2 的六个接口统一使用服务端买家密钥。
 */
@Component
public class KamiClient {

    private static final Logger log = LoggerFactory.getLogger(KamiClient.class);

    private final RestClient http;
    private final ObjectMapper mapper;
    private final String baseUrl;
    private final String buyerSecret;

    public KamiClient(RestClient kamiRestClient, ObjectMapper mapper, KamiProperties props) {
        this.http = kamiRestClient;
        this.mapper = mapper;
        String root = trimTrailingSlash(props.getBaseUrl());
        this.baseUrl = root.endsWith("/gateway/v2") ? root : root + "/gateway/v2";
        this.buyerSecret = props.getBuyerSecret() == null ? "" : props.getBuyerSecret().strip();
    }

    public KamiDtos.CardQueryResp queryCard(String cardCode) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("voucher_code", cardCode);
        return post("voucher/inspect", body, KamiDtos.CardQueryResp.class);
    }

    public KamiDtos.SessionVerifyResp verifySession(String cardCode, String sessionJson) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("voucher_code", cardCode);
        body.put("session_json", sessionJson);
        return post("session/check", body, KamiDtos.SessionVerifyResp.class);
    }

    public KamiDtos.SubmitResp submit(String cardCode, String sessionJson) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("voucher_code", cardCode);
        body.put("session_json", sessionJson);
        return post("redeem/create", body, KamiDtos.SubmitResp.class);
    }

    public KamiDtos.OrderQueryResp queryOrder(String cardCode, long orderId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("voucher_code", cardCode);
        body.put("order_id", orderId);
        return post("order/status", body, KamiDtos.OrderQueryResp.class);
    }

    public KamiDtos.OrderQueryResp confirm(String cardCode, long orderId, boolean accepted,
                                           String nonce, String ackText) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("voucher_code", cardCode);
        body.put("order_id", orderId);
        body.put("accepted", accepted);
        body.put("nonce", nonce);
        body.put("ack_text", ackText == null ? "" : ackText);
        return post("redeem/confirm", body, KamiDtos.OrderQueryResp.class);
    }

    public KamiDtos.OrderQueryResp queue(String cardCode, long orderId, boolean enabled, Boolean ackPaid) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("voucher_code", cardCode);
        body.put("order_id", orderId);
        body.put("enabled", enabled);
        if (enabled) {
            body.put("ack_paid", Boolean.TRUE.equals(ackPaid));
        }
        return post("redeem/queue", body, KamiDtos.OrderQueryResp.class);
    }

    private <T> T post(String route, Map<String, Object> body, Class<T> type) {
        if (!buyerSecret.matches("[A-Z0-9]{16}")) {
            throw new KamiException(503, route, "充值服务买家密钥未配置或格式不正确，请联系管理员");
        }
        URI endpoint = URI.create(baseUrl + "/" + route);
        if (!"https".equalsIgnoreCase(endpoint.getScheme()) || endpoint.getHost()==null
                || endpoint.getRawUserInfo()!=null || !"/gateway/v2/".concat(route).equals(endpoint.getPath())
                || endpoint.getQuery()!=null || endpoint.getFragment()!=null) {
            throw new KamiException(503, route, "充值服务地址配置不正确，请联系管理员");
        }
        String raw;
        try {
            raw = http.post()
                    .uri(endpoint)
                    .header("X-Buyer-Secret", buyerSecret)
                    .contentType(new MediaType(MediaType.APPLICATION_JSON, java.nio.charset.StandardCharsets.UTF_8))
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            String message = extractError(e.getResponseBodyAsString());
            log.warn("上游拒绝 route={} status={}", route, e.getStatusCode().value());
            throw new KamiException(e.getStatusCode().value(), route, message);
        } catch (ResourceAccessException e) {
            log.warn("上游连接异常 route={}", route);
            throw new KamiTimeoutException(route, "上游连接中断，结果待核验");
        }

        try {
            JsonNode node = mapper.readTree(raw == null ? "" : raw);
            if (node == null || !node.isObject()) {
                throw new KamiException(502, route, "上游返回内容缺失或格式异常，结果待核验");
            }
            if (!node.path("ok").isBoolean()) {
                throw new KamiException(502, route, "上游未返回有效结果，待核验");
            }
            if (!node.path("ok").booleanValue() || !node.path("error").asText("").isBlank()) {
                String message = safeError(node.path("error").asText(""));
                log.warn("上游业务错误 route={}", route);
                throw new KamiException(422, route, message);
            }
            if ((type == KamiDtos.SubmitResp.class || type == KamiDtos.OrderQueryResp.class)
                    && (!node.hasNonNull("order") || !node.get("order").isObject())) {
                throw new KamiException(502, route, "上游未返回订单，结果待核验");
            }
            if (type == KamiDtos.SessionVerifyResp.class) {
                JsonNode preview = node.path("preview");
                if (!preview.isObject() || preview.path("email").asText("").isBlank())
                    throw new KamiException(502, route, "账号预检信息不完整");
                if (preview.path("isDelinquent").asBoolean() || node.path("isDelinquent").asBoolean()
                        || "delinquent".equalsIgnoreCase(preview.path("billing_status").asText()))
                    throw new KamiException(422, route, "账号存在欠费，请结清后再充值");
            }
            return mapper.readerFor(type).without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(node);
        } catch (IOException e) {
            throw new KamiException(502, route, "上游返回内容无法解析");
        }
    }

    private String safeError(String error) {
        if (error.contains(buyerSecret) || error.contains("密钥") || error.toLowerCase(java.util.Locale.ROOT).contains("secret"))
            return "买家密钥校验失败，请联系管理员核对卡密归属";
        if (error.contains("欠费") || error.toLowerCase(java.util.Locale.ROOT).contains("delinquent"))
            return "账号存在欠费，请结清后再充值";
        return error.isBlank() ? "上游请求未通过" : error;
    }

    private String extractError(String body) {
        if (body == null || body.isBlank()) {
            return "上游请求失败";
        }
        try {
            JsonNode node = mapper.readTree(body);
            if (node.hasNonNull("error")) {
                return safeError(node.get("error").asText());
            }
        } catch (Exception ignored) {
            // 非 JSON 响应，走下面的兜底文案
        }
        return "上游请求失败，响应格式异常";
    }

    private static String trimTrailingSlash(String url) {
        if (url == null || url.isBlank()) {
            return "https://kami.l-kx.cn";
        }
        return url.strip().replaceFirst("/+$", "");
    }
}
