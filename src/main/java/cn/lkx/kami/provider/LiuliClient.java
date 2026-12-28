package cn.lkx.kami.provider;

import cn.lkx.kami.service.CardInventory;
import cn.lkx.kami.support.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class LiuliClient implements ChannelClient {
    public static final String DEFAULT_BASE_URL = "https://aipay.585dg.com/api";
    private static final String PATH_PREFIX = "/open/v1/recharge/";

    private final RestClient http;
    private final ObjectMapper json;
    private final String baseUrl;
    private final String keyId;
    private final SecretKeySpec secret;

    public LiuliClient(RestClient http, ObjectMapper json, String keyId, String secret) {
        this(http, json, DEFAULT_BASE_URL, keyId, secret);
    }

    public LiuliClient(RestClient http, ObjectMapper json, String baseUrl, String keyId, String secret) {
        this.http = http;
        this.json = json;
        String normalizedBase = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl.strip();
        while (normalizedBase.endsWith("/")) {
            normalizedBase = normalizedBase.substring(0, normalizedBase.length() - 1);
        }
        this.baseUrl = normalizedBase;
        this.keyId = keyId;
        this.secret = new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256");
    }

    @Override
    public Channel channel() {
        return Channel.LIULI;
    }

    private JsonNode request(HttpMethod method, String route, Object body, String idempotencyKey) {
        String path = PATH_PREFIX + route;
        String time = Long.toString(Instant.now().getEpochSecond());
        String nonce = UUID.randomUUID().toString();
        try {
            byte[] bytes = (method == HttpMethod.GET || body == null)
                    ? new byte[0]
                    : json.writeValueAsBytes(body);
            var hex = HexFormat.of();
            String hash = hex.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(secret);
            String canonical = String.join("\n", method.name(), path, time, nonce, hash);
            String signature = hex.formatHex(mac.doFinal(canonical.getBytes(UTF_8)));
            var req = http.method(method).uri(baseUrl + path)
                    .accept(MediaType.APPLICATION_JSON)
                    .header("X-API-Key", keyId)
                    .header("X-Timestamp", time)
                    .header("X-Nonce", nonce)
                    .header("X-Signature", signature);
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                req.header("Idempotency-Key", idempotencyKey);
            }
            if (method != HttpMethod.GET && body != null) {
                req.contentType(MediaType.APPLICATION_JSON).body(bytes);
            }
            return req.exchange((request, response) -> {
                int status = response.getStatusCode().value();
                JsonNode result = null;
                try {
                    result = json.readTree(response.getBody());
                } catch (Exception ignored) {
                }
                if (status == 403) {
                    String errCode = result == null ? "" : result.path("code").asText("");
                    if ("IP_DENIED".equals(errCode)) {
                        String sourceIp = result.path("data").path("sourceIp").asText("").strip();
                        if (!sourceIp.isBlank()) {
                            throw new BizException(403, "liuli 拒绝访问，出口 IP " + sourceIp + " 不在白名单");
                        }
                    } else if ("SCOPE_DENIED".equals(errCode)) {
                        throw new BizException(403, "liuli 权限不足，请检查 Key ID 接口权限");
                    }
                    throw new BizException(403, "liuli 拒绝访问，请检查权限及出口 IP 白名单");
                }
                if (status == 401) throw new BizException(502, "liuli 鉴权失败，请检查密钥和时钟");
                if (status == 429) throw new BizException(429, "liuli 请求过于频繁");
                if (status == 400) throw new BizException(422, "liuli 请求未通过，请核对卡密或参数");
                if (status == 503) throw new BizException(503, "liuli 服务暂不可用");
                if (status != 200) throw new BizException(502, "liuli 服务暂不可用");
                if (result == null || !"OK".equals(result.path("code").asText()) || !result.path("data").isObject()) {
                    throw new BizException(502, "liuli 未确认请求");
                }
                return result.get("data");
            });
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(502, "liuli 请求失败，请稍后重试");
        }
    }

    public record Check(boolean valid, String status, String plan, boolean live) {}

    public Check verify(String raw) {
        String card = normalizeCard(raw);
        var caps = request(HttpMethod.GET, "capabilities", null, null);
        if (!caps.path("cardKeyVerification").isBoolean() || !caps.path("cardKeyVerification").booleanValue()) {
            throw new BizException(503, "liuli 未开放验卡");
        }
        var data = request(HttpMethod.POST, "card-keys/verify", Map.of("cardKey", card), null);
        if (!data.path("valid").isBoolean() || data.path("status").asText("").isBlank()) {
            throw new BizException(502, "liuli 验卡响应不完整");
        }
        return new Check(
                data.get("valid").booleanValue(),
                data.get("status").asText(),
                data.path("plan").asText(""),
                caps.path("liveExecutionEnabled").booleanValue());
    }

    @Override
    public ChannelCard verifyCard(String cardCode) {
        String card = normalizeCard(cardCode);
        Check check = verify(card);
        String mapped = mapCardStatus(check.valid(), check.status());
        return new ChannelCard(check.plan(), mapped, CardInventory.mask(card));
    }

    @Override
    public ChannelSession verifySession(String cardCode, String sessionJson) {
        String card = normalizeCard(cardCode);
        ParsedSession parsed = parseSession(sessionJson);
        Check check = verify(card);
        if (!check.live()) {
            throw new BizException(503, "liuli 充值服务暂未开放");
        }
        if (!"available".equals(mapCardStatus(check.valid(), check.status()))) {
            throw new BizException(409, "liuli 卡密当前不可用，请核对卡密状态");
        }
        return parsed.preview();
    }

    public ChannelOrder prepare(String cardCode, String sessionJson, String idempotencyKey) {
        String card = normalizeCard(cardCode);
        if (idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9._:-]{8,96}")) {
            throw new BizException(422, "liuli 幂等键格式无效");
        }
        ParsedSession parsed = parseSession(sessionJson);
        var caps = request(HttpMethod.GET, "capabilities", null, null);
        if (!caps.path("liveExecutionEnabled").booleanValue()) {
            throw new BizException(503, "liuli 充值服务暂未开放");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cardKey", card);
        payload.put("channel", "auto");
        payload.put("session", parsed.rawNode());
        ChannelOrder task = parseTask(request(HttpMethod.POST, "prepare", payload, idempotencyKey));
        if (task.status() == ChannelOrderStatus.RESERVED
                && task.emailMasked() != null
                && !task.emailMasked().equalsIgnoreCase(parsed.preview().email())) {
            try {
                cancel(task.upstreamId());
            } catch (RuntimeException ignored) {
            }
            throw new BizException(409, "liuli 准备任务的账号邮箱与 Session 不一致，已中止充值");
        }
        return task;
    }

    public ChannelOrder confirm(String taskId) {
        String id = normalizeTaskId(taskId);
        return parseTask(request(HttpMethod.POST, "confirm", Map.of("taskId", id), null));
    }

    public ChannelOrder cancel(String taskId) {
        String id = normalizeTaskId(taskId);
        return parseTask(request(HttpMethod.POST, "cancel", Map.of("taskId", id), null));
    }

    @Override
    public ChannelOrder submit(String cardCode, String sessionJson) {
        ChannelOrder prepared = prepare(cardCode, sessionJson, UUID.randomUUID().toString());
        if (prepared.status() == ChannelOrderStatus.RESERVED) {
            return confirm(prepared.upstreamId());
        }
        return prepared;
    }

    @Override
    public ChannelOrder query(String cardCode, String upstreamOrderId) {
        if (upstreamOrderId == null || upstreamOrderId.isBlank()) {
            return new ChannelOrder(null, null, ChannelOrderStatus.SUBMIT_UNKNOWN, null);
        }
        String id = normalizeTaskId(upstreamOrderId);
        return parseTask(request(HttpMethod.GET, "tasks/" + id, null, null));
    }

    private static String normalizeCard(String raw) {
        String card = raw == null ? "" : raw.strip();
        if (card.isBlank() || card.length() > 128) {
            throw new BizException(422, "请填写 1 至 128 位 liuli 卡密");
        }
        return card;
    }

    private static String normalizeTaskId(String raw) {
        String id = raw == null ? "" : raw.strip();
        if (!id.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new BizException(422, "liuli 任务编号格式无效");
        }
        return id;
    }

    private static String mapCardStatus(boolean valid, String rawStatus) {
        String s = rawStatus == null ? "" : rawStatus.strip().toLowerCase(Locale.ROOT);
        if (valid && "unused".equals(s)) return "available";
        return switch (s) {
            case "expired" -> "expired";
            case "void", "frozen" -> "invalid";
            case "used" -> "used";
            case "reserved", "processing" -> s;
            default -> "unknown";
        };
    }

    private record ParsedSession(JsonNode rawNode, ChannelSession preview) {}

    private ParsedSession parseSession(String sessionJson) {
        if (sessionJson == null || sessionJson.isBlank()) {
            throw new BizException(422, "请粘贴完整的 Session JSON");
        }
        JsonNode root;
        try {
            root = json.readTree(sessionJson);
        } catch (Exception e) {
            throw new BizException(422, "Session 格式无效，请粘贴完整的 Session JSON");
        }
        if (root == null || !root.isObject()) {
            throw new BizException(422, "Session 必须是完整的 JSON 对象");
        }
        String email = root.path("user").path("email").asText("").strip();
        String accountId = root.path("account").path("id").asText("").strip();
        String accessToken = root.path("accessToken").asText("").strip();
        if (email.isBlank() || accountId.isBlank() || accessToken.isBlank()) {
            throw new BizException(422, "Session 缺少必要字段（user.email、account.id 或 accessToken），请粘贴完整 Session");
        }
        String planType = root.path("account").path("planType").asText("").strip();
        if (planType.isBlank()) {
            planType = root.path("account").path("plan_type").asText("").strip();
        }
        return new ParsedSession(root, new ChannelSession(email, accountId, planType.isBlank() ? null : planType));
    }

    static ChannelOrder parseTask(JsonNode data) {
        String taskId = data.path("taskId").asText("").strip();
        if (taskId.isBlank()) {
            throw new BizException(502, "liuli 任务响应缺少 taskId");
        }
        String overall = data.path("overallStatus").asText("").strip().toLowerCase(Locale.ROOT);
        String charge = data.path("chargeStatus").asText("").strip().toLowerCase(Locale.ROOT);
        String email = data.path("accountEmail").asText("").strip();
        ChannelOrderStatus status = mapTaskStatus(overall, charge);
        return new ChannelOrder(taskId, taskId, status, email.isBlank() ? null : email);
    }

    static ChannelOrderStatus mapTaskStatus(String overall, String charge) {
        if ("success".equals(charge)) {
            return ChannelOrderStatus.SUCCESS;
        }
        if ("prepared".equals(overall)) {
            return ChannelOrderStatus.RESERVED;
        }
        if ("queued".equals(overall) || "processing".equals(overall)) {
            return ChannelOrderStatus.PROCESSING;
        }
        if ("unknown".equals(overall) || "unconfirmed".equals(charge) || "unknown".equals(charge)) {
            return ChannelOrderStatus.SUBMIT_UNKNOWN;
        }
        if ("manual_pending".equals(overall)) {
            return ChannelOrderStatus.MANUAL_REVIEW;
        }
        if ("cancelled".equals(overall) || "cancelled".equals(charge)) {
            return ChannelOrderStatus.FAILED;
        }
        if ("failed".equals(overall) && ("failed".equals(charge) || "ineligible".equals(charge))) {
            return ChannelOrderStatus.FAILED;
        }
        return ChannelOrderStatus.SUBMIT_UNKNOWN;
    }
}
