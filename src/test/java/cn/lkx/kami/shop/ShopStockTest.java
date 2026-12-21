package cn.lkx.kami.shop;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ShopStockTest {
    @Test
    void bothStockCountAndAllocationExcludeCardsWithRedemptionOrders() {
        var db = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:shopStock;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        db.execute("CREATE TABLE IF NOT EXISTS upstream_card_issues (  inventory_id BIGINT NOT NULL PRIMARY KEY,  issue_kind VARCHAR(24) NOT NULL,  discovered_at DATETIME(6) NOT NULL,  checked_at DATETIME(6) NOT NULL,  upstream_order_no VARCHAR(64) NULL,  account_enc VARBINARY(1024) NULL,  INDEX idx_issue_kind(issue_kind,discovered_at) )");
  db.execute("CREATE TABLE platform_cards(id BIGINT PRIMARY KEY, inventory_id BIGINT, state VARCHAR(16), manually_issued BOOLEAN)");
        db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY, card_hash CHAR(64))");
        db.execute("CREATE TABLE inventory_denominations(inventory_id BIGINT PRIMARY KEY, usd_value INT)");
        db.execute("CREATE TABLE card_inventory_meta(inventory_id BIGINT PRIMARY KEY, deleted BOOLEAN, email_enc VARBINARY(512))");
        db.execute("CREATE TABLE orders(id BIGINT PRIMARY KEY, card_hash CHAR(64), status VARCHAR(32))");
        db.execute("CREATE TABLE shop_orders(id BIGINT PRIMARY KEY, order_no VARCHAR(32), state VARCHAR(32), platform_card_id BIGINT, updated_at TIMESTAMP)");
        db.update("INSERT INTO platform_cards VALUES (1,1,'ACTIVE',FALSE),(2,2,'ACTIVE',FALSE),(3,3,'ACTIVE',FALSE),(4,4,'ACTIVE',TRUE)");
        db.update("INSERT INTO card_inventory VALUES (1,'redeemed'),(2,'pending'),(3,'unused'),(4,'manually-issued')");
        db.update("INSERT INTO inventory_denominations VALUES (1,20),(2,20),(3,20),(4,20)");
        db.update("INSERT INTO orders VALUES (1,'redeemed','SUCCESS'),(2,'pending','PENDING_SUBMIT')");
        db.update("INSERT INTO shop_orders VALUES (1,'purchase','PAID_WAIT_CARD',NULL,NULL)");

        var shop = new ShopService(db, null);
        assertEquals(1L, shop.availableStock(20));
        db.update("INSERT INTO upstream_card_issues(inventory_id,issue_kind,discovered_at,checked_at) VALUES(3,'EXPIRED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        assertEquals(0L,shop.availableStock(20));
        db.update("DELETE FROM upstream_card_issues WHERE inventory_id=3");
        shop.assignCard("purchase", 20);

        assertEquals(3L, db.queryForObject("SELECT platform_card_id FROM shop_orders WHERE id=1", Long.class));
        assertEquals(0L, shop.availableStock(20));
    }
}
