package cn.lkx.kami.service;

import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import static org.junit.jupiter.api.Assertions.*;

class SmsAccountsTest {
    private JdbcTemplate db;
    private CryptoService crypto;
    private SmsAccounts accounts;
    private final String email = "quota@example.invalid";
    private String hash;

    @BeforeEach void setup() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:sms-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(source);
        db.execute("""
                CREATE TABLE sms_accounts(email_hash CHAR(64) PRIMARY KEY,email_enc VARBINARY(1024),
                    credits INT DEFAULT 0,recharge_granted BOOLEAN DEFAULT FALSE,enabled BOOLEAN DEFAULT TRUE,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
                """);
        String fields = """
                email_hash CHAR(64),order_id CHAR(36) UNIQUE,state VARCHAR(24),activation_id VARCHAR(80),
                phone VARCHAR(32),code_enc VARBINARY(512),expires_at BIGINT,next_check BIGINT DEFAULT 0,
                updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,owner_id CHAR(36),service_code VARCHAR(40),
                country_id INT,price DECIMAL(12,6),created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                """;
        db.execute("CREATE TABLE sms_claims(" + fields + ",PRIMARY KEY(email_hash))");
        db.execute("CREATE TABLE sms_order_history(" + fields + ",PRIMARY KEY(order_id))");
        var properties = new KamiProperties();
        properties.setDataKey("synthetic-sms-key");
        crypto = new CryptoService(properties);
        hash = crypto.fingerprint(email);
        accounts = new SmsAccounts(db, crypto, new DataSourceTransactionManager(source));
    }

    private boolean reserve(String id, String expected) {
        return accounts.reserve(hash, id, "owner", expected, "dr", 78, new BigDecimal("0.13"));
    }

    @Test void rechargeGrantIsOnceAndAdminCanAddWithoutRecharge() {
        accounts.add(email);
        assertEquals(1, accounts.balance(hash).remaining());
        assertThrows(BizException.class, () -> accounts.add(email));
        accounts.identify(email, true);
        accounts.identify(email, true);
        assertEquals(2, accounts.balance(hash).remaining());
        accounts.change(hash, "ADD");
        assertEquals(3, accounts.balance(hash).remaining());
        accounts.change(hash, "DISABLE");
        assertThrows(BizException.class, () -> reserve("first", null));
        accounts.change(hash, "ENABLE");
        assertTrue(reserve("first", null));
        var result = accounts.emails(email, 1);
        assertEquals(1, result.total());
        assertEquals(email, result.items().get(0).email());
        assertEquals(1, result.items().get(0).reserved());
    }

    @Test void failedAttemptsPreserveQuotaAndHistoryButReceivedConsumesExactlyOne() {
        accounts.add(email);
        assertTrue(reserve("first", null));
        assertEquals(0, accounts.balance(hash).remaining());
        assertEquals(1, accounts.balance(hash).reserved());
        db.update("UPDATE sms_claims SET state='CANCELLED' WHERE order_id='first'");
        assertEquals(1, accounts.balance(hash).remaining());
        assertTrue(reserve("second", "first"));
        assertEquals("CANCELLED", db.queryForObject("SELECT state FROM sms_order_history WHERE order_id='first'", String.class));
        db.update("UPDATE sms_claims SET state='RECEIVED',code_enc=? WHERE order_id='second'", crypto.encrypt("123456"));
        assertEquals(1, accounts.balance(hash).received());
        assertEquals(0, accounts.balance(hash).remaining());
        assertThrows(BizException.class, () -> reserve("third", "second"));
        accounts.change(hash, "ADD");
        assertTrue(reserve("third", "second"));
        assertEquals(1, accounts.balance(hash).received());
        assertEquals(1, accounts.balance(hash).reserved());
        assertEquals("123456", crypto.decrypt(db.queryForObject(
                "SELECT code_enc FROM sms_order_history WHERE order_id='second'", byte[].class)));
        db.update("UPDATE sms_claims SET state='FINISHED' WHERE order_id='third'");
        assertEquals(2, accounts.balance(hash).received());
        assertEquals(0, accounts.balance(hash).remaining());
    }

    @Test void repeatedAndConcurrentRequestsCannotReserveTwice() throws Exception {
        accounts.add(email);
        accounts.change(hash, "ADD");
        var executor = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> { start.await(); return reserve("first", null); });
            var second = executor.submit(() -> { start.await(); return reserve("second", null); });
            start.countDown();
            assertNotEquals(first.get(), second.get());
            assertEquals(1, accounts.balance(hash).reserved());
            assertEquals(1, accounts.balance(hash).remaining());
            // An old concurrent request remains rejected even after the winner has received a code.
            db.update("UPDATE sms_claims SET state='RECEIVED'");
            assertFalse(reserve("late", null));
            assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM sms_order_history", Integer.class));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test void legacySuccessfulClaimStillConsumesOriginalGift() {
        db.update("INSERT INTO sms_accounts(email_hash,credits,recharge_granted) VALUES (?,1,TRUE)", hash);
        db.update("INSERT INTO sms_claims(email_hash,order_id,owner_id,state) VALUES (?,'legacy','legacy','RECEIVED')", hash);
        accounts.identify(email, true);
        assertEquals(0, accounts.balance(hash).remaining());
        assertEquals(1, accounts.balance(hash).received());
        assertEquals(email, accounts.emails(email, 1).items().get(0).email());
    }
}
