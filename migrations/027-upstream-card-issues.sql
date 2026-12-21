CREATE TABLE IF NOT EXISTS upstream_card_issues (
 inventory_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
 issue_kind VARCHAR(24) NOT NULL,
 discovered_at DATETIME(6) NOT NULL,
 checked_at DATETIME(6) NOT NULL,
 upstream_order_no VARCHAR(64) NULL,
 account_enc VARBINARY(1024) NULL,
 INDEX idx_issue_kind(issue_kind,discovered_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
