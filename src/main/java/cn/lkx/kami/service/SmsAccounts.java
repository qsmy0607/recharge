package cn.lkx.kami.service;

import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Service
public class SmsAccounts {
    private final JdbcTemplate db;
    private final CryptoService crypto;
    private final TransactionTemplate tx;
    static final String COLUMNS = "email_hash,order_id,state,activation_id,phone,code_enc,expires_at,"
            + "next_check,updated_at,owner_id,service_code,country_id,price,created_at";

    public SmsAccounts(JdbcTemplate db, CryptoService crypto, PlatformTransactionManager manager) {
        this.db = db;
        this.crypto = crypto;
        this.tx = new TransactionTemplate(manager);
    }

    public void identify(String email, boolean recharge) {
        String hash = crypto.fingerprint(email);
        try {
            db.update("INSERT INTO sms_accounts(email_hash,email_enc) VALUES (?,?)", hash, crypto.encrypt(email));
        } catch (DuplicateKeyException existing) {
            db.update("UPDATE sms_accounts SET email_enc=? WHERE email_hash=?", crypto.encrypt(email), hash);
        }
        if (recharge) {
            db.update("""
                    UPDATE sms_accounts SET credits=credits+1,recharge_granted=TRUE
                    WHERE email_hash=? AND recharge_granted=FALSE
                    """, hash);
        }
    }

    public record Balance(int remaining, int reserved, int received, boolean enabled) {}

    public Balance balance(String hash) {
        var accounts = db.queryForList("SELECT credits,enabled FROM sms_accounts WHERE email_hash=?", hash);
        if (accounts.isEmpty()) return new Balance(0, 0, 0, false);
        Map<String, Object> account = accounts.get(0);
        int used = db.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT state FROM sms_claims WHERE email_hash=?
                    UNION ALL SELECT state FROM sms_order_history WHERE email_hash=?
                ) orders WHERE state IN ('RECEIVED','FINISHED')
                """, Integer.class, hash, hash);
        int reserved = db.queryForObject("""
                SELECT COUNT(*) FROM sms_claims WHERE email_hash=? AND state IN ('WAITING','PURCHASE_UNKNOWN')
                """, Integer.class, hash);
        return new Balance(Math.max(0, ((Number) account.get("credits")).intValue() - used - reserved),
                reserved, used, Boolean.TRUE.equals(account.get("enabled"))
                    || account.get("enabled") instanceof Number n && n.intValue() != 0);
    }

    public boolean reserve(String hash, String id, String owner, String expectedOrderId,
                           String service, int country, BigDecimal price) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            if (db.queryForList("SELECT email_hash FROM sms_accounts WHERE email_hash=? FOR UPDATE", hash).isEmpty()) {
                throw new BizException(403, "该邮箱暂无接码资格");
            }
            var current = db.queryForList("SELECT order_id,state FROM sms_claims WHERE email_hash=? FOR UPDATE", hash);
            String actualId = current.isEmpty() ? null : (String) current.get(0).get("order_id");
            if (!java.util.Objects.equals(actualId, expectedOrderId)) return false;
            if (!current.isEmpty() && List.of("WAITING", "PURCHASE_UNKNOWN").contains(current.get(0).get("state"))) {
                return false;
            }
            Balance balance = balance(hash);
            if (!balance.enabled()) throw new BizException(403, "该邮箱的接码资格已停用");
            if (balance.remaining() < 1) throw new BizException(409, "该邮箱暂无剩余接码次数");
            if (!current.isEmpty()) {
                db.update("INSERT INTO sms_order_history(" + COLUMNS + ") SELECT " + COLUMNS
                        + " FROM sms_claims WHERE email_hash=?", hash);
                db.update("DELETE FROM sms_claims WHERE email_hash=?", hash);
            }
            db.update("""
                    INSERT INTO sms_claims(email_hash,order_id,owner_id,state,service_code,country_id,price)
                    VALUES (?,?,?,'PURCHASE_UNKNOWN',?,?,?)
                    """, hash, id, owner, service, country, price);
            return true;
        }));
    }

    public void restoreRejectedReactivation(String hash, String rejectedId, String originalId) {
        tx.executeWithoutResult(status -> {
            db.queryForList("SELECT email_hash FROM sms_accounts WHERE email_hash=? FOR UPDATE", hash);
            if (db.update("UPDATE sms_claims SET state='REJECTED' WHERE order_id=? AND state='PURCHASE_UNKNOWN'", rejectedId) != 1) return;
            db.update("INSERT INTO sms_order_history(" + COLUMNS + ") SELECT " + COLUMNS
                    + " FROM sms_claims WHERE order_id=?", rejectedId);
            db.update("DELETE FROM sms_claims WHERE order_id=?", rejectedId);
            db.update("INSERT INTO sms_claims(" + COLUMNS + ") SELECT " + COLUMNS
                    + " FROM sms_order_history WHERE order_id=? AND email_hash=?", originalId, hash);
            db.update("DELETE FROM sms_order_history WHERE order_id=? AND email_hash=?", originalId, hash);
        });
    }

    public void add(String email) {
        String hash = crypto.fingerprint(email);
        try {
            db.update("INSERT INTO sms_accounts(email_hash,email_enc,credits) VALUES (?,?,1)",
                    hash, crypto.encrypt(email));
        } catch (DuplicateKeyException duplicate) {
            throw new BizException(409, "该邮箱已存在，请使用增加次数");
        }
    }

    public void change(String hash, String action) {
        String sql = switch (action) {
            case "ADD" -> "UPDATE sms_accounts SET credits=credits+1 WHERE email_hash=? AND credits<1000000";
            case "ENABLE" -> "UPDATE sms_accounts SET enabled=TRUE WHERE email_hash=?";
            case "DISABLE" -> "UPDATE sms_accounts SET enabled=FALSE WHERE email_hash=?";
            default -> throw new BizException(422, "无效的额度操作");
        };
        if (db.update(sql, hash) == 0 && db.queryForList(
                "SELECT email_hash FROM sms_accounts WHERE email_hash=?", hash).isEmpty()) {
            throw new BizException(404, "邮箱不存在");
        }
    }

    public record Email(String hash, String email, int credits, int remaining, int reserved,
                        int received, boolean enabled, boolean rechargeGranted, Object lastReceived) {}
    public record Page(List<Email> items, long total, int page, int pageSize) {}

    public Page emails(String query, int page) {
        if (page < 1 || page > 100000) throw new BizException(422, "无效的页码");
        String search = query == null ? "" : query.strip();
        if (search.length() > 254) throw new BizException(422, "搜索内容过长");
        // Exact email lookup uses the stored fingerprint, avoiding decrypting the full address list.
        String where = search.isEmpty() ? "" : " WHERE email_hash=?";
        Object[] args = search.isEmpty() ? new Object[]{} : new Object[]{crypto.fingerprint(search.toLowerCase(java.util.Locale.ROOT))};
        long total = db.queryForObject("SELECT COUNT(*) FROM sms_accounts" + where, Long.class, args);
        int actual = (int) Math.min(page, Math.max(1, (total + 19) / 20));
        var values = new java.util.ArrayList<Object>(java.util.Arrays.asList(args));
        values.add((actual - 1) * 20);
        var rows = db.queryForList("SELECT * FROM sms_accounts" + where + " ORDER BY updated_at DESC,email_hash LIMIT 20 OFFSET ?",
                values.toArray());
        var items = new java.util.ArrayList<Email>();
        for (var row : rows) {
            String hash = (String) row.get("email_hash");
            Balance balance = balance(hash);
            Object last = db.queryForObject("""
                    SELECT MAX(updated_at) FROM (
                        SELECT state,updated_at FROM sms_claims WHERE email_hash=?
                        UNION ALL SELECT state,updated_at FROM sms_order_history WHERE email_hash=?
                    ) orders WHERE state IN ('RECEIVED','FINISHED')
                    """, java.sql.Timestamp.class, hash, hash);
            items.add(new Email(hash, crypto.decrypt((byte[]) row.get("email_enc")),
                    ((Number) row.get("credits")).intValue(), balance.remaining(), balance.reserved(), balance.received(),
                    balance.enabled(), Boolean.TRUE.equals(row.get("recharge_granted"))
                        || row.get("recharge_granted") instanceof Number n && n.intValue() != 0, last));
        }
        return new Page(items, total, actual, 20);
    }
}
