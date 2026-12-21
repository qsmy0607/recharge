SET @has_manual_issue = (
 SELECT COUNT(*) FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='platform_cards' AND COLUMN_NAME='manually_issued'
);
SET @migration = IF(@has_manual_issue=0,
 'ALTER TABLE platform_cards ADD COLUMN manually_issued BOOLEAN NOT NULL DEFAULT FALSE',
 'SELECT 1');
PREPARE migration_stmt FROM @migration;
EXECUTE migration_stmt;
DEALLOCATE PREPARE migration_stmt;
