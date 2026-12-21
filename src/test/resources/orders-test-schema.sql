CREATE TABLE orders (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_no VARCHAR(32) NOT NULL UNIQUE,
    card_hash CHAR(64) NOT NULL UNIQUE,
    channel VARCHAR(16) NOT NULL DEFAULT 'KAMI',
    card_enc VARBINARY(512) NOT NULL,
    session_enc BLOB,
    product_name VARCHAR(32),
    email_masked VARCHAR(128),
    status VARCHAR(32) NOT NULL,
    upstream_order_id VARCHAR(128),
    kami_order_id BIGINT,
    upstream_order_no VARCHAR(128),
    kami_order_no VARCHAR(64),
    confirmation TEXT,
    queue_state TEXT,
    attempts INT NOT NULL DEFAULT 0,
    kami_auto_retry_count INT NOT NULL DEFAULT 0,
    kami_verified_order_id BIGINT NULL,
    kami_verified_by VARCHAR(64) NULL,
    kami_verified_at DATETIME(6) NULL,
    kami_auto_reconcile_at DATETIME(6) NULL,
    last_error VARCHAR(255),
    next_poll_at DATETIME NOT NULL,
    created_at DATETIME NOT NULL,
    usd_value INT,
    updated_at DATETIME NOT NULL
);
CREATE INDEX idx_due ON orders (status, next_poll_at);

CREATE TABLE IF NOT EXISTS order_recharge_details (
 order_id BIGINT NOT NULL PRIMARY KEY,
 platform_card_id BIGINT NULL,
 email_hash CHAR(64) NULL,
 email_enc VARBINARY(1024) NULL,
 submitted_at DATETIME(6) NULL,
 succeeded_at DATETIME(6) NULL,
 INDEX idx_recharge_email (email_hash),
 INDEX idx_recharge_platform (platform_card_id)
);
