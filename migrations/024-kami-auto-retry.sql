ALTER TABLE orders
    ADD COLUMN kami_auto_retry_count INT NOT NULL DEFAULT 0;
