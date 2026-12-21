SET @has_usd_value = (SELECT COUNT(*) FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='orders' AND COLUMN_NAME='usd_value');
SET @migration = IF(@has_usd_value=0,'ALTER TABLE orders ADD COLUMN usd_value INT NULL','SELECT 1');
PREPARE migration_stmt FROM @migration;
EXECUTE migration_stmt;
DEALLOCATE PREPARE migration_stmt;
