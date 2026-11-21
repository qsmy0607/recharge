package cn.lkx.kami.payments;

import cn.lkx.kami.support.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Component
public class PaymentQrGateway {
    public static final String MAINTENANCE = "在线支付维护中，请找管理员获取卡密";
    private final ObjectMapper mapper;
    private final HttpClient http;

    @Autowired
    public PaymentQrGateway(ObjectMapper mapper) {
        this(mapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
    }

    PaymentQrGateway(ObjectMapper mapper, HttpClient http) {
        this.mapper = mapper;
        this.http = http;
    }

    public Code create(String gateway, Map<String, String> fields) {
        try {
            URI uri = URI.create(gateway + "/mapi.php");
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
                throw unavailable();
            }
            String body = fields.entrySet().stream()
                    .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)
                            + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                    .collect(Collectors.joining("&"));
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .header("User-Agent", "RechargePayment/1.0")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<byte[]> response = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            byte[] raw = response.body();
            if (response.statusCode() != 200 || raw.length > 65536) throw unavailable();
            String responseText = new String(raw, StandardCharsets.UTF_8);
            if ("jump".equals(fields.get("method"))) {
                return decodeJump(responseText, gateway);
            }
            return decode(responseText, fields.get("type"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw unavailable();
        }
    }

    Code decode(String raw, String payType) {
        try {
            JsonNode value = mapper.readTree(raw);
            if (!"1".equals(value.path("code").asText())) throw unavailable();
            String trade = value.path("trade_no").asText();
            String qr = value.path("qrcode").asText();
            if (!trade.matches("[A-Za-z0-9_-]{1,128}") || !safeQr(qr, payType)) throw unavailable();
            return new Code(trade, qr);
        } catch (Exception e) {
            throw unavailable();
        }
    }

    Code decodeJump(String raw, String gateway) {
        try {
            JsonNode value = mapper.readTree(raw);
            String trade = value.path("trade_no").asText();
            String url = value.path("payurl").asText();
            if (!"1".equals(value.path("code").asText())
                    || !trade.matches("[A-Za-z0-9_-]{1,128}")
                    || !safeMobileUrl(url, gateway, trade)) {
                throw unavailable();
            }
            return new Code(trade, url);
        } catch (Exception e) {
            throw unavailable();
        }
    }

    public static boolean safeMobileUrl(String text, String gateway, String trade) {
        try {
            URI u = URI.create(text);
            URI base = URI.create(gateway);
            return text.length() < 2048
                    && "https".equals(u.getScheme())
                    && Objects.equals(u.getHost(), base.getHost())
                    && u.getPort() == -1
                    && u.getUserInfo() == null
                    && u.getRawQuery() == null
                    && u.getFragment() == null
                    && trade != null
                    && trade.matches("[A-Za-z0-9_-]{1,128}")
                    && u.getRawPath().equals("/pay/submit/" + trade + "/");
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean safeQr(String text, String payType) {
        if (text == null || text.length() > 2048 || !text.matches("[\\x21-\\x7E]+")) return false;
        try {
            URI uri = URI.create(text);
            if (uri.getUserInfo() != null || uri.getPort() != -1 || uri.getFragment() != null) return false;
            if ("wxpay".equals(payType)) {
                return "weixin".equals(uri.getScheme())
                        && "wxpay".equals(uri.getHost())
                        && "/bizpayurl".equals(uri.getPath())
                        && uri.getRawQuery() != null;
            }
            return "alipay".equals(payType)
                    && "https".equals(uri.getScheme())
                    && "qr.alipay.com".equals(uri.getHost())
                    && uri.getPath() != null
                    && uri.getPath().length() > 1;
        } catch (Exception e) {
            return false;
        }
    }

    public static BizException unavailable() {
        return new BizException(503, MAINTENANCE);
    }

    public record Code(String tradeNo, String qrText) {}
}
