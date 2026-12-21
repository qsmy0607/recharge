package cn.lkx.kami.service;
import cn.lkx.kami.domain.*;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.support.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.*;
import static org.junit.jupiter.api.Assertions.*;
class RechargeHistoryTest {
 @Test void recordsAccountAndOriginalPlatformAndFirstSuccessThenQueriesHistoryAccurately(){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:rechargeHistory;MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");new ResourceDatabasePopulator(new ClassPathResource("orders-test-schema.sql")).execute(ds);var db=new JdbcTemplate(ds);
  db.execute("CREATE TABLE platform_cards(id BIGINT PRIMARY KEY,inventory_id BIGINT,card_hash VARCHAR(64),masked VARCHAR(64),state VARCHAR(16) DEFAULT 'ACTIVE')");
  db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,card_hash VARCHAR(64),masked VARCHAR(64))");db.execute("CREATE TABLE inventory_denominations(inventory_id BIGINT PRIMARY KEY,usd_value INT)");
  db.execute("CREATE TABLE shop_orders(id BIGINT PRIMARY KEY,platform_card_id BIGINT,order_no VARCHAR(64),state VARCHAR(32),paid_at TIMESTAMP,updated_at TIMESTAMP)");
  db.execute("CREATE TABLE platform_card_events(card_id BIGINT,action VARCHAR(32),created_at TIMESTAMP)");
  var props=new KamiProperties();props.setDataKey("synthetic-history-key");var crypto=new CryptoService(props);var history=new RechargeHistory(db,crypto);var repo=new OrderRepository(db);ReflectionTestUtils.setField(repo,"rechargeHistory",history);
  for(int i=1;i<=4;i++){db.update("INSERT INTO card_inventory VALUES(?,?,?)",i,crypto.fingerprint("UP_"+i),"UP****"+i);db.update("INSERT INTO inventory_denominations VALUES(?,20)",i);db.update("INSERT INTO orders(id,order_no,card_hash,card_enc,status,email_masked,created_at,updated_at,next_poll_at,usd_value) VALUES(?,?,?,?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,20)",i,"ORDER_"+i,crypto.fingerprint("UP_"+i),crypto.encrypt("UP_"+i),i==2?"SUCCESS":"PENDING_SUBMIT",i==2?"le***@example.com":i==3?"FullLegacy@example.com":"new@example.com",java.sql.Timestamp.valueOf(i==4?"2026-11-23 16:00:00":"2026-11-23 15:59:59"));db.update("INSERT INTO platform_cards(id,inventory_id,card_hash,masked) VALUES(?,?,?,?)",i,i,crypto.fingerprint("PLATFORM_"+i),"GPT****"+i);}
  db.update("UPDATE orders SET channel='charles' WHERE id=1");
  history.created(1,"PLATFORM_1","New@Example.com");
  assertTrue(repo.claimSubmission(1,Instant.now()));assertFalse(repo.claimSubmission(1,Instant.now()));assertNotNull(db.queryForObject("SELECT submitted_at FROM order_recharge_details WHERE order_id=1",java.sql.Timestamp.class));
  repo.updateCharles(1,OrderStatus.SUCCESS,"UP_ORDER","ne***@example.com");var firstSuccess=db.queryForObject("SELECT succeeded_at FROM order_recharge_details WHERE order_id=1",java.sql.Timestamp.class);assertNotNull(firstSuccess);
  repo.updateCharles(1,OrderStatus.SUCCESS,"UP_ORDER","masked");assertEquals(firstSuccess,db.queryForObject("SELECT succeeded_at FROM order_recharge_details WHERE order_id=1",java.sql.Timestamp.class));
  // Reissuing later must never change the original mapping captured at creation.
  db.update("INSERT INTO platform_cards(id,inventory_id,card_hash,masked) VALUES(10,1,?,'GPT****10')",crypto.fingerprint("REPLACEMENT"));
  var exact=history.search(1,50,"SUCCESS",20,"new@example.com","PLATFORM_1","2026-11-23","2026-11-23","created");assertEquals(1,exact.total());var item=exact.items().get(0);assertEquals("New@Example.com",item.get("account"));assertEquals("GPT****1",item.get("platform_masked"));assertEquals("建单时记录",item.get("mapping_note"));assertFalse(item.containsKey("email_enc"));assertFalse(item.containsKey("email_hash"));
  assertEquals(0,history.search(1,50,"ALL",null,"new@example.com","REPLACEMENT","","","created").total());
  // Date bounds are Beijing calendar days: UTC 16:00 belongs to the following day.
  assertEquals(3,history.search(1,50,"ALL",null,"","","2026-11-23","2026-11-23","created").total());
  assertEquals(1,history.search(1,50,"ALL",null,"","","2026-11-24","2026-11-24","created").total());
  var legacy=history.search(1,50,"SUCCESS",null,"le***@example.com","ORDER_2","","","created");assertEquals(1,legacy.total());assertNull(legacy.items().get(0).get("succeeded_at"));assertEquals("历史唯一映射",legacy.items().get(0).get("mapping_note"));
  assertEquals(0,history.search(1,50,"ALL",null,"legacy@example.com","","","","created").total());assertEquals(1,history.search(1,50,"ALL",null,"fulllegacy@example.com","","","","created").total());
  db.update("INSERT INTO platform_cards(id,inventory_id,card_hash,masked) VALUES(11,2,?,'GPT****11')",crypto.fingerprint("LEGACY_REPLACEMENT"));assertEquals("历史平台卡关联待核对",history.search(1,50,"SUCCESS",null,"","ORDER_2","","","created").items().get(0).get("mapping_note"));
  // A unique delivered purchase before redemption resolves a historical multi-card mapping.
  db.update("INSERT INTO shop_orders VALUES(1,2,'PAID_ORIGINAL','READY','2026-11-23 15:00:00','2026-11-23 15:01:00')");
  var purchased=history.search(1,50,"SUCCESS",null,"","PLATFORM_2","","","created");assertEquals(1,purchased.total());assertEquals("GPT****2",purchased.items().get(0).get("platform_masked"));assertEquals("历史在线支付发卡记录",purchased.items().get(0).get("mapping_note"));assertEquals("PAID_ORIGINAL",purchased.items().get(0).get("sale_order_no"));
  assertEquals(0,history.search(1,50,"SUCCESS",null,"","LEGACY_REPLACEMENT","","","created").total());
  // A later purchase or an unpaid order cannot replace the card used by this recharge.
  db.update("INSERT INTO shop_orders VALUES(2,11,'PAID_LATER','READY','2026-11-24 00:00:00','2026-11-24 00:01:00'),(3,11,'UNPAID','UNPAID',NULL,'2026-11-23 14:00:00')");
  assertEquals("GPT****2",history.search(1,50,"SUCCESS",null,"","ORDER_2","","","created").items().get(0).get("platform_masked"));
  // If two different cards really were delivered before recharge, keep the ambiguity visible.
  db.update("INSERT INTO shop_orders VALUES(4,11,'AMBIGUOUS','READY','2026-11-23 14:00:00','2026-11-23 14:01:00')");
  assertEquals("历史平台卡关联待核对",history.search(1,50,"SUCCESS",null,"","ORDER_2","","","created").items().get(0).get("mapping_note"));
  // Regression: a voided test purchase stays READY but its card was revoked before recharge.
  db.update("UPDATE platform_cards SET state='REVOKED' WHERE id=11");
  db.update("INSERT INTO platform_card_events VALUES(11,'VOID_TEST','2026-11-23 14:30:00')");
  var afterVoid=history.search(1,50,"SUCCESS",null,"","ORDER_2","","","created");assertEquals("GPT****2",afterVoid.items().get(0).get("platform_masked"));assertEquals("PAID_ORIGINAL",afterVoid.items().get(0).get("sale_order_no"));
  // A revocation after recharge must not hide the original purchase used at that time.
  db.update("UPDATE platform_cards SET state='REVOKED' WHERE id=2");db.update("INSERT INTO platform_card_events VALUES(2,'REVOKE','2026-11-24 00:00:00')");
  assertEquals("GPT****2",history.search(1,50,"SUCCESS",null,"","ORDER_2","","","created").items().get(0).get("platform_masked"));
  assertEquals(0,history.search(1,50,"ALL",null,"","%_","","","created").total());
  assertThrows(BizException.class,()->history.search(1,50,"ALL",null,"","","2026-11-24","2026-11-23","created"));assertThrows(BizException.class,()->history.search(1,50,"ALL",null,"","","","","invalid"));
  history.succeeded(1);assertEquals(firstSuccess,db.queryForObject("SELECT succeeded_at FROM order_recharge_details WHERE order_id=1",java.sql.Timestamp.class));
  repo.updateFromUpstream(3,OrderStatus.SUCCESS,123L,"KAMI_ORDER","fu***@example.com",null,null,null,Instant.now(),1);assertNotNull(db.queryForObject("SELECT succeeded_at FROM order_recharge_details WHERE order_id=3",java.sql.Timestamp.class));
  repo.updateStatus(4,OrderStatus.SUCCESS,null,Instant.now());assertNotNull(db.queryForObject("SELECT succeeded_at FROM order_recharge_details WHERE order_id=4",java.sql.Timestamp.class));
 }
}
