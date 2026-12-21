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
