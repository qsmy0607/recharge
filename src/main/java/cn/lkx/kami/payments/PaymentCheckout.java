package cn.lkx.kami.payments;

import cn.lkx.kami.support.CryptoService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Service
public class PaymentCheckout {
    private final JdbcTemplate jdbc;
    private final CryptoService crypto;
    private final PaymentService payments;
    private final PaymentQrGateway gateway;
    private final TransactionTemplate tx;
    private final String base;

    public PaymentCheckout(JdbcTemplate jdbc, CryptoService crypto, PaymentService payments,
                           PaymentQrGateway gateway, PlatformTransactionManager manager,
                           @Value("${kami.payment-public-base:https://example.invalid/kami}") String base) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.payments = payments;
        this.gateway = gateway;
        this.tx = new TransactionTemplate(manager);
        this.tx.setIsolationLevel(2);
        this.base = base.replaceAll("/+$", "");
    }

    public Qr open(String token, String clientIp) {
        Claim claim = tx.execute(s -> {
            Map<String, Object> source = payments.byToken(token);
            String no = (String) source.get("order_no");
            Map<String, Object> order = jdbc.queryForMap(
                    "SELECT * FROM payment_orders WHERE order_no=? FOR UPDATE", no);
            Map<String, Object> st = payments.status(token);
            if (!"UNPAID".equals(order.get("state"))
                    || !"UNPAID".equals(st.get("state"))
                    || !Boolean.TRUE.equals(st.get("checkoutAvailable"))) {
                throw PaymentQrGateway.unavailable();
            }
            List<Map<String, Object>> cache = jdbc.queryForList(
                    "SELECT * FROM payment_checkouts WHERE order_no=? FOR UPDATE", no);
            if (!cache.isEmpty()) {
                Map<String, Object> row = cache.get(0);
                if ("READY".equals(row.get("state"))) {
                    return new Claim(order, crypto.decrypt((byte[]) row.get("qr_enc")));
                }
                throw PaymentQrGateway.unavailable();
            }
            jdbc.update("INSERT INTO payment_checkouts(order_no,state,created_at,updated_at) VALUES(?,'CREATING',?,?)",
                    no, now(), now());
            return new Claim(order, null);
        });

        assert claim != null;
        Map<String, Object> order = claim.order();
        String no = (String) order.get("order_no");
        String type = (String) order.get("pay_type");
        if (claim.cached() != null) return new Qr(no, type, claim.cached());

        try {
            TreeMap<String, String> fields = new TreeMap<>();
            fields.put("pid", (String) order.get("merchant_id"));
            fields.put("type", type);
            fields.put("out_trade_no", no);
            fields.put("notify_url", base + "/api/payments/notify");
            fields.put("return_url", base + "/payment/?purchase=" + token);
            fields.put("name", (String) order.get("name"));
            fields.put("money", PaymentSignatures.money(((Number) order.get("price_cents")).intValue()));
            fields.put("clientip", clientIp == null || clientIp.isBlank() ? "127.0.0.1" : clientIp);
            fields.put("device", "pc");
            fields.put("method", "web");
            String merchantKey = System.getenv("PAYMENT_MERCHANT_KEY");
            if (merchantKey == null) throw PaymentQrGateway.unavailable();
            fields.put("sign", PaymentSignatures.sign(fields, merchantKey));
            fields.put("sign_type", "MD5");
            PaymentQrGateway.Code code = gateway.create((String) order.get("gateway"), fields);
            if (!PaymentQrGateway.safeQr(code.qrText(), type)) throw PaymentQrGateway.unavailable();
            jdbc.update("UPDATE payment_checkouts SET state='READY',qr_enc=?,gateway_trade_no=?,updated_at=? WHERE order_no=? AND state='CREATING'",
                    crypto.encrypt(code.qrText()), code.tradeNo(), now(), no);
            return new Qr(no, type, code.qrText());
        } catch (Exception e) {
            jdbc.update("UPDATE payment_checkouts SET state='UNKNOWN',updated_at=? WHERE order_no=? AND state='CREATING'",
                    now(), no);
            throw PaymentQrGateway.unavailable();
        }
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private record Claim(Map<String, Object> order, String cached) {}
    public record Qr(String orderNo, String payType, String qrText) {}
}
