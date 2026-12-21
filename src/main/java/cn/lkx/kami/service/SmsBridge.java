package cn.lkx.kami.service;

import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class SmsBridge {
    private final JdbcTemplate db;
    private final CryptoService crypto;
    private final ObjectMapper json;
    private final SmsAccounts accounts;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Value("${HEROSMS_API_KEY:}") private String key;
    @Value("${HEROSMS_BASE_URL:https://hero-sms.com/api/v1}") private String base;
    @Value("${HEROSMS_SERVICE_CODE:}") private String defaultService;
    @Value("${HEROSMS_COUNTRY_ID:-1}") private int defaultCountry;
    @Value("${HEROSMS_MAX_PRICE:0}") private BigDecimal maxPrice;

    public SmsBridge(JdbcTemplate db, CryptoService crypto, ObjectMapper json, SmsAccounts accounts) {
        this.db = db;
        this.crypto = crypto;
        this.json = json;
        this.accounts = accounts;
    }

    public boolean enabled() {
        return !key.isBlank()
                && defaultService.matches("[A-Za-z0-9_-]{1,40}") && defaultCountry >= 0 && maxPrice.signum() > 0;
    }

    public record Options(String service, int country) {}
    public record Choice(String id, String name) {}
    public record Catalog(List<Choice> services, List<Choice> countries) {}
    private Catalog cachedCatalog;
    private long refreshCatalogAt;

    public synchronized Catalog catalog() {
        requireEnabled();
        long now = System.currentTimeMillis();
        if (cachedCatalog != null && now < refreshCatalogAt) return cachedCatalog;
        try {
            var services = new java.util.ArrayList<Choice>();
            for (JsonNode item : directory("getServicesList&lang=en").path("services")) {
                String id = item.path("code").asText();
                String name = item.path("name").asText();
                if (id.matches("[A-Za-z0-9_-]{1,40}") && !name.isBlank()) services.add(new Choice(id, name));
            }
            var countries = new java.util.ArrayList<Choice>();
            for (JsonNode item : directory("getCountries")) {
                int id = item.path("id").asInt(-1);
                String name = item.path("chn").asText();
                if (name.isBlank()) name = item.path("eng").asText();
                if (id >= 0 && !name.isBlank()) countries.add(new Choice(Integer.toString(id), name));
            }
            if (services.isEmpty() || countries.isEmpty()) throw new BizException(502, "上游目录暂无有效数据");
            cachedCatalog = new Catalog(List.copyOf(services), List.copyOf(countries));
            refreshCatalogAt = now + Duration.ofHours(6).toMillis();
            return cachedCatalog;
        } catch (BizException failure) {
            if (cachedCatalog == null) throw failure;
            refreshCatalogAt = now + 60_000;
            return cachedCatalog;
        }
    }

    private JsonNode directory(String query) {
        URI uri = URI.create(base).resolve("/stubs/handler_api.php?action=" + query);
        try {
            var response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(12)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JsonNode data = json.readTree(response.body());
                if (data != null) return data;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException failure) {
            throw new BizException(502, "暂时无法加载服务和国家目录");
        }
        throw new BizException(502, "暂时无法加载服务和国家目录");
    }
    public record Quote(String service, int country, BigDecimal price, int stock,
                        BigDecimal maxPrice, String quotedAt) {}
    public record View(String state, String phone, String code, Long expiresAt, String orderId,
                       String service, Integer country, BigDecimal price, Object createdAt,
                       SmsAccounts.Balance balance) {
        @com.fasterxml.jackson.annotation.JsonProperty("phoneFormat")
        public SmsPhoneFormat phoneFormat() {
            return SmsPhoneFormat.from(phone);
        }
    }
    private record Claim(String id, String owner, String state, String activation, String phone, byte[] code,
                         Long expires, String service, Integer country, BigDecimal price, Object createdAt) {}
    private record Reply(int status, JsonNode data) {
        boolean ok() { return status >= 200 && status < 300; }
    }

    public Options options() {
        return new Options(defaultService, defaultCountry);
    }

    public String normalize(String email) {
        String value = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
        if (value.length() > 254 || !value.matches("[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9.-]+\\.[a-z]{2,}")) {
            throw new BizException(422, "请输入有效的充值邮箱");
        }
        return value;
    }

    public String hash(String email) {
        return crypto.fingerprint(email);
    }

    public String verifyEligibility(String email) {
        requireEnabled();
        String normalized = normalize(email);
        Long eligible = db.queryForObject("""
                SELECT COUNT(*) FROM orders WHERE status='SUCCESS' AND LOWER(TRIM(email_masked))=?
                """, Long.class, normalized);
        boolean recharge = eligible != null && eligible > 0;
        String hash = hash(normalized);
        if (!recharge && db.queryForList("SELECT email_hash FROM sms_accounts WHERE email_hash=?", hash).isEmpty()) {
            throw new BizException(403, "该邮箱暂无接码资格");
        }
        accounts.identify(normalized, recharge);
        if (!accounts.balance(hash).enabled()) throw new BizException(403, "该邮箱的接码资格已停用");
        return hash;
    }

    public Quote quote(String service, int country) {
        requireEnabled();
        if (service == null || !service.matches("[A-Za-z0-9_-]{1,40}") || country < 0) {
            throw new BizException(422, "请选择有效的服务和国家");
        }
        Reply reply = call("GET", "/activations/offers/sms?services=" + service + "&countries=" + country, null);
        if (reply.status() == 404) return new Quote(service, country, null, 0, maxPrice,
                java.time.Instant.now().toString());
        if (!reply.ok()) {
            LoggerFactory.getLogger(SmsBridge.class).warn("HeroSMS quote failed: status={}, service={}, country={}",
                    reply.status(), service, country);
            throw new BizException(502, switch (reply.status()) {
                case 401, 403 -> "上游报价鉴权失败，请联系管理员";
                case 429 -> "上游报价查询过于频繁，请稍后重试";
                default -> "暂时无法查询报价，请稍后重试";
            });
        }
        JsonNode offer = reply.data().path(service).path(Integer.toString(country));
        JsonNode price = offer.path("prices").path("min");
        return new Quote(service, country, price.isNumber() ? price.decimalValue() : null,
                offer.path("counts").path("total").asInt(), maxPrice, java.time.Instant.now().toString());
    }

    public View buy(String hash, String sessionOrderId, String service, int country, BigDecimal confirmedPrice) {
        requireEnabled();
        Claim current = claim(hash);
        if (current != null && List.of("WAITING", "PURCHASE_UNKNOWN").contains(current.state())) {
            return view(hash, current, sessionOrderId);
        }
        Quote quote = quote(service, country);
        if (confirmedPrice == null || confirmedPrice.signum() <= 0 || quote.price() == null || quote.stock() < 1
                || quote.price().compareTo(confirmedPrice) > 0 || quote.price().compareTo(maxPrice) > 0) {
            throw new BizException(409, "当前无可用号码或报价已变化，请重新查询");
        }
        String id = java.util.UUID.randomUUID().toString();
        if (!accounts.reserve(hash, id, sessionOrderId, current == null ? null : current.id(), service, country, quote.price())) {
            return view(hash, claim(hash), sessionOrderId);
        }
        Reply reply = call("POST", "/activations", Map.of("service", service, "country", country,
                "amount", 1, "maxPrice", confirmedPrice.min(maxPrice), "verificationType", "sms"));
        if (List.of(400, 401, 403, 404, 422, 429).contains(reply.status())) {
            transition(id, "PURCHASE_UNKNOWN", "REJECTED");
        } else if (reply.ok()) {
            saveActivation(id, reply.data().path(0), null);
        }
        return view(hash, claim(hash), sessionOrderId);
    }

    public record ReactivationOption(int duration, BigDecimal price) {}

    private Claim completedOrder(String hash, String owner, String orderId) {
        requireEnabled();
        Claim current = claim(hash);
        if (current == null || !owner.equals(current.owner()) || !current.id().equals(orderId)
                || !"FINISHED".equals(current.state()) || current.activation() == null || current.phone() == null
                || current.service() == null || current.country() == null) {
            throw new BizException(409, "请选择当前浏览器中已完成的接码订单");
        }
        var balance = accounts.balance(hash);
        if (!balance.enabled() || balance.remaining() < 1) throw new BizException(409, "暂无可用接码次数");
        return current;
    }

    public List<ReactivationOption> reactivationOptions(String hash, String owner, String orderId) {
        return reactivationOptions(completedOrder(hash, owner, orderId));
    }

    private List<ReactivationOption> reactivationOptions(Claim order) {
        Reply reply = call("GET", "/activations/" + order.activation() + "/reactivate/options", null);
        if (reply.status() == 404) return List.of();
        JsonNode options = reply.data().path("options");
        if (!reply.ok() || !options.isArray()) throw new BizException(502, "上游暂时无法确认原号可用性");
        var result = new java.util.ArrayList<ReactivationOption>();
        for (JsonNode option : options) {
            JsonNode duration = option.path("duration");
            JsonNode price = option.path("price");
            int hours = duration.path("value").asInt(0);
            if ("hour".equals(duration.path("unit").asText()) && hours > 0 && price.isNumber()
                    && price.decimalValue().signum() >= 0 && price.decimalValue().compareTo(maxPrice) <= 0) {
                result.add(new ReactivationOption(hours, price.decimalValue()));
            }
        }
        return result;
    }

    public View reactivate(String hash, String owner, String orderId, int duration, BigDecimal confirmedPrice) {
        Claim original = completedOrder(hash, owner, orderId);
        var option = reactivationOptions(original).stream()
                .filter(value -> value.duration() == duration && value.price().compareTo(confirmedPrice) == 0)
                .findFirst().orElseThrow(() -> new BizException(409, "原号报价已变化，请重新查询"));
        String id = java.util.UUID.randomUUID().toString();
        if (!accounts.reserve(hash, id, owner, original.id(), original.service(), original.country(), option.price())) {
            return view(hash, claim(hash), owner);
        }
        Reply reply = call("POST", "/activations/" + original.activation() + "/reactivate", Map.of("duration", duration));
        if (List.of(400, 401, 403, 404, 422, 429).contains(reply.status())) {
            accounts.restoreRejectedReactivation(hash, id, original.id());
            throw new BizException(409, "上游未接受原号二次接码，可重新查询可用选项");
        } else if (reply.ok()) {
            saveActivation(id, reply.data().path(0), original);
        }
        return view(hash, claim(hash), owner);
    }

    private void saveActivation(String id, JsonNode activation, Claim original) {
            String upstreamId = activation.path("id").asText();
            String phone = activation.path("phone").asText();
            if (original != null && (upstreamId.equals(original.activation())
                    || !phone.replaceFirst("^\\+", "").equals(original.phone().replaceFirst("^\\+", "")))) return;
            if (upstreamId.matches("[A-Za-z0-9_-]{1,80}") && phone.matches("\\+?[0-9]{3,24}")) {
                String code = original == null ? code(activation.path("otpLast")) : null;
                db.update("""
                        UPDATE sms_claims SET state=?,activation_id=?,phone=?,expires_at=?,code_enc=?,price=COALESCE(?,price)
                        WHERE order_id=? AND state='PURCHASE_UNKNOWN'
                        """, code == null ? "WAITING" : "RECEIVED", upstreamId, phone,
                        expiry(activation.path("expiredAt").asText()), code == null ? null : crypto.encrypt(code),
                        activation.path("price").isNumber() ? activation.path("price").decimalValue() : null, id);
            }
    }

    public View status(String hash, String sessionOrderId, boolean cancel) {
        requireEnabled();
        Claim claim = claim(hash);
        if (claim != null && "WAITING".equals(claim.state())
                && (!cancel || sessionOrderId.equals(claim.owner()))) {
            check(claim, cancel);
            claim = claim(hash);
        }
        return view(hash, claim, sessionOrderId);
    }

    public View finish(String hash, String owner) {
        requireEnabled();
        Claim order = claim(hash);
        if (order == null || !owner.equals(order.owner())) throw new BizException(404, "订单不存在");
        finishOrder(order);
        return view(hash, claim(hash), owner);
    }

    private void finishOrder(Claim order) {
        if (!"RECEIVED".equals(order.state())) return;
        if (!call("POST", "/activations/" + order.activation() + "/finish", null).ok()) {
            throw new BizException(502, "上游未确认完成操作，请稍后重试");
        }
        transition(order.id(), "RECEIVED", "FINISHED");
    }

    private void check(Claim claim, boolean cancel) {
        long now = System.currentTimeMillis();
        // Cancellation can skip the polling cooldown, but must wait for an active check.
        long cooldown = 5000;
        long lockUntil = now + 75_000;
        if (db.update("""
                UPDATE sms_claims SET next_check=? WHERE order_id=? AND state='WAITING' AND next_check<=?
                """, lockUntil, claim.id(), cancel ? now + cooldown : now) != 1) {
            if (cancel && Boolean.TRUE.equals(db.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM sms_claims WHERE order_id=? AND state='WAITING')",
                    Boolean.class, claim.id()))) {
                throw new BizException(409, "正在核对短信状态，请稍后再点取消");
            }
            return;
        }
        try {
            String path = "/activations/" + claim.activation();
            Reply reply = call("GET", path + "/otp?size=10", null);
            boolean expired = claim.expires() != null && now >= claim.expires();
            if (!reply.ok() || !reply.data().isArray()) {
                String status = compatibilityStatus(claim);
                if (reconcileStatus(claim, status, expired)) return;
                if (cancel && List.of("STATUS_WAIT_CODE", "STATUS_WAIT_RESEND").contains(status)) {
                    cancelOrder(claim, path, expired);
                    return;
                }
                if (!cancel && !expired && List.of("STATUS_WAIT_CODE", "STATUS_WAIT_RESEND").contains(status)) return;
                throw new BizException(502, "上游暂未确认短信结果，次数继续预占");
            }
            for (JsonNode otp : reply.data()) {
                String code = code(otp);
                if (code == null) continue;
                db.update("UPDATE sms_claims SET state='RECEIVED',code_enc=? WHERE order_id=? AND state='WAITING'",
                        crypto.encrypt(code), claim.id());
                return;
            }
            if (expired && reply.data().isEmpty()) {
                transition(claim.id(), "WAITING", "EXPIRED");
            } else if (cancel) {
                cancelOrder(claim, path, expired);
            }
        } finally {
            db.update("UPDATE sms_claims SET next_check=? WHERE order_id=? AND state='WAITING' AND next_check=?",
                    System.currentTimeMillis() + cooldown, claim.id(), lockUntil);
        }
    }

    private void cancelOrder(Claim claim, String path, boolean expired) {
        if (call("DELETE", path, null).ok()) {
            transition(claim.id(), "WAITING", "CANCELLED");
        } else if (!reconcileStatus(claim, compatibilityStatus(claim), expired)) {
            throw new BizException(502, "上游尚未确认取消，次数继续预占");
        }
    }

    private boolean reconcileStatus(Claim claim, String status, boolean expired) {
        var received = java.util.regex.Pattern.compile("^STATUS_(?:OK|WAIT_RETRY):([^\\s:]{1,96})$").matcher(status);
        if (received.matches()) {
            db.update("UPDATE sms_claims SET state='RECEIVED',code_enc=? WHERE order_id=? AND state='WAITING'",
                    crypto.encrypt(received.group(1)), claim.id());
            return true;
        }
        if ("STATUS_CANCEL".equals(status)) {
            transition(claim.id(), "WAITING", expired ? "EXPIRED" : "CANCELLED");
            return true;
        }
        return false;
    }

    private String compatibilityStatus(Claim claim) {
        String encodedKey = java.net.URLEncoder.encode(key, java.nio.charset.StandardCharsets.UTF_8);
        URI uri = URI.create(base).resolve("/stubs/handler_api.php?action=getStatus&id="
                + claim.activation() + "&api_key=" + encodedKey);
        try {
            var response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) return "";
            String status = response.body().strip();
            return status.startsWith("\"") ? json.readTree(status).asText("") : status;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "";
        } catch (java.io.IOException failure) {
            return "";
        }
    }

    @Scheduled(fixedDelayString = "${kami.sms.recheck-delay-ms:15000}")
    public void checkExpired() {
        if (!enabled()) return;
        long now = System.currentTimeMillis();
        for (String hash : db.queryForList("""
                SELECT email_hash FROM sms_claims WHERE state='WAITING' AND expires_at<=? AND next_check<=?
                ORDER BY next_check LIMIT 5
                """, String.class, now, now)) {
            Claim claim = claim(hash);
            if (claim != null && "WAITING".equals(claim.state())) check(claim, false);
        }
    }

    public List<Map<String, Object>> adminOrders() {
        var rows = db.queryForList("""
                SELECT o.*,a.email_enc FROM (
                    SELECT * FROM sms_claims UNION ALL SELECT * FROM sms_order_history
                ) o LEFT JOIN sms_accounts a ON a.email_hash=o.email_hash
                ORDER BY updated_at DESC LIMIT 100
                """);
        for (var row : rows) {
            row.put("email", crypto.decrypt((byte[]) row.remove("email_enc")));
            row.remove("code_enc");
            row.remove("owner_id");
            row.remove("email_hash");
        }
        return rows;
    }

    public Map<String, Object> adminAction(String id, String action) {
        requireEnabled();
        if (id == null || !id.matches("[a-f0-9-]{36}")) throw new BizException(422, "无效的订单号");
        var current = db.queryForList("SELECT email_hash FROM sms_claims WHERE order_id=?", String.class, id);
        if (!List.of("QUERY", "CANCEL", "FINISH").contains(action)) throw new BizException(422, "无效的订单操作");
        if (!current.isEmpty()) {
            Claim claim = claim(current.get(0));
            if ("WAITING".equals(claim.state()) && !"FINISH".equals(action)) check(claim, "CANCEL".equals(action));
            if ("FINISH".equals(action) && id.equals(claim.id())) finishOrder(claim);
        }
        var rows = db.queryForList("""
                SELECT order_id,state,phone,code_enc,activation_id,expires_at FROM sms_claims WHERE order_id=?
                UNION ALL
                SELECT order_id,state,phone,code_enc,activation_id,expires_at FROM sms_order_history WHERE order_id=?
                """, id, id);
        if (rows.isEmpty()) throw new BizException(404, "订单不存在");
        var row = rows.get(0);
        row.put("code", crypto.decrypt((byte[]) row.remove("code_enc")));
        return row;
    }

    private Claim claim(String hash) {
        return db.query("""
                SELECT order_id,owner_id,state,activation_id,phone,code_enc,expires_at,
                  service_code,country_id,price,created_at FROM sms_claims WHERE email_hash=?
                """,
                (rs, n) -> new Claim(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getBytes(6), rs.getObject(7, Long.class), rs.getString(8),
                        rs.getObject(9, Integer.class), rs.getBigDecimal(10), rs.getTimestamp(11)),
                hash).stream().findFirst().orElse(null);
    }

    private View view(String hash, Claim claim, String sessionOrderId) {
        SmsAccounts.Balance balance = accounts.balance(hash);
        if (claim != null && !sessionOrderId.equals(claim.owner())) {
            String state = balance.reserved() > 0 ? "OCCUPIED" : balance.remaining() > 0 ? "AVAILABLE" : "USED";
            return new View(state, null, null, null, null, null, null, null, null, balance);
        }
        return claim == null ? new View("AVAILABLE", null, null, null, null, null, null, null, null, balance)
                : new View(claim.state(), claim.phone(), claim.code() == null ? null : crypto.decrypt(claim.code()),
                           claim.expires(), claim.id(), claim.service(), claim.country(), claim.price(),
                           claim.createdAt(), balance);
    }

    private String code(JsonNode otp) {
        JsonNode field = otp.path("smsCode");
        if (!field.isTextual()) return null;
        String value = field.textValue().strip();
        return value.isEmpty() || value.length() > 96 ? null : value;
    }

    private Long expiry(String value) {
        try {
            return OffsetDateTime.parse(value).toInstant().toEpochMilli();
        } catch (java.time.format.DateTimeParseException invalid) {
            return null;
        }
    }

    private void transition(String id, String from, String to) {
        db.update("UPDATE sms_claims SET state=? WHERE order_id=? AND state=?", to, id, from);
    }

    private void requireEnabled() {
        if (!enabled()) throw new BizException(503, "短信接码暂未开放");
    }

    private Reply call(String method, String path, Object body) {
        try {
            var request = HttpRequest.newBuilder(URI.create(base.replaceAll("/+$", "") + path))
                    .timeout(Duration.ofSeconds(12)).header("Authorization", "ApiKey " + key)
                    .header("Accept", "application/json").header("Content-Type", "application/json")
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode data = json.createObjectNode();
            if (response.statusCode() >= 200 && response.statusCode() < 300 && !response.body().isBlank()) {
                data = json.readTree(response.body()).path("data");
            }
            return new Reply(response.statusCode(), data);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Reply(503, json.createObjectNode());
        } catch (java.io.IOException failure) {
            return new Reply(502, json.createObjectNode());
        }
    }
}
