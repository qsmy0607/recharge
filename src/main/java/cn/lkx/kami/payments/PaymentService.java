package cn.lkx.kami.payments;

import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import cn.lkx.kami.support.ProductNames;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class PaymentService {
    private final JdbcTemplate jdbc;
    private final CryptoService crypto;
    private final PaymentSettings settings;
    private final String base;
    private final PaymentChannelPriority priority;
    private final ApplicationEventPublisher events;

    public PaymentService(JdbcTemplate jdbc, CryptoService crypto, PaymentSettings settings,
                          @Value("${kami.payment-public-base:https://example.invalid/kami}") String base,
                          PaymentChannelPriority priority, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.settings = settings;
        this.base = base.replaceAll("/+$", "");
        this.priority = priority;
        this.events = events;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private String hash(String token) {
        if (token == null || !token.matches("[a-f0-9]{64}")) {
            throw new BizException(422, "支付凭证无效，请从购买入口重试");
        }
        return crypto.fingerprint(token);
    }

    Map<String, Object> byToken(String token) {
        return jdbc.queryForList("SELECT * FROM payment_orders WHERE token_hash=?", hash(token))
                .stream().findFirst()
                .orElseThrow(() -> new BizException(404, "未找到支付订单"));
    }

    @Transactional
    public Map<String, Object> create(Create request) {
        if (request == null) throw new BizException(422, "请选择商品和支付方式");
        String tokenHash = hash(request.token());
        settings.view(); // ensure tables initialized
        Map<String, Object> cfg = jdbc.queryForMap("SELECT * FROM payment_config WHERE id=1 FOR UPDATE");
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT order_no FROM payment_orders WHERE token_hash=?", tokenHash);
        if (!existing.isEmpty()) return status(request.token());
        boolean enabled = Boolean.TRUE.equals(cfg.get("enabled")) || "1".equals(String.valueOf(cfg.get("enabled")));
        if (!enabled || System.getenv("PAYMENT_MERCHANT_KEY") == null) {
            throw new BizException(503, "在线购买暂未开放，请使用已有卡密充值");
        }
        if (!Set.of("alipay", "wxpay").contains(Objects.toString(request.payType(), ""))) {
            throw new BizException(422, "请选择支付宝或微信支付");
        }
        ProductKinds.require(request.productId());
        List<Map<String, Object>> products = jdbc.queryForList(
                "SELECT * FROM payment_products WHERE id=? AND enabled=TRUE", request.productId());
        if (products.isEmpty()) throw new BizException(422, "商品暂不可购买");
        Map<String, Object> p = products.get(0);
        long stock = settings.available(request.productId());
        long waiting = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_orders WHERE product_id=? AND (state='PAID_WAIT_CARD' OR (state='UNPAID' AND created_at>?))",
                Long.class, request.productId(), now().minusMinutes(15)));
        if (stock <= waiting) throw new BizException(409, "库存暂不足，请稍后再试");
        String order = "P" + UUID.randomUUID().toString().replace("-", "");
        LocalDateTime time = now();
        jdbc.update("INSERT INTO payment_orders(order_no,token_hash,product_id,name,provider,expected_product,price_cents,gateway,merchant_id,key_enc,pay_type,state,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,NULL,?,'UNPAID',?,?)",
                order, tokenHash, p.get("id"), p.get("name"), p.get("provider"),
                p.get("expected_product"), p.get("price_cents"),
                cfg.get("gateway"), cfg.get("merchant_id"),
                request.payType(), time, time);
        return status(request.token());
    }

    public Map<String, Object> status(String token) {
        Map<String, Object> row = byToken(token);
        String state = (String) row.get("state");
        String order = (String) row.get("order_no");
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        result.put("orderNo", order);
        result.put("name", ProductNames.display("all", (String) row.get("name")));
        result.put("price", PaymentSignatures.money(((Number) row.get("price_cents")).intValue()));
        result.put("state", state);
        result.put("payType", row.get("pay_type"));
        result.put("statusText", switch (state) {
            case "UNPAID" -> "等待支付";
            case "PAID_WAIT_CARD" -> "支付成功，正在准备充值卡密";
            case "READY" -> "支付成功，卡密已准备好";
            default -> "请联系管理员核验";
        });
        if ("UNPAID".equals(state)) {
            Object created = row.get("created_at");
            LocalDateTime createdAt = created instanceof LocalDateTime ldt ? ldt
                    : ((java.sql.Timestamp) created).toLocalDateTime();
            boolean expired = createdAt.isBefore(now().minusMinutes(15));
            result.put("expired", expired);
            boolean paused = !Boolean.TRUE.equals(jdbc.queryForMap(
                    "SELECT enabled FROM payment_config WHERE id=1").get("enabled"));
            result.put("purchasePaused", paused);
            result.put("checkoutAvailable", !expired && !paused);
        }
        if ("READY".equals(state)) {
            List<Map<String, Object>> cards = jdbc.queryForList(
                    "SELECT i.card_enc, o.order_no AS recharge_no, o.status AS recharge_status " +
                    "FROM payment_allocations a " +
                    "JOIN card_inventory i ON i.id=a.inventory_id " +
                    "LEFT JOIN orders o ON o.card_hash=a.card_hash WHERE a.payment_no=?", order);
            if (cards.isEmpty()) throw new BizException(503, "卡密暂未准备完成，请稍后刷新");
            Map<String, Object> card = cards.get(0);
            result.put("cardCode", crypto.decrypt((byte[]) card.get("card_enc")));
            if (card.get("recharge_no") != null) {
                result.put("rechargeOrderNo", card.get("recharge_no"));
                result.put("rechargeStatus", card.get("recharge_status"));
            }
        }
        return result;
    }

    @Transactional
    public boolean notify(Map<String, String> fields) {
        String number = fields.get("out_trade_no");
        if (number == null || !number.matches("P[a-f0-9]{32}")) return false;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM payment_orders WHERE order_no=? FOR UPDATE", number);
        if (rows.isEmpty()) return false;
        Map<String, Object> o = rows.get(0);
        String merchantKey = System.getenv("PAYMENT_MERCHANT_KEY");
        if (merchantKey == null || !PaymentSignatures.verify(fields, merchantKey)) return false;
        if (!Objects.equals(o.get("merchant_id"), fields.get("pid"))
                || !Objects.equals(o.get("pay_type"), fields.get("type"))
                || !"TRADE_SUCCESS".equals(fields.get("trade_status"))) {
            return false;
        }
        int amount;
        try {
            amount = PaymentSignatures.cents(fields.get("money"));
        } catch (Exception e) {
            return false;
        }
        if (amount != ((Number) o.get("price_cents")).intValue()) return false;
        String trade = fields.get("trade_no");
        if (trade == null || !trade.matches("[A-Za-z0-9_-]{1,128}")) return false;
        if (!"UNPAID".equals(o.get("state"))) {
            return trade.equals(o.get("gateway_trade_no"));
        }
        String fingerprint = crypto.fingerprint(o.get("gateway") + "|" + o.get("merchant_id") + "|" + trade);
        Long dupCount = jdbc.queryForObject("SELECT COUNT(*) FROM payment_orders WHERE trade_fingerprint=?",
                Long.class, fingerprint);
        if (dupCount != null && dupCount > 0) return false;
        jdbc.update("UPDATE payment_orders SET state='PAID_WAIT_CARD',gateway_trade_no=?,trade_fingerprint=?,paid_at=?,updated_at=? WHERE order_no=? AND state='UNPAID'",
                trade, fingerprint, now(), now(), number);
        events.publishEvent(new PaidEvent(number));
        return true;
    }

    public List<Waiting> waiting() {
        return jdbc.query(
                "SELECT order_no, provider, expected_product FROM payment_orders " +
                "WHERE state='PAID_WAIT_CARD' ORDER BY paid_at, order_no LIMIT 5",
                (rs, n) -> new Waiting(rs.getString(1), rs.getString(2), rs.getString(3)));
    }

    public List<Candidate> candidates(Waiting order) {
        return candidates(ProductKinds.known(order.expectedProduct()) ? order.expectedProduct() : order.provider());
    }

    public List<Candidate> candidates(String product) {
        PaymentChannelPriority.View rule = priority.view();
        if (rule.enabled() && ProductKinds.known(product)) {
            List<Candidate> all = new ArrayList<>();
            for (String p : rule.providers()) all.addAll(candidatesFor(product, p));
            return all;
        }
        return candidatesFor(product, null);
    }

    private List<Candidate> candidatesFor(String product, String provider) {
        String filter = ProductKinds.known(product) ? "t.product_id=?" : "i.provider=?";
        List<Object> args = new ArrayList<>();
        args.add(product);
        if (provider != null) {
            filter += " AND i.provider=?";
            args.add(provider);
        }
        return jdbc.query(
                "SELECT i.id, i.card_hash, i.card_enc, i.provider FROM card_inventory i " +
                "LEFT JOIN card_inventory_products t ON t.inventory_id=i.id " +
                "LEFT JOIN orders o ON o.card_hash=i.card_hash " +
                "LEFT JOIN card_inventory_meta m ON m.inventory_id=i.id " +
                "LEFT JOIN payment_allocations a ON a.card_hash=i.card_hash " +
                "LEFT JOIN payment_stock_exclusions x ON x.card_hash=i.card_hash " +
                "WHERE " + filter + " AND o.id IS NULL AND m.email_enc IS NULL " +
                "AND NOT EXISTS(SELECT 1 FROM upstream_card_issues u WHERE u.inventory_id=i.id) AND COALESCE(m.deleted,FALSE)=FALSE AND a.card_hash IS NULL AND x.card_hash IS NULL " +
                "ORDER BY i.created_at ASC, i.id ASC LIMIT 30",
                (rs, n) -> new Candidate(rs.getLong(1), rs.getString(2), rs.getBytes(3), rs.getString(4)),
                args.toArray());
    }

    @Transactional
    public boolean assign(Waiting waiting, Candidate candidate) {
        jdbc.queryForMap("SELECT id FROM payment_config WHERE id=1 FOR UPDATE");
        List<Map<String, Object>> o = jdbc.queryForList(
                "SELECT state, provider, expected_product FROM payment_orders WHERE order_no=? FOR UPDATE",
                waiting.orderNo());
        if (o.isEmpty() || !"PAID_WAIT_CARD".equals(o.get(0).get("state"))) return false;
        List<Map<String, Object>> cards = jdbc.queryForList(
                "SELECT card_hash, provider FROM card_inventory WHERE id=? FOR UPDATE", candidate.id());
        if (cards.isEmpty()
                || !candidate.hash().equals(cards.get(0).get("card_hash"))
                || !candidate.provider().equals(cards.get(0).get("provider"))) return false;
        String expected = (String) o.get(0).get("expected_product");
        if (ProductKinds.known(expected)) {
            Long match = jdbc.queryForObject("SELECT COUNT(*) FROM card_inventory_products WHERE inventory_id=? AND product_id=?",
                    Long.class, candidate.id(), expected);
            if (match == null || match != 1) return false;
        } else if (!o.get(0).get("provider").equals(candidate.provider())) {
            return false;
        }
        Long ordersUsing = jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE card_hash=?", Long.class, candidate.hash());
        Long alloUsing = jdbc.queryForObject("SELECT COUNT(*) FROM payment_allocations WHERE card_hash=?", Long.class, candidate.hash());
        Long excl = jdbc.queryForObject("SELECT COUNT(*) FROM payment_stock_exclusions WHERE card_hash=?", Long.class, candidate.hash());
        if ((ordersUsing != null && ordersUsing > 0) || (alloUsing != null && alloUsing > 0) || (excl != null && excl > 0)) return false;
        Long metaDeleted = jdbc.queryForObject("SELECT COUNT(*) FROM card_inventory_meta WHERE inventory_id=? AND (deleted=TRUE OR email_enc IS NOT NULL)",
                Long.class, candidate.id());
        if (metaDeleted != null && metaDeleted > 0) return false;
        if (!jdbc.queryForList("SELECT inventory_id FROM upstream_card_issues WHERE inventory_id=? FOR UPDATE",candidate.id()).isEmpty())return false;
        jdbc.update("INSERT INTO payment_allocations(card_hash,inventory_id,payment_no,created_at) VALUES(?,?,?,?)",
                candidate.hash(), candidate.id(), waiting.orderNo(), now());
        jdbc.update("UPDATE payment_orders SET state='READY',updated_at=? WHERE order_no=?",
                now(), waiting.orderNo());
        return true;
    }

    @Transactional
    public Map<String, Boolean> acknowledge(String token, String event) {
        if (event == null || !Set.of("DISPLAYED", "FILLED", "COPIED").contains(event)) {
            throw new BizException(422, "回执类型无效");
        }
        Map<String, Object> row = byToken(token);
        String number = (String) row.get("order_no");
        if (!"READY".equals(row.get("state"))) {
            throw new BizException(409, "卡密尚未准备完成，请刷新支付结果");
        }
        Long alloCount = jdbc.queryForObject("SELECT COUNT(*) FROM payment_allocations WHERE payment_no=?", Long.class, number);
        if (alloCount == null || alloCount != 1) throw new BizException(409, "卡密尚未准备完成，请刷新支付结果");
        LocalDateTime stamp = now();
        jdbc.update("INSERT INTO payment_delivery_receipts(payment_no,displayed_at,filled_at,copied_at) VALUES(?,?,?,?) " +
                "ON DUPLICATE KEY UPDATE " +
                "displayed_at=COALESCE(displayed_at,VALUES(displayed_at))," +
                "filled_at=COALESCE(filled_at,VALUES(filled_at))," +
                "copied_at=COALESCE(copied_at,VALUES(copied_at))",
                number,
                "DISPLAYED".equals(event) ? stamp : null,
                "FILLED".equals(event) ? stamp : null,
                "COPIED".equals(event) ? stamp : null);
        return Map.of("acknowledged", true);
    }

    public Map<String, Object> adminOrders() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT p.order_no, p.name, p.price_cents, p.pay_type, p.state, " +
                "p.gateway_trade_no, p.created_at, p.paid_at, " +
                "i.masked AS card_masked, i.card_enc AS private_card, " +
                "o.order_no AS recharge_order_no, o.status AS recharge_status, " +
                "d.displayed_at, d.filled_at, d.copied_at " +
                "FROM payment_orders p " +
                "LEFT JOIN payment_allocations a ON a.payment_no=p.order_no " +
                "LEFT JOIN card_inventory i ON i.id=a.inventory_id " +
                "LEFT JOIN orders o ON o.card_hash=a.card_hash " +
                "LEFT JOIN payment_delivery_receipts d ON d.payment_no=p.order_no " +
                "ORDER BY p.created_at DESC LIMIT 100");
        for (Map<String, Object> row : rows) {
            byte[] encrypted = (byte[]) row.remove("private_card");
            if ("READY".equals(row.get("state")) && encrypted != null) {
                row.put("card_code", crypto.decrypt(encrypted));
            }
            row.put("delivery_state",
                    !"READY".equals(row.get("state")) ? "NOT_READY" :
                    row.get("filled_at") != null ? "FILLED" :
                    row.get("copied_at") != null ? "COPIED" :
                    row.get("displayed_at") != null ? "DISPLAYED" : "NO_RECEIPT");
        }
        return Map.of("items", rows);
    }

    public record Create(String token, String productId, String payType) {}
    public record PaidEvent(String orderNo) {}
    public record Waiting(String orderNo, String provider, String expectedProduct) {}
    public record Candidate(long id, String hash, byte[] encrypted, String provider) {}
}
