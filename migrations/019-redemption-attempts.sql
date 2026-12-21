CREATE TABLE IF NOT EXISTS redemption_visitors (
    token_hash CHAR(64) PRIMARY KEY,
    expires_at BIGINT NOT NULL,
    blocked_until BIGINT NOT NULL DEFAULT 0,
    last_trigger BIGINT NOT NULL DEFAULT 0,
    cooldown_seconds BIGINT NOT NULL DEFAULT 0,
    INDEX redemption_visitor_expiry (expires_at)
);
CREATE TABLE IF NOT EXISTS redemption_failures (
    token_hash CHAR(64) NOT NULL,
    failed_at BIGINT NOT NULL,
    INDEX redemption_failure_window (token_hash, failed_at),
    FOREIGN KEY (token_hash) REFERENCES redemption_visitors(token_hash) ON DELETE CASCADE
);
