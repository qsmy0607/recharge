package cn.lkx.kami.service;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.support.*;
import cn.lkx.kami.config.KamiProperties;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import static org.junit.jupiter.api.Assertions.*;
class PlatformManualIssueSafetyTest {
 @ParameterizedTest @EnumSource(OrderStatus.class)
 void rechargeAllowsRecordingManualSourceButPreventsClearingIt(OrderStatus status){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:manualSafety"+status+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");var db=new JdbcTemplate(ds);
  db.execute("CREATE TABLE IF NOT EXISTS upstream_card_issues (  inventory_id BIGINT NOT NULL PRIMARY KEY,  issue_kind VARCHAR(24) NOT NULL,  discovered_at DATETIME(6) NOT NULL,  checked_at DATETIME(6) NOT NULL,  upstream_order_no VARCHAR(64) NULL,  account_enc VARBINARY(1024) NULL,  INDEX idx_issue_kind(issue_kind,discovered_at) )");
  db.execute("CREATE TABLE platform_cards(id BIGINT PRIMARY KEY,inventory_id BIGINT,state VARCHAR(16),manually_issued BOOLEAN,updated_at TIMESTAMP)");
  db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,card_hash VARCHAR(64))");db.execute("CREATE TABLE orders(id BIGINT,card_hash VARCHAR(64),status VARCHAR(32))");db.execute("CREATE TABLE shop_orders(id BIGINT,platform_card_id BIGINT)");db.execute("CREATE TABLE platform_card_events(card_id BIGINT,action VARCHAR(32),actor VARCHAR(64),reason VARCHAR(255),created_at TIMESTAMP)");
  db.update("INSERT INTO platform_cards VALUES(1,1,'ACTIVE',FALSE,NULL)");db.update("INSERT INTO card_inventory VALUES(1,'TEST_HASH')");db.update("INSERT INTO orders VALUES(1,'TEST_HASH',?)",status.name());
  var props=new KamiProperties();props.setDataKey("synthetic-manual-safety-key");var service=new PlatformCards(db,new CryptoService(props),new DataSourceTransactionManager(ds));
  service.change(1,"MARK_MANUAL_ISSUE","admin","补记发放来源");
  assertEquals(Boolean.TRUE,db.queryForObject("SELECT manually_issued FROM platform_cards",Boolean.class));
  service.change(1,"MARK_MANUAL_ISSUE","admin","重复补记");
  assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM platform_card_events",Integer.class));
  var error=assertThrows(BizException.class,()->service.change(1,"CLEAR_MANUAL_ISSUE","admin","test"));assertEquals(409,error.getStatus());assertEquals("已有充值记录，无法撤销发放标记",error.getMessage());assertEquals(Boolean.TRUE,db.queryForObject("SELECT manually_issued FROM platform_cards",Boolean.class));
  db.update("UPDATE platform_cards SET manually_issued=FALSE");db.update("INSERT INTO shop_orders VALUES(1,1)");
  assertThrows(BizException.class,()->service.change(1,"MARK_MANUAL_ISSUE","admin","test"));assertEquals(Boolean.FALSE,db.queryForObject("SELECT manually_issued FROM platform_cards",Boolean.class));
  db.update("DELETE FROM shop_orders");db.update("UPDATE platform_cards SET state='REVOKED'");
  assertThrows(BizException.class,()->service.change(1,"MARK_MANUAL_ISSUE","admin","test"));assertEquals(Boolean.FALSE,db.queryForObject("SELECT manually_issued FROM platform_cards",Boolean.class));
  assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM platform_card_events",Integer.class));
 }
}
