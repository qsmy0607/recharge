package cn.lkx.kami.payments;

import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import cn.lkx.kami.support.ProductNames;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

@Service
public class PaymentSettings {
    private final JdbcTemplate jdbc;
    private final CryptoService crypto;

    public PaymentSettings(JdbcTemplate jdbc, CryptoService crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    private void initialize() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM payment_config", Long.class);
        if (count == null || count == 0) {
            try {
                jdbc.update("INSERT INTO payment_config(id,gateway,merchant_id,enabled,version) VALUES(1,'','',FALSE,0)");
            } catch (DuplicateKeyException ignored) {}
        }
        for (ProductKinds.Kind kind : ProductKinds.ALL) {
            Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM payment_products WHERE id=?", Long.class, kind.id());
            if (exists == null || exists == 0) {
                try {
                    jdbc.update("INSERT INTO payment_products(id,name,provider,expected_product,price_cents,enabled) VALUES(?,?,'all',?,?,TRUE)",
                            kind.id(), kind.name(), kind.id(), kind.cents() > 0 ? kind.cents() : null);
                } catch (DuplicateKeyException ignored) {}
            }
        }
    }

    public View view() {
        initialize();
        Map<String, Object> c = jdbc.queryForMap("SELECT * FROM payment_config WHERE id=1");
        boolean keyConfigured = System.getenv("PAYMENT_MERCHANT_KEY") != null
                && !System.getenv("PAYMENT_MERCHANT_KEY").isBlank();
        boolean enabled = Boolean.TRUE.equals(c.get("enabled"))
                || "1".equals(String.valueOf(c.get("enabled")));
        return new View(
                (String) c.get("gateway"),
                (String) c.get("merchant_id"),
                keyConfigured,
                enabled,
                ((Number) c.get("version")).intValue(),
                products());
    }

    private List<Product> products() {
        return jdbc.query(
                "SELECT id,name,provider,expected_product,price_cents,enabled FROM payment_products " +
                "WHERE id IN ('plus20','pro100','pro200','pro500') ORDER BY price_cents,id",
                (rs, n) -> new Product(
                        rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getObject(5) == null ? "" : PaymentSignatures.money(rs.getInt(5)),
                        rs.getBoolean(6)));
    }

    public Map<String, Object> catalog() {
        View v = view();
        List<SaleProduct> list = new ArrayList<>();
        for (Product p : v.products()) {
            if ("pro500".equals(p.id()) || !p.enabled() || p.price().isBlank()) continue;
            list.add(new SaleProduct(p.id(), ProductNames.display("all", p.name()), p.price(), available(p.id()) > 0));
        }
        return Map.of("enabled", v.enabled() && v.keyConfigured() ? 1 : 0, "products", list);
    }

    public long available(String product) {
        String filter = ProductKinds.known(product) ? "t.product_id=?" : "i.provider=?";
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM card_inventory i " +
                "LEFT JOIN card_inventory_products t ON t.inventory_id=i.id " +
                "LEFT JOIN orders o ON o.card_hash=i.card_hash " +
                "LEFT JOIN card_inventory_meta m ON m.inventory_id=i.id " +
                "LEFT JOIN payment_allocations a ON a.card_hash=i.card_hash " +
                "LEFT JOIN payment_stock_exclusions x ON x.card_hash=i.card_hash " +
                "WHERE " + filter + " AND o.id IS NULL AND m.email_enc IS NULL " +
                "AND NOT EXISTS(SELECT 1 FROM upstream_card_issues u WHERE u.inventory_id=i.id) AND COALESCE(m.deleted,FALSE)=FALSE AND a.card_hash IS NULL AND x.card_hash IS NULL",
                Long.class, product);
        return count == null ? 0L : count;
    }

    @Transactional
    public View update(Update input) {
        initialize();
        Map<String, Object> old = jdbc.queryForMap("SELECT * FROM payment_config WHERE id=1 FOR UPDATE");
        if (input == null || input.version() != ((Number) old.get("version")).intValue()) {
            throw new BizException(409, "支付配置已变化，请刷新后重试");
        }
        String gateway = input.gateway() == null ? "" : input.gateway().trim().replaceAll("/+$", "");
        try {
            URI uri = URI.create(gateway);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || gateway.length() > 400) {
                throw new IllegalArgumentException();
            }
        } catch (Exception e) {
            throw new BizException(422, "请输入正确的HTTPS支付平台地址");
        }
        String pid = input.merchantId() == null ? "" : input.merchantId().trim();
        if (!pid.matches("[0-9]{1,32}")) {
            throw new BizException(422, "商户ID格式不正确");
        }
        String envKey = System.getenv("PAYMENT_MERCHANT_KEY");
        if (envKey == null || envKey.isBlank()) {
            throw new BizException(422, "请先配置商户密钥");
        }
        if (envKey.length() < 16 || envKey.length() > 128) {
            throw new BizException(422, "商户密钥长度不正确");
        }
        if (input.products() == null || input.products().size() != 4) {
            throw new BizException(422, "请完整配置四种充值套餐");
        }
        HashSet<String> seen = new HashSet<>();
        boolean any = false;
        for (Product p : input.products()) {
            ProductKinds.require(p.id());
            if (!seen.add(p.id())) throw new BizException(422, "商品编号重复或无效");
            String name = p.name() == null ? "" : p.name().trim();
            if (name.isBlank() || name.getBytes(StandardCharsets.UTF_8).length > 120) {
                throw new BizException(422, "请填写商品名称和套餐识别词");
            }
            Integer cents = p.price() == null || p.price().isBlank() ? null : PaymentSignatures.cents(p.price());
            if (p.enabled() && cents == null) throw new BizException(422, "启用的商品必须设置售价");
            jdbc.update("UPDATE payment_products SET name=?,provider=?,expected_product=?,price_cents=?,enabled=? WHERE id=?",
                    name, "all", p.id(), cents, p.enabled(), p.id());
            any |= p.enabled();
        }
        if (input.enabled() && !any) {
            throw new BizException(422, "至少启用一个已配置售价的商品");
        }
        jdbc.update("UPDATE payment_config SET gateway=?,merchant_id=?,key_enc=NULL,enabled=?,version=version+1 WHERE id=1",
                gateway, pid, input.enabled());
        return view();
    }

    public record View(String gateway, String merchantId, boolean keyConfigured, boolean enabled, int version, List<Product> products) {}
    public record Update(String gateway, String merchantId, String merchantKey, boolean enabled, int version, List<Product> products) {}
    public record Product(String id, String name, String provider, String expectedProduct, String price, boolean enabled) {}
    public record SaleProduct(String id, String name, String price, boolean available) {}
}
