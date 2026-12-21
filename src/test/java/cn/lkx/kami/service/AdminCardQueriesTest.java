package cn.lkx.kami.service;
import cn.lkx.kami.support.*;
import cn.lkx.kami.config.KamiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
class AdminCardQueriesTest {
 @Test void searchesFullHistoryAndCombinesFiltersWithoutLeakingHashes(){
  var db=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:cardQueries;MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
  db.execute("CREATE TABLE IF NOT EXISTS upstream_card_issues (  inventory_id BIGINT NOT NULL PRIMARY KEY,  issue_kind VARCHAR(24) NOT NULL,  discovered_at DATETIME(6) NOT NULL,  checked_at DATETIME(6) NOT NULL,  upstream_order_no VARCHAR(64) NULL,  account_enc VARBINARY(1024) NULL,  INDEX idx_issue_kind(issue_kind,discovered_at) )");
  db.execute("CREATE TABLE platform_cards(id BIGINT PRIMARY KEY,inventory_id BIGINT,masked VARCHAR(64),state VARCHAR(16),manually_issued BOOLEAN,previous_id BIGINT,created_at TIMESTAMP,card_hash VARCHAR(64))");
  db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,masked VARCHAR(64),provider VARCHAR(16),created_at TIMESTAMP,card_hash VARCHAR(64))");
  db.execute("CREATE TABLE inventory_denominations(inventory_id BIGINT PRIMARY KEY,usd_value INT)");
  db.execute("CREATE TABLE inventory_archives(inventory_id BIGINT PRIMARY KEY)");
  db.execute("CREATE TABLE orders(id BIGINT PRIMARY KEY,card_hash VARCHAR(64),status VARCHAR(32),email_masked VARCHAR(254))");
  db.execute("CREATE TABLE platform_redemptions(platform_card_id BIGINT PRIMARY KEY,source VARCHAR(16),account_enc VARBINARY(1024),upstream_order_no VARCHAR(64),ordered_at TIMESTAMP,completed_at TIMESTAMP)");
  db.execute("CREATE TABLE shop_orders(id BIGINT PRIMARY KEY,platform_card_id BIGINT,order_no VARCHAR(64))");
  db.execute("CREATE TABLE stock_alert_thresholds(usd_value INT PRIMARY KEY,minimum_stock INT)");
  var props=new KamiProperties();props.setDataKey("synthetic-query-key");var crypto=new CryptoService(props);var queries=new AdminCardQueries(db,crypto);
  for(int i=1;i<=305;i++){db.update("INSERT INTO card_inventory VALUES(?,?,'charles',CURRENT_TIMESTAMP,?)",i,"UP****"+i,crypto.fingerprint("UPSTREAM_"+i));db.update("INSERT INTO inventory_denominations VALUES(?,?)",i,i==1?100:20);db.update("INSERT INTO platform_cards VALUES(?,?,?,'ACTIVE',FALSE,NULL,CURRENT_TIMESTAMP,?)",i,i,"GPT****"+i,crypto.fingerprint("PLATFORM_"+i));}
  db.update("INSERT INTO shop_orders VALUES(1,1,'P_OLD_1'),(2,1,'P_OTHER')");db.update("INSERT INTO orders(id,card_hash,status) VALUES(1,?,'PROCESSING'),(2,?,'SUCCESS')",crypto.fingerprint("UPSTREAM_1"),crypto.fingerprint("UPSTREAM_1"));
  db.update("INSERT INTO upstream_card_issues(inventory_id,issue_kind,discovered_at,checked_at) VALUES(303,'EXPIRED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
  assertEquals(1,queries.platform(1,30,null,"ISSUES","ALL","").total());
  assertEquals(0,queries.platform(1,30,null,"AVAILABLE","ALL","PLATFORM_303").total());
  db.update("DELETE FROM upstream_card_issues");
  var second=queries.platform(2,10,null,"CURRENT","ALL","");
  assertEquals(10,second.items().size());
  assertEquals(295,((Number)second.items().get(0).get("id")).intValue());
  assertEquals(5,queries.platform(31,10,null,"CURRENT","ALL","").items().size());
  var first=queries.platform(1,50,null,"CURRENT","ALL","");assertEquals(305,first.total());assertEquals(50,first.items().size());assertEquals(305,((Number)first.items().get(0).get("id")).intValue());
  var last=queries.platform(7,50,null,"ALL","ALL","");assertEquals(5,last.items().size());assertEquals(7,last.page());
  var found=queries.platform(1,50,100,"SUCCESS","ONLINE","UPSTREAM_1");assertEquals(1,found.total());assertEquals("SUCCESS",found.items().get(0).get("redemption_status"));assertFalse(found.items().get(0).containsKey("platform_hash"));assertFalse(found.items().get(0).containsKey("upstream_hash"));
  assertEquals(1,queries.platform(1,50,null,"ALL","ALL","PLATFORM_1").total());assertEquals(1,queries.platform(1,50,null,"ALL","ALL","P_OLD_1").total());assertEquals(0,queries.platform(1,50,null,"ALL","ALL","%_").total());
  assertEquals(0,queries.platform(1,50,null,"SOLD","ALL","PLATFORM_1").total());
  db.update("UPDATE platform_cards SET state='DISABLED',manually_issued=TRUE WHERE id=2");assertEquals(1,queries.platform(1,50,20,"DISABLED","MANUAL","").total());
  db.update("UPDATE platform_cards SET state='REVOKED' WHERE id=3");assertEquals(304,queries.platform(1,50,null,"CURRENT","ALL","").total());assertEquals(1,queries.platform(1,50,null,"REVOKED","ALL","").total());
  db.update("INSERT INTO orders(id,card_hash,status) VALUES(3,?,'SUCCESS'),(4,?,'PROCESSING')",crypto.fingerprint("UPSTREAM_4"),crypto.fingerprint("UPSTREAM_5"));
  assertEquals(1,queries.platform(1,50,null,"SUCCESS","MANUAL","PLATFORM_4").total());
  assertEquals(0,queries.platform(1,50,null,"SUCCESS","NONE","PLATFORM_4").total());
  assertEquals(0,queries.platform(1,50,null,"SUCCESS","MANUAL","PLATFORM_1").total());
  assertEquals(1,queries.platform(1,50,null,"PROCESSING","NONE","PLATFORM_5").total());
  db.update("UPDATE platform_cards SET state='REDEEMED' WHERE id=6");
  db.update("INSERT INTO platform_redemptions VALUES(6,'UPSTREAM',?,'UP-6',NULL,NULL)",
      crypto.encrypt("upstream@example.invalid"));
  var upstream=queries.platform(1,50,null,"SUCCESS","ALL","PLATFORM_6").items().get(0);
  assertEquals("UPSTREAM",upstream.get("redemption_source"));
  assertEquals("upstream@example.invalid",upstream.get("redemption_account"));
  assertEquals("UP-6",upstream.get("redemption_order_no"));
  assertFalse(upstream.containsKey("redemption_account_enc"));
  assertEquals(7,queries.platform(999,50,null,"ALL","ALL","").page());
  db.update("INSERT INTO inventory_archives VALUES(3)");assertEquals(304,queries.inventory(1,50).total());assertEquals(4,queries.inventory(7,50).items().size());
  assertEquals(20,queries.thresholds().get(20));queries.threshold(20,12);assertEquals(12,queries.thresholds().get(20));queries.threshold(20,0);assertEquals(0,queries.thresholds().get(20));assertEquals(20,queries.thresholds().get(100));
  assertThrows(BizException.class,()->queries.threshold(30,1));assertThrows(BizException.class,()->queries.threshold(20,-1));assertThrows(BizException.class,()->queries.platform(0,50,null,"ALL","ALL",""));assertThrows(BizException.class,()->queries.platform(1,101,null,"ALL","ALL",""));assertThrows(BizException.class,()->queries.platform(1,50,null,"INVALID","ALL",""));
 }
}
