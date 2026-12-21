ALTER TABLE orders
    ADD COLUMN kami_verified_order_id BIGINT NULL,
    ADD COLUMN kami_verified_by VARCHAR(64) NULL,
    ADD COLUMN kami_verified_at DATETIME(6) NULL;
