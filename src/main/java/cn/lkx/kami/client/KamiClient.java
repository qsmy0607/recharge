package cn.lkx.kami.client;

import cn.lkx.kami.config.KamiProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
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
 * <p>注意 route 直接拼进 query，绝不能由外部输入拼接（本类内 route 全部是常量）。
 */
@Component
public class KamiClient {

    private static final Logger log = LoggerFactory.getLogger(KamiClient.class);

    private final RestClient http;
    private final ObjectMapper mapper;
    private final String baseUrl;

    public KamiClient(RestClient kamiRestClient, ObjectMapper mapper, KamiProperties props) {
        this.http = kamiRestClient;
        this.mapper = mapper;
        this.baseUrl = trimTrailingSlash(props.getBaseUrl());
    }

    public KamiDtos.CardQueryResp queryCard(String cardCode) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("card_code", cardCode);
        return post("v1/card/query", body, KamiDtos.CardQueryResp.class);
    }

    public KamiDtos.SessionVerifyResp verifySession(String cardCode, String sessionJson) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("card_code", cardCode);
        body.put("session_json", sessionJson);
        return post("v1/session/verify", body, KamiDtos.SessionVerifyResp.class);
    }

    public KamiDtos.SubmitResp submit(String cardCode, String sessionJson) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("card_code", cardCode);
        body.put("session_json", sessionJson);
        return post("v1/recharge/submit", body, KamiDtos.SubmitResp.class);
    }

    public KamiDtos.OrderQueryResp queryOrder(String cardCode, long orderId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("card_code", cardCode);
        body.put("order_id", orderId);
        return post("v1/order/query", body, KamiDtos.OrderQueryResp.class);
    }

    public KamiDtos.OrderQueryResp confirm(String cardCode, long orderId, boolean accepted,
                                           String nonce, String ackText) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("card_code", cardCode);
        body.put("order_id", orderId);
        body.put("accepted", accepted);
        body.put("nonce", nonce);
        body.put("ack_text", ackText == null ? "" : ackText);
        return post("v1/recharge/confirm", body, KamiDtos.OrderQueryResp.class);
    }

    public KamiDtos.OrderQueryResp queue(String cardCode, long orderId, boolean enabled, Boolean ackPaid) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("card_code", cardCode);
        body.put("order_id", orderId);
        body.put("enabled", enabled);
        if (enabled && ackPaid != null) {
            body.put("ack_paid", ackPaid);
        }
        return post("v1/recharge/queue", body, KamiDtos.OrderQueryResp.class);
    }

    private <T> T post(String route, Map<String, Object> body, Class<T> type) {
        String raw;
        try {
            raw = http.post()
                    .uri(URI.create(baseUrl + "/partner-api.php?route=" + route))
                    .contentType(MediaType.APPLICATION_JSON)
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
            if (node.hasNonNull("error")) {
                String message = node.get("error").asText();
                log.warn("上游业务错误 route={}", route);
                throw new KamiException(422, route, message);
            }
            if ((type == KamiDtos.SubmitResp.class || type == KamiDtos.OrderQueryResp.class)
                    && (!node.hasNonNull("order") || !node.get("order").isObject())) {
                throw new KamiException(502, route, "上游未返回订单，结果待核验");
            }
            return mapper.treeToValue(node, type);
        } catch (JsonProcessingException e) {
            throw new KamiException(502, route, "上游返回内容无法解析");
        }
    }

    private String extractError(String body) {
        if (body == null || body.isBlank()) {
            return "上游请求失败";
        }
        try {
            JsonNode node = mapper.readTree(body);
            if (node.hasNonNull("error")) {
                return node.get("error").asText();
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
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
