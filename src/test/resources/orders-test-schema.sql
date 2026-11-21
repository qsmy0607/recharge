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
    last_error VARCHAR(255),
    next_poll_at DATETIME NOT NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL
);
CREATE INDEX idx_due ON orders (status, next_poll_at);
