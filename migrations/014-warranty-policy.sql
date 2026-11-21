SET @warranty_exists=(SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='shop_products' AND COLUMN_NAME='warranty_policy');
SET @warranty_sql=IF(@warranty_exists=0,'ALTER TABLE shop_products ADD COLUMN warranty_policy TEXT NULL','SELECT 1');
PREPARE warranty_stmt FROM @warranty_sql;
EXECUTE warranty_stmt;
DEALLOCATE PREPARE warranty_stmt;
