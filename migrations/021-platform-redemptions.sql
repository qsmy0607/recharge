CREATE TABLE IF NOT EXISTS platform_redemptions (
    platform_card_id BIGINT NOT NULL PRIMARY KEY,
    source VARCHAR(16) NOT NULL,
    account_enc VARBINARY(1024) NULL,
    upstream_order_no VARCHAR(64) NOT NULL,
    ordered_at DATETIME(6) NULL,
    completed_at DATETIME(6) NULL,
    FOREIGN KEY (platform_card_id) REFERENCES platform_cards(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
