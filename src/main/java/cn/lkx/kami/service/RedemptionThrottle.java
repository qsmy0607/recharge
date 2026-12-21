package cn.lkx.kami.service;

import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Pattern;

@Service
@EnableConfigurationProperties(RedemptionThrottle.Settings.class)
public class RedemptionThrottle {
    private static final Pattern TOKEN = Pattern.compile("[a-f0-9]{64}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate db;
    private final CryptoService crypto;
    private final TransactionTemplate transactions;
    private final Settings settings;

    @ConfigurationProperties("redemption.throttle")
    public record Settings(int maxFailures, Duration failureWindow, Duration initialCooldown,
                           Duration maxCooldown, Duration escalationReset, Duration visitorTtl,
                           boolean secureCookie) {
        public Settings {
            if (maxFailures < 1 || failureWindow.toSeconds() < 1 || initialCooldown.toSeconds() < 1
                    || maxCooldown.compareTo(initialCooldown) < 0 || escalationReset.toSeconds() < 1
                    || visitorTtl.compareTo(maxCooldown.plus(escalationReset)) <= 0) {
                throw new IllegalArgumentException("Invalid redemption throttle settings");
            }
        }
    }

    public RedemptionThrottle(JdbcTemplate db, CryptoService crypto,
                              PlatformTransactionManager manager, Settings settings) {
        this.db = db;
        this.crypto = crypto;
        this.transactions = new TransactionTemplate(manager);
        this.settings = settings;
    }

    public String issue(String existing) {
        long now = Instant.now().getEpochSecond();
        if (validToken(existing) && !db.queryForList(
                "SELECT token_hash FROM redemption_visitors WHERE token_hash=? AND expires_at>?",
                String.class, crypto.fingerprint(existing), now).isEmpty()) {
            return null;
        }
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = HexFormat.of().formatHex(random);
        db.update("INSERT INTO redemption_visitors(token_hash,expires_at) VALUES (?,?)",
                crypto.fingerprint(token), now + settings.visitorTtl().toSeconds());
        return token;
    }

    public void check(String token, java.util.function.BooleanSupplier rejectedCard) {
        if (!validToken(token)) throw new VisitorRequired();
        String hash = crypto.fingerprint(token);
        BizException result = transactions.execute(status -> {
            var visitors = db.query(
                    "SELECT expires_at,blocked_until,last_trigger,cooldown_seconds FROM redemption_visitors WHERE token_hash=? FOR UPDATE",
                    (rs, n) -> new Visitor(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)), hash);
            long now = Instant.now().getEpochSecond();
            if (visitors.isEmpty() || visitors.get(0).expiresAt() <= now) return new VisitorRequired();
            Visitor visitor = visitors.get(0);
            if (visitor.blockedUntil() > now) return new Cooldown(visitor.blockedUntil() - now);
            if (!rejectedCard.getAsBoolean()) return null;
            return recordFailure(hash, visitor, now);
        });
        // Commit the failure before returning the HTTP error.
        if (result != null) throw result;
    }

    private BizException recordFailure(String hash, Visitor visitor, long now) {
        db.update("DELETE FROM redemption_failures WHERE token_hash=? AND failed_at<=?",
                hash, now - settings.failureWindow().toSeconds());
        db.update("INSERT INTO redemption_failures(token_hash,failed_at) VALUES (?,?)", hash, now);
        int failures = db.queryForObject("SELECT COUNT(*) FROM redemption_failures WHERE token_hash=?",
                Integer.class, hash);
        if (failures < settings.maxFailures()) return new BizException(422, "卡密无效、不可用，或充值未成功");

        long max = settings.maxCooldown().toSeconds();
        long cooldown = settings.initialCooldown().toSeconds();
        if (visitor.lastTrigger() > 0 && now - visitor.lastTrigger() < settings.escalationReset().toSeconds()) {
            cooldown = visitor.cooldownSeconds() >= max - visitor.cooldownSeconds()
                    ? max : visitor.cooldownSeconds() * 2;
            cooldown = Math.max(settings.initialCooldown().toSeconds(), cooldown);
        }
        long blockedUntil = now + cooldown;
        long expiresAt = Math.max(visitor.expiresAt(), blockedUntil + settings.escalationReset().toSeconds());
        db.update("UPDATE redemption_visitors SET blocked_until=?,last_trigger=?,cooldown_seconds=?,expires_at=? WHERE token_hash=?",
                blockedUntil, now, cooldown, expiresAt, hash);
        db.update("DELETE FROM redemption_failures WHERE token_hash=?", hash);
        return new Cooldown(cooldown);
    }

    @Scheduled(cron = "0 0 * * * *")
    public void deleteExpiredVisitors() {
        db.update("DELETE FROM redemption_visitors WHERE expires_at<=?", Instant.now().getEpochSecond());
    }

    private static boolean validToken(String value) {
        return value != null && TOKEN.matcher(value).matches();
    }

    private record Visitor(long expiresAt, long blockedUntil, long lastTrigger, long cooldownSeconds) {}

    public static final class VisitorRequired extends BizException {
        public VisitorRequired() { super(401, "兑换会话已失效，请刷新后重试"); }
    }

    public static final class Cooldown extends BizException {
        private final long retryAfter;

        public Cooldown(long retryAfter) {
            super(429, "尝试过于频繁，请稍后再试");
            this.retryAfter = retryAfter;
        }

        public long retryAfter() { return retryAfter; }
    }
}
