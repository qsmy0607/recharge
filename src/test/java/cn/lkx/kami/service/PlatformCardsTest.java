package cn.lkx.kami.service;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.support.*;
import static org.junit.jupiter.api.Assertions.*;
class PlatformCardsTest {
 @Test void disabledAndRevokedCardsNeverResolveAndOrdersPreventRevocation(){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:platform;MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
  var db=new JdbcTemplate(ds);
  db.execute("CREATE TABLE IF NOT EXISTS upstream_card_issues (  inventory_id BIGINT NOT NULL PRIMARY KEY,  issue_kind VARCHAR(24) NOT NULL,  discovered_at DATETIME(6) NOT NULL,  checked_at DATETIME(6) NOT NULL,  upstream_order_no VARCHAR(64) NULL,  account_enc VARBINARY(1024) NULL,  INDEX idx_issue_kind(issue_kind,discovered_at) )");
  db.execute("CREATE TABLE platform_cards(id BIGINT PRIMARY KEY,inventory_id BIGINT,card_hash VARCHAR(64),state VARCHAR(16),active_inventory_id BIGINT,updated_at TIMESTAMP,manually_issued BOOLEAN DEFAULT FALSE)");
  db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,card_hash VARCHAR(64),card_enc VARBINARY(512),provider VARCHAR(16))");
  db.execute("CREATE TABLE orders(id BIGINT,card_hash VARCHAR(64),status VARCHAR(32) DEFAULT 'SUCCESS')");
  db.execute("CREATE TABLE inventory_denominations(inventory_id BIGINT PRIMARY KEY,usd_value INT)");
  db.update("INSERT INTO inventory_denominations VALUES(1,200)");
  db.execute("CREATE TABLE platform_card_events(card_id BIGINT,action VARCHAR(32),actor VARCHAR(64),reason VARCHAR(255),created_at TIMESTAMP)");
  db.execute("CREATE TABLE shop_orders(id BIGINT,platform_card_id BIGINT)");
  db.execute("CREATE TABLE card_inventory_meta(inventory_id BIGINT,deleted BOOLEAN,email_enc VARBINARY(512))");
  var props=new KamiProperties();props.setDataKey("synthetic-platform-test-key");var crypto=new CryptoService(props);
  var cards=new PlatformCards(db,crypto,new DataSourceTransactionManager(ds));
  db.update("INSERT INTO card_inventory VALUES(1,?,?,'kami')",crypto.fingerprint("SAMPLE_ONLY"),crypto.encrypt("SAMPLE_ONLY"));
  db.update("INSERT INTO platform_cards(id,inventory_id,card_hash,state,active_inventory_id,updated_at) VALUES(1,1,?,'DISABLED',1,CURRENT_TIMESTAMP)",crypto.fingerprint("GPT-TEST"));
  assertTrue(cards.isKnownPlatformCard("GPT-TEST"));
  assertFalse(cards.isKnownPlatformCard("GPT-UNKNOWN"));
  assertFalse(cards.autoIssue(1,"test-admin"));
  assertThrows(BizException.class,()->cards.use("GPT-TEST",raw->raw));
  db.update("UPDATE platform_cards SET state='ACTIVE'");
  assertFalse(cards.autoIssue(1,"test-admin"));
  assertEquals(200, cards.withMappedCard("GPT-TEST", PlatformCards.MappedCard::usdValue));
  assertEquals("SAMPLE_ONLY",cards.use("GPT-TEST",raw->raw));
  assertEquals(java.util.List.of("kami","SAMPLE_ONLY"),cards.useMapped("GPT-TEST",java.util.List::of));
  cards.change(1,"MARK_MANUAL_ISSUE","test-admin","test reason");
  assertEquals(Boolean.TRUE, db.queryForObject("SELECT manually_issued FROM platform_cards", Boolean.class));
  assertEquals("SAMPLE_ONLY",cards.use("GPT-TEST",raw->raw));
  cards.change(1,"CLEAR_MANUAL_ISSUE","test-admin","test reason");
  assertEquals(Boolean.FALSE, db.queryForObject("SELECT manually_issued FROM platform_cards", Boolean.class));
  cards.change(1,"MARK_MANUAL_ISSUE","test-admin","test reason");
  db.update("INSERT INTO orders(id,card_hash) VALUES(1,?)",crypto.fingerprint("SAMPLE_ONLY"));
  assertThrows(BizException.class,()->cards.change(1,"CLEAR_MANUAL_ISSUE","test-admin","test reason"));

  assertThrows(BizException.class,()->cards.change(1,"REVOKE","test-admin","test reason"));
  assertEquals("ACTIVE",db.queryForObject("SELECT state FROM platform_cards",String.class));
  db.update("UPDATE platform_cards SET state='REVOKED'");
  assertFalse(cards.autoIssue(1,"test-admin"));
  assertThrows(BizException.class,()->cards.use("GPT-TEST",raw->raw));
  assertThrows(BizException.class,()->cards.use("SAMPLE_ONLY",raw->raw));
 }
}
