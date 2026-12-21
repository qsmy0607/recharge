CREATE TABLE IF NOT EXISTS stock_alert_thresholds (
 usd_value INT NOT NULL PRIMARY KEY,
 minimum_stock INT NOT NULL DEFAULT 20
);
