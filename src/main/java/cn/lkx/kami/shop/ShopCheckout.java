package cn.lkx.kami.shop;

import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

@Service
public class ShopCheckout {

    private final JdbcTemplate jdbc;
    private final CryptoService crypto;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;
    private final String base;
    private final HttpClient http;

    public ShopCheckout(JdbcTemplate jdbc, CryptoService crypto, ObjectMapper mapper,
                        PlatformTransactionManager manager,
                        @Value("${kami.payment-public-base:https://example.invalid}") String base) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.mapper = mapper;
        this.tx = new TransactionTemplate(manager);
        this.tx.setIsolationLevel(2);
        this.base = base.replaceAll("/+$", "");
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private String hashToken(String token) {
        if (token == null || !token.matches("[a-f0-9]{64}"))
            throw new BizException(422, "购买凭证无效");
        return crypto.fingerprint(token);
    }

    /** 生成支付二维码，返回 {orderNo, payType, money, qrCode}。 */
    public Map<String, Object> open(String token, String clientIp) {
        String tokenHash = hashToken(token);

        Map<String, Object> order = tx.execute(s -> {
            var rows = jdbc.queryForList(
                    "SELECT * FROM shop_orders WHERE token_hash=? FOR UPDATE", tokenHash);
            if (rows.isEmpty()) throw new BizException(404, "未找到支付订单");
            Map<String, Object> o = rows.get(0);
            if (!"UNPAID".equals(o.get("state")))
                throw new BizException(409, "订单状态不可发起支付");
            Object created = o.get("created_at");
            LocalDateTime createdAt = created instanceof LocalDateTime ldt ? ldt
                    : ((java.sql.Timestamp) created).toLocalDateTime();
            if (createdAt.isBefore(now().minusMinutes(15)))
                throw new BizException(410, "订单已过期，请重新发起购买");
            return o;
        });

        assert order != null;
        String gateway = (String) order.get("gateway");
        String merchantId = (String) order.get("merchant_id");
        String merchantKey = ShopService.merchantKey();
        if (merchantKey == null) throw new BizException(503, "支付未配置");

        String no = (String) order.get("order_no");
        String payType = (String) order.get("pay_type");
        int priceCents = ((Number) order.get("price_cents")).intValue();

        TreeMap<String, String> fields = new TreeMap<>();
        fields.put("pid", merchantId);
        fields.put("type", payType);
        fields.put("out_trade_no", no);
        fields.put("notify_url", base + "/api/shop/notify");
        fields.put("return_url", base + "/payment/?purchase=" + token);
        fields.put("name", "平台充值卡密");
        fields.put("money", ShopSignatures.money(priceCents));
        fields.put("clientip", clientIp == null || clientIp.isBlank() ? "127.0.0.1" : clientIp);
        fields.put("device", "pc");
        fields.put("method", "web");
        fields.put("sign", ShopSignatures.sign(fields, merchantKey));
        fields.put("sign_type", "MD5");

        try {
            URI uri = URI.create(gateway + "/mapi.php");
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null)
                throw new BizException(503, "网关地址不合法");

            String body = fields.entrySet().stream()
                    .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)
                            + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                    .collect(Collectors.joining("&"));
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .header("User-Agent", "KamiShop/1.0")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() != 200 || resp.body().length > 65536)
                throw new BizException(503, "网关返回异常");

            JsonNode json = mapper.readTree(new String(resp.body(), StandardCharsets.UTF_8));
            if (!"1".equals(json.path("code").asText()))
                throw new BizException(503, "网关拒绝请求");
            String trade = json.path("trade_no").asText();
            String qr = json.path("qrcode").asText();
            if (!trade.matches("[A-Za-z0-9_-]{1,128}") || !safeQr(qr, payType))
                throw new BizException(503, "网关返回数据异常");

            return Map.of("orderNo", no, "payType", payType,
                    "money", ShopSignatures.money(priceCents), "qrCode", qr);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(503, "支付请求被中断");
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(503, "发起支付失败，请重试");
        }
    }

    static boolean safeQr(String text, String payType) {
        if (text == null || text.length() > 2048 || !text.matches("[\\x21-\\x7E]+")) return false;
        try {
            URI uri = URI.create(text);
            if (uri.getUserInfo() != null || uri.getPort() != -1 || uri.getFragment() != null) return false;
            if ("wxpay".equals(payType)) {
                return "weixin".equals(uri.getScheme()) && "wxpay".equals(uri.getHost())
                        && "/bizpayurl".equals(uri.getPath()) && uri.getRawQuery() != null;
            }
            return "alipay".equals(payType) && "https".equals(uri.getScheme())
                    && "qr.alipay.com".equals(uri.getHost())
                    && uri.getPath() != null && uri.getPath().length() > 1;
        } catch (Exception e) {
            return false;
        }
    }
}
