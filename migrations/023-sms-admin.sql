CREATE TABLE IF NOT EXISTS sms_accounts (
    email_hash CHAR(64) PRIMARY KEY,
    email_enc VARBINARY(1024),
    credits INT NOT NULL DEFAULT 0,
    recharge_granted BOOLEAN NOT NULL DEFAULT FALSE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB;

INSERT IGNORE INTO sms_accounts(email_hash,credits,recharge_granted)
SELECT email_hash,1,TRUE FROM sms_claims;

-- MySQL 8.0 procedure makes column additions safe to run again.
DROP PROCEDURE IF EXISTS migrate_sms_admin;
DELIMITER //
CREATE PROCEDURE migrate_sms_admin()
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name='sms_claims' AND column_name='owner_id') THEN
        ALTER TABLE sms_claims
            ADD owner_id CHAR(36),
            ADD service_code VARCHAR(40),
            ADD country_id INT,
            ADD price DECIMAL(12,6),
            ADD created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP;
    END IF;
END//
DELIMITER ;
CALL migrate_sms_admin();
DROP PROCEDURE migrate_sms_admin;
UPDATE sms_claims SET owner_id=order_id WHERE owner_id IS NULL;

CREATE TABLE IF NOT EXISTS sms_order_history LIKE sms_claims;
-- History stores multiple orders for an email, keyed by order id.
DROP PROCEDURE IF EXISTS migrate_sms_history;
DELIMITER //
CREATE PROCEDURE migrate_sms_history()
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.key_column_usage
        WHERE table_schema=DATABASE() AND table_name='sms_order_history'
          AND constraint_name='PRIMARY' AND column_name='email_hash') THEN
        ALTER TABLE sms_order_history DROP PRIMARY KEY, ADD PRIMARY KEY(order_id),
            ADD INDEX idx_sms_history_email(email_hash);
    END IF;
END//
DELIMITER ;
CALL migrate_sms_history();
DROP PROCEDURE migrate_sms_history;
