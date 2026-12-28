package cn.lkx.kami.service;

import cn.lkx.kami.payments.ProductKinds;
import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
public class CardInventory {
    private final JdbcTemplate jdbc;
    private final CryptoService crypto;

    public CardInventory(JdbcTemplate jdbc, CryptoService crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    public static String provider(String value) {
        if (value == null || !Set.of("kami", "xiaoxin", "charles", "easysub", "liuli").contains(value)) {
            throw new BizException(422, "请选择 plus-88、北辰(十二点醒)、Charles、EasySub 或 liuli 渠道");
        }
        return value;
    }

    public static String card(String value) {
        String c = value == null ? "" : value.trim();
        if (!c.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BizException(422, "卡密格式不正确，请一行一张输入，单张不超过64个字符");
        }
        if (c.toUpperCase(Locale.ROOT).startsWith("DEMO-")) {
            throw new BizException(422, "DEMO 测试卡密仅可在演示页使用");
        }
        return c;
    }

    public static String mask(String value) {
        return value.length() < 9 ? "****" : value.substring(0, 4) + "••••" + value.substring(value.length() - 4);
    }

    public String boundProvider(String card) {
        assertRechargeAllowed(card);
        return providerBinding(card);
    }

    private String providerBinding(String card) {
        String hash = crypto.fingerprint(card);
        List<String> inv = jdbc.queryForList("SELECT provider FROM card_inventory WHERE card_hash=?", String.class, hash);
        List<String> ord = jdbc.queryForList("SELECT channel FROM orders WHERE card_hash=?", String.class, hash);
        if (!inv.isEmpty() && !ord.isEmpty() && !inv.get(0).equals(ord.get(0))) {
            throw new BizException(409, "卡密渠道绑定冲突，请联系管理员核验");
        }
        if (!ord.isEmpty()) return ord.get(0);
        if (!inv.isEmpty()) return inv.get(0);
        return null;
    }

    public void assertRechargeAllowed(String card) {
        assertHashAllowed(jdbc, crypto.fingerprint(card));
    }

    public static void assertHashAllowed(JdbcTemplate jdbc, String hash) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT m.deleted, m.email_enc FROM card_inventory i " +
                "JOIN card_inventory_meta m ON m.inventory_id=i.id WHERE i.card_hash=?", hash);
        for (Map<String, Object> row : rows) {
            Object deleted = row.get("deleted");
            if (Boolean.TRUE.equals(deleted) || (deleted instanceof Number n && n.intValue() != 0)) {
                throw new BizException(409, "该卡密已停用，请联系管理员核验");
            }
            if (row.get("email_enc") != null) {
                throw new BizException(409, "该卡密已登记为已充值，请勿重复提交");
            }
        }
    }

    @Transactional
    public Map<String, Object> add(String channel, String raw) {
        return add(channel, raw, null, null);
    }

    @Transactional
    public Map<String, Object> add(String channel, String raw, String productId, String unitCost) {
        provider(channel);
        if (raw == null || raw.length() > 40000) {
            throw new BizException(422, "请粘贴卡密，单次最多500张");
        }
        Integer costCents = null;
        if (unitCost != null && !unitCost.isBlank()) {
            String money = unitCost.trim();
            if (!money.matches("[0-9]{1,6}(\\.[0-9]{1,2})?")) {
                throw new BizException(422, "单张成本须为0～999999.99元，最多两位小数");
            }
            costCents = new BigDecimal(money).movePointRight(2).intValueExact();
        }
        if (productId != null && !productId.isEmpty()) {
            ProductKinds.require(productId);
        }
        String[] lines = raw.split("\\R");
        List<String> values = Arrays.stream(lines).map(String::trim).filter(v -> !v.isEmpty()).toList();
        if (values.isEmpty() || values.size() > 500) {
            throw new BizException(422, "单次请输入1～500张卡密");
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String v : values) unique.add(card(v));
        int added = 0;
        int duplicates = values.size() - unique.size();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        for (String c : unique) {
            String bound = providerBinding(c);
            if (bound != null && !bound.equals(channel)) {
                throw new BizException(409, "存在已绑定其他渠道的卡密，本批次未导入；请检查渠道选择");
            }
            List<Long> existing = jdbc.queryForList(
                    "SELECT id FROM card_inventory WHERE card_hash=?", Long.class, crypto.fingerprint(c));
            if (!existing.isEmpty()) { duplicates++; continue; }
            try {
                added += jdbc.update(
                        "INSERT INTO card_inventory(card_hash,card_enc,masked,provider,created_at,unit_cost_cents) VALUES(?,?,?,?,?,?)",
                        crypto.fingerprint(c), crypto.encrypt(c), mask(c), channel, now, costCents);
            } catch (DuplicateKeyException ex) {
                duplicates++;
            }
        }
        if (productId != null && !productId.isEmpty()) {
            for (String c : unique) {
                Long id = jdbc.queryForObject(
                        "SELECT id FROM card_inventory WHERE card_hash=?", Long.class, crypto.fingerprint(c));
                if (id == null) continue;
                List<String> kinds = jdbc.queryForList(
                        "SELECT product_id FROM card_inventory_products WHERE inventory_id=?", String.class, id);
                if (kinds.isEmpty()) {
                    jdbc.update("INSERT INTO card_inventory_products(inventory_id,product_id) VALUES(?,?)", id, productId);
                }
            }
        }
        int disabled = 0;
        for (String c : unique) {
            Long disabledCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM card_inventory i JOIN card_inventory_meta m ON m.inventory_id=i.id " +
                    "WHERE i.card_hash=? AND m.deleted=TRUE",
                    Long.class, crypto.fingerprint(c));
            if (disabledCount != null && disabledCount > 0) disabled++;
        }
        return Map.of("added", added, "duplicates", duplicates, "disabled", disabled,
                      "provider", channel, "submitted", false);
    }

    public Optional<Registration> registration(String cardCode) {
        String hash = crypto.fingerprint(cardCode);
        return jdbc.query(
                "SELECT i.masked, m.email_enc, m.updated_at FROM card_inventory i " +
                "JOIN card_inventory_meta m ON m.inventory_id=i.id " +
                "WHERE i.card_hash=? AND m.email_enc IS NOT NULL",
                (rs, n) -> new Registration(
                        rs.getString(1),
                        maskEmail(crypto.decrypt(rs.getBytes(2))),
                        "已充值（手动登记）",
                        rs.getObject(3, LocalDateTime.class).toInstant(ZoneOffset.UTC)),
                hash).stream().findFirst();
    }

    private static String maskEmail(String email) {
        if (email == null || !email.contains("@")) return email;
        int at = email.indexOf('@');
        String local = email.substring(0, at);
        String domain = email.substring(at);
        if (local.length() <= 2) return "**" + domain;
        return local.charAt(0) + "*".repeat(local.length() - 2) + local.charAt(local.length() - 1) + domain;
    }

    public record Registration(String cardMasked, String emailMasked, String statusText, java.time.Instant updatedAt) {}
}
