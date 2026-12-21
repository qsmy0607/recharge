package cn.lkx.kami.shop;

import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

@Service
public class ShopService {

    private final JdbcTemplate jdbc;
    private final CryptoService crypto;

    public ShopService(JdbcTemplate jdbc, CryptoService crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ── 初始化 ──────────────────────────────────────────────────────────────

    private void ensureConfig() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM shop_config", Long.class);
        if (count == null || count == 0) {
            try {
                jdbc.update("INSERT IGNORE INTO shop_config(id,gateway,merchant_id,enabled,version) VALUES(1,'','',0,0)");
            } catch (Exception ignored) {}
        }
    }

    // ── 目录（面向用户）────────────────────────────────────────────────────

    public Map<String, Object> catalog() {
        ensureConfig();
        Map<String, Object> cfg = jdbc.queryForMap("SELECT * FROM shop_config WHERE id=1");
        boolean enabled = isTrue(cfg.get("enabled")) && merchantKey() != null;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id,name,usd_value,price_cents,warranty_policy FROM shop_products WHERE enabled=1 ORDER BY sort_order,price_cents,id");
        List<Map<String, Object>> catalog = new ArrayList<>();
        for (Map<String, Object> p : rows) {
            int usd = ((Number) p.get("usd_value")).intValue();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", p.get("id"));
            item.put("name", p.get("name"));
            item.put("warrantyPolicy",p.get("warranty_policy")==null?"":p.get("warranty_policy"));
            item.put("price", ShopSignatures.money(((Number) p.get("price_cents")).intValue()));
            item.put("available", availableStock(usd) > 0);
            catalog.add(item);
        }
        return Map.of("enabled", enabled ? 1 : 0, "products", catalog);
    }

    // Keep catalog, checkout eligibility and allocation in agreement.
    private static final String SELLABLE_CARDS =
            " FROM platform_cards p " +
            "JOIN card_inventory i ON i.id=p.inventory_id " +
            "JOIN inventory_denominations d ON d.inventory_id=i.id " +
            "LEFT JOIN card_inventory_meta m ON m.inventory_id=i.id " +
            "LEFT JOIN orders r ON r.card_hash=i.card_hash " +
            "LEFT JOIN shop_orders o ON o.platform_card_id=p.id " +
            "WHERE p.state='ACTIVE' AND p.manually_issued=FALSE AND d.usd_value=? AND o.id IS NULL " +
            "AND NOT EXISTS (SELECT 1 FROM upstream_card_issues u WHERE u.inventory_id=i.id) AND r.id IS NULL AND COALESCE(m.deleted,FALSE)=FALSE AND m.email_enc IS NULL";

    long availableStock(int usdValue) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*)" + SELLABLE_CARDS,
                Long.class, usdValue);
        return count == null ? 0 : count;
    }

    // ── 建单 ────────────────────────────────────────────────────────────────

    @Transactional
    public Map<String, Object> create(Create req) {
        if (req == null) throw new BizException(422, "请选择商品和支付方式");
        String email=req.email()==null?"":req.email().trim();
        if(email.length()>254||!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))throw new BizException(422,"Please enter a valid receipt email");
        String tokenHash = hashToken(req.token());
        ensureConfig();

        Map<String, Object> cfg = jdbc.queryForMap("SELECT * FROM shop_config WHERE id=1 FOR UPDATE");
        if (!isTrue(cfg.get("enabled")) || merchantKey() == null)
            throw new BizException(503, "在线购买暂未开放");
        if (!Set.of("alipay", "wxpay").contains(req.payType()))
            throw new BizException(422, "请选择支付宝或微信支付");

        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT order_no FROM shop_orders WHERE token_hash=?", tokenHash);
        if (!existing.isEmpty()) return status(req.token());

        List<Map<String, Object>> products = jdbc.queryForList(
                "SELECT * FROM shop_products WHERE id=? AND enabled=1", req.productId());
        if (products.isEmpty()) throw new BizException(422, "商品暂不可购买");
        Map<String, Object> p = products.get(0);

        int usd = ((Number) p.get("usd_value")).intValue();
        if (availableStock(usd) <= 0) throw new BizException(409, "库存暂不足，请稍后再试");

        String orderNo = "P" + UUID.randomUUID().toString().replace("-", "");
        LocalDateTime ts = now();
        jdbc.update(
                "INSERT INTO shop_orders(order_no,token_hash,product_id,usd_value,price_cents," +
                "gateway,merchant_id,pay_type,state,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,'UNPAID',?,?)",
                orderNo, tokenHash,
                p.get("id"), usd, p.get("price_cents"),
                cfg.get("gateway"), cfg.get("merchant_id"),
                req.payType(), ts, ts);
        jdbc.update("INSERT INTO shop_receipt_mail(order_no,email_enc,state,attempts,next_attempt) VALUES(?,?,'WAITING',0,CURRENT_TIMESTAMP)",orderNo,crypto.encrypt(email));
        return status(req.token());
    }

    // ── 状态查询 ─────────────────────────────────────────────────────────────

    public Map<String, Object> status(String token) {
        Map<String, Object> row = byToken(token);
        String state = (String) row.get("state");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderNo", row.get("order_no"));
        result.put("price", java.math.BigDecimal.valueOf(((Number)row.get("price_cents")).longValue(),2).toPlainString());
        var productNames=jdbc.queryForList("SELECT name FROM shop_products WHERE id=?",String.class,row.get("product_id"));
        result.put("productName", productNames.isEmpty()?"充值套餐":productNames.get(0));

        result.put("state", state);
        result.put("statusText", switch (state) {
            case "UNPAID" -> "等待支付";
            case "PAID_WAIT_CARD" -> "支付成功，正在分配卡密";
            case "READY" -> "支付成功，卡密已准备好";
            default -> "请联系管理员";
        });
        if ("UNPAID".equals(state)) {
            Object created = row.get("created_at");
            LocalDateTime createdAt = created instanceof LocalDateTime ldt ? ldt
                    : ((java.sql.Timestamp) created).toLocalDateTime();
            result.put("expired", createdAt.isBefore(now().minusMinutes(15)));
        }
        if ("READY".equals(state)) {
            Long cardId = row.get("platform_card_id") == null ? null
                    : ((Number) row.get("platform_card_id")).longValue();
            if (cardId != null) {
                List<Map<String, Object>> cards = jdbc.queryForList(
                        "SELECT card_enc FROM platform_cards WHERE id=?", cardId);
                if (!cards.isEmpty()) {
                    result.put("cardCode", crypto.decrypt((byte[]) cards.get(0).get("card_enc")));
                }
            }
        }
        return result;
    }

    // ── 易支付回调 ───────────────────────────────────────────────────────────

    @Transactional
    public boolean notify(Map<String, String> fields) {
        String number = fields.get("out_trade_no");
        if (number == null || !number.matches("P[a-f0-9]{32}")) return false;

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM shop_orders WHERE order_no=? FOR UPDATE", number);
        if (rows.isEmpty()) return false;
        Map<String, Object> o = rows.get(0);

        String key = merchantKey();
        if (key == null || !ShopSignatures.verify(fields, key)) return false;

        if (!Objects.equals(o.get("merchant_id"), fields.get("pid"))
                || !Objects.equals(o.get("pay_type"), fields.get("type"))
                || !"TRADE_SUCCESS".equals(fields.get("trade_status"))) return false;

        int amount;
        try { amount = ShopSignatures.cents(fields.get("money")); }
        catch (Exception e) { return false; }
        if (amount != ((Number) o.get("price_cents")).intValue()) return false;

        String trade = fields.get("trade_no");
        if (trade == null || !trade.matches("[A-Za-z0-9_-]{1,128}")) return false;

        if (!"UNPAID".equals(o.get("state"))) {
            return trade.equals(o.get("gateway_trade_no"));
        }

        String fp = crypto.fingerprint(o.get("gateway") + "|" + o.get("merchant_id") + "|" + trade);
        Long dup = jdbc.queryForObject("SELECT COUNT(*) FROM shop_orders WHERE trade_fingerprint=?", Long.class, fp);
        if (dup != null && dup > 0) return false;

        jdbc.update("UPDATE shop_orders SET state='PAID_WAIT_CARD',gateway_trade_no=?,trade_fingerprint=?,paid_at=?,updated_at=? WHERE order_no=? AND state='UNPAID'",
                trade, fp, now(), now(), number);

        assignCard(number, ((Number) o.get("usd_value")).intValue());
        return true;
    }

    // ── 分配平台卡 ────────────────────────────────────────────────────────────

    @Transactional
    public void assignCard(String orderNo, int usdValue) {
        List<Map<String, Object>> orders = jdbc.queryForList(
                "SELECT state FROM shop_orders WHERE order_no=? FOR UPDATE", orderNo);
        if (orders.isEmpty() || !"PAID_WAIT_CARD".equals(orders.get(0).get("state"))) return;

        List<Map<String, Object>> cards = jdbc.queryForList(
                "SELECT p.id" + SELLABLE_CARDS + " ORDER BY p.id ASC LIMIT 1 FOR UPDATE SKIP LOCKED",
                usdValue);
        if (cards.isEmpty()) return;

        long cardId = ((Number) cards.get(0).get("id")).longValue();
        jdbc.update("UPDATE shop_orders SET state='READY',platform_card_id=?,updated_at=? WHERE order_no=? AND state='PAID_WAIT_CARD'",
                cardId, now(), orderNo);
    }

    // ── 管理员 ───────────────────────────────────────────────────────────────

    public Map<String, Object> adminSettings() {
        ensureConfig();
        Map<String, Object> cfg = jdbc.queryForMap("SELECT * FROM shop_config WHERE id=1");
        List<Map<String, Object>> products = jdbc.queryForList(
                "SELECT * FROM shop_products ORDER BY sort_order,price_cents,id");
        return Map.of(
                "gateway", cfg.getOrDefault("gateway", ""),
                "merchantId", cfg.getOrDefault("merchant_id", ""),
                "keyConfigured", merchantKey() != null,
                "enabled", isTrue(cfg.get("enabled")),
                "version", ((Number) cfg.get("version")).intValue(),
                "products", products);
    }

    @Transactional
    public Map<String, Object> updateSettings(SettingsUpdate input) {
        ensureConfig();
        Map<String, Object> old = jdbc.queryForMap("SELECT * FROM shop_config WHERE id=1 FOR UPDATE");
        if (input.version() != ((Number) old.get("version")).intValue())
            throw new BizException(409, "配置已变化，请刷新后重试");

        String gateway = input.gateway() == null ? "" : input.gateway().trim().replaceAll("/+$", "");
        if (!gateway.isEmpty()) {
            try {
                java.net.URI uri = java.net.URI.create(gateway);
                if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                        || uri.getUserInfo() != null || gateway.length() > 400)
                    throw new IllegalArgumentException();
            } catch (Exception e) {
                throw new BizException(422, "请输入正确的 HTTPS 支付平台地址");
            }
        }
        String pid = input.merchantId() == null ? "" : input.merchantId().trim();
        if (!pid.isEmpty() && !pid.matches("[0-9]{1,32}"))
            throw new BizException(422, "商户 ID 格式不正确");
        if (merchantKey() == null && input.enabled())
            throw new BizException(422, "请先配置商户密钥（PAYMENT_MERCHANT_KEY 环境变量）");

        jdbc.update("UPDATE shop_config SET gateway=?,merchant_id=?,enabled=?,version=version+1 WHERE id=1",
                gateway, pid, input.enabled());
        return adminSettings();
    }

    @Transactional
    public Map<String, Object> saveProducts(List<ProductInput> items) {
        if (items == null || items.isEmpty()) throw new BizException(422, "产品列表不能为空");
        for (ProductInput p : items) {
            if (p.name() == null || p.name().isBlank()) throw new BizException(422, "产品名称不能为空");
            if (p.usdValue() <= 0) throw new BizException(422, "面额必须大于 0");
            if (p.priceCents() < 1) throw new BizException(422, "售价不能低于 0.01 元");
            String warranty=p.warrantyPolicy()==null?"":p.warrantyPolicy().trim();
            if(warranty.length()>1000)throw new BizException(422,"Warranty policy max 1000 characters");
            if (p.id() != null && p.id() > 0) {
                jdbc.update("UPDATE shop_products SET name=?,usd_value=?,price_cents=?,enabled=?,sort_order=?,warranty_policy=? WHERE id=?",
                        p.name().trim(), p.usdValue(), p.priceCents(), p.enabled(), p.sortOrder(), warranty, p.id());
            } else {
                jdbc.update("INSERT INTO shop_products(name,usd_value,price_cents,enabled,sort_order,warranty_policy) VALUES(?,?,?,?,?,?)",
                        p.name().trim(), p.usdValue(), p.priceCents(), p.enabled(), p.sortOrder(), warranty);
            }
        }
        return adminSettings();
    }

    public void deleteProduct(int id) {
        Long used = jdbc.queryForObject("SELECT COUNT(*) FROM shop_orders WHERE product_id=?", Long.class, id);
        if (used != null && used > 0) throw new BizException(409, "该产品已有订单，无法删除");
        jdbc.update("DELETE FROM shop_products WHERE id=?", id);
    }

    public Map<String, Object> adminOrders(int page, int pageSize) {
        cn.lkx.kami.service.AdminCardQueries.validatePage(page, pageSize);
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM shop_orders WHERE state='READY'", Long.class);
        int actualPage = (int) Math.min(page, Math.max(1, (total + pageSize - 1) / pageSize));
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT o.order_no, o.usd_value, p.name AS product_name, o.price_cents, o.pay_type, o.state, " +
                "o.gateway_trade_no, o.created_at, o.paid_at, pc.masked AS card_masked, pc.card_enc " +
                "FROM shop_orders o " +
                "LEFT JOIN shop_products p ON p.id=o.product_id " +
                "LEFT JOIN platform_cards pc ON pc.id=o.platform_card_id " +
                "WHERE o.state='READY' ORDER BY o.created_at DESC, o.id DESC LIMIT ? OFFSET ?",
                pageSize, (actualPage - 1) * pageSize);
        for (Map<String, Object> row : rows) {
            byte[] enc = (byte[]) row.remove("card_enc");
            if ("READY".equals(row.get("state")) && enc != null)
                row.put("card_code", crypto.decrypt(enc));
        }
        return Map.of("items", rows, "total", total, "page", actualPage, "pageSize", pageSize);
    }

    // ── 辅助 ─────────────────────────────────────────────────────────────────

    String hashToken(String token) {
        if (token == null || !token.matches("[a-f0-9]{64}"))
            throw new BizException(422, "购买凭证无效，请从购买页重新发起");
        return crypto.fingerprint(token);
    }

    private Map<String, Object> byToken(String token) {
        return jdbc.queryForList("SELECT * FROM shop_orders WHERE token_hash=?", hashToken(token))
                .stream().findFirst()
                .orElseThrow(() -> new BizException(404, "未找到支付订单"));
    }

    static boolean isTrue(Object v) {
        return Boolean.TRUE.equals(v) || "1".equals(String.valueOf(v));
    }

    static String merchantKey() {
        String k = System.getenv("PAYMENT_MERCHANT_KEY");
        return (k == null || k.isBlank()) ? null : k;
    }

    public record Create(String token, int productId, String payType, String email) {}
    public record SettingsUpdate(String gateway, String merchantId, boolean enabled, int version) {}
    public record ProductInput(Integer id, String name, int usdValue, int priceCents, boolean enabled, int sortOrder, String warrantyPolicy) {}
}
