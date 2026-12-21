CREATE TABLE IF NOT EXISTS sms_claims (
    email_hash CHAR(64) PRIMARY KEY,
    order_id CHAR(36) NOT NULL UNIQUE,
    state VARCHAR(24) NOT NULL,
    activation_id VARCHAR(80),
    phone VARCHAR(32),
    code_enc VARBINARY(512),
    expires_at BIGINT,
    next_check BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS sms_email_verifications (
    email_hash CHAR(64) PRIMARY KEY,
    proof CHAR(64) NOT NULL,
    expires_at BIGINT NOT NULL,
    resend_at BIGINT NOT NULL,
    attempts INT NOT NULL DEFAULT 0
) ENGINE=InnoDB;
