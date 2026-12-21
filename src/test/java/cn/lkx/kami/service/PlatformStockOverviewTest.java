package cn.lkx.kami.service;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
class PlatformStockOverviewTest {
 @Test void countsAllStockByPlanWithoutDoubleCountingAndSeparatesUnavailable(){
  var db=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:overview;MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
  db.execute("CREATE TABLE IF NOT EXISTS upstream_card_issues (  inventory_id BIGINT NOT NULL PRIMARY KEY,  issue_kind VARCHAR(24) NOT NULL,  discovered_at DATETIME(6) NOT NULL,  checked_at DATETIME(6) NOT NULL,  upstream_order_no VARCHAR(64) NULL,  account_enc VARBINARY(1024) NULL,  INDEX idx_issue_kind(issue_kind,discovered_at) )");
  db.execute("CREATE TABLE platform_cards(id BIGINT PRIMARY KEY,inventory_id BIGINT,state VARCHAR(16),manually_issued BOOLEAN)");
  db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,card_hash VARCHAR(64))");
  db.execute("CREATE TABLE inventory_denominations(inventory_id BIGINT PRIMARY KEY,usd_value INT)");
  db.execute("CREATE TABLE orders(id BIGINT,card_hash VARCHAR(64))");
  db.execute("CREATE TABLE shop_orders(id BIGINT,platform_card_id BIGINT)");
  db.execute("CREATE TABLE card_inventory_meta(inventory_id BIGINT PRIMARY KEY,deleted BOOLEAN,email_enc VARBINARY(512))");
  for(int i=1;i<=8;i++){db.update("INSERT INTO card_inventory VALUES(?,?)",i,"hash"+i);db.update("INSERT INTO inventory_denominations VALUES(?,20)",i);db.update("INSERT INTO platform_cards VALUES(?,?,?,?)",i,i,i==8?"REVOKED":i==6?"DISABLED":"ACTIVE",i==2);}
  db.update("INSERT INTO orders VALUES(1,'hash3'),(2,'hash3')");
  db.update("INSERT INTO shop_orders VALUES(1,4),(2,4)");
  db.update("INSERT INTO card_inventory_meta VALUES(5,FALSE,?),(7,TRUE,NULL)",new byte[]{1});
  for(int i=100;i<405;i++){db.update("INSERT INTO card_inventory VALUES(?,?)",i,"hash"+i);db.update("INSERT INTO inventory_denominations VALUES(?,100)",i);db.update("INSERT INTO platform_cards VALUES(?,?,'ACTIVE',FALSE)",i,i);}
  db.update("INSERT INTO card_inventory VALUES(500,'hash500')");db.update("INSERT INTO inventory_denominations VALUES(500,500)");db.update("INSERT INTO platform_cards VALUES(500,500,'ACTIVE',FALSE)");
  var plans=new PlatformStockOverview(db).summary();
  assertEquals(4,plans.size());assertEquals(new PlatformStockOverview.PlanStock(20,7,4,1,2),plans.get(0));
  assertEquals(new PlatformStockOverview.PlanStock(100,305,0,305,0),plans.get(1));
  assertEquals(new PlatformStockOverview.PlanStock(200,0,0,0,0),plans.get(2));
  assertEquals(new PlatformStockOverview.PlanStock(500,1,0,1,0),plans.get(3));
  for(var plan:plans)assertEquals(plan.total(),plan.used()+plan.remaining()+plan.unavailable());
 }
}
