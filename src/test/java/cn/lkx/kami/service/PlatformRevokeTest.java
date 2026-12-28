package cn.lkx.kami.service;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.provider.*;
import cn.lkx.kami.support.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class PlatformRevokeTest {
 private static com.fasterxml.jackson.databind.node.ArrayNode lookup(String status){
  var rows=new com.fasterxml.jackson.databind.ObjectMapper().createArrayNode();
  rows.addObject().put("card_key","UPSTREAM").put("found",false).put("card_status",status);
  return rows;
 }
 @ParameterizedTest @ValueSource(strings={"expired","invalid","disabled","reclaimed"})
 void expiredWithoutOrderCanRetire(String state){
  var f=fixture();
  when(f.upstream.lookupCards(java.util.List.of("UPSTREAM"))).thenReturn(lookup(state));
  assertEquals("ARCHIVED",f.service.revoke(1,"admin","expired","OTHER"));
  assertEquals("admin",f.db.queryForObject("SELECT actor FROM inventory_archives WHERE inventory_id=1",String.class));
  assertTrue(f.db.queryForObject("SELECT deleted FROM card_inventory_meta WHERE inventory_id=1",Boolean.class));
  assertEquals(state.equals("expired")?"EXPIRED":"INVALID",f.db.queryForObject("SELECT issue_kind FROM upstream_card_issues",String.class));
  assertThrows(BizException.class,()->f.service.change(1,"REISSUE","admin","replacement"));
  assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM platform_cards WHERE state='REVOKED' AND active_inventory_id IS NULL",Integer.class));
  verify(f.upstream,never()).verifyCard(anyString());
 }
 @ParameterizedTest @ValueSource(strings={"found","order","local_order_no","card_key","missing","unknown","outage"})
 void refusesAmbiguousExpired(String reason){
  var f=fixture();
  var rows=lookup("expired");
  var item=(com.fasterxml.jackson.databind.node.ObjectNode)rows.get(0);
  switch(reason){
   case "found" -> item.put("found",true);
   case "missing" -> item.remove("found");
   case "unknown" -> item.put("card_status","unknown");
   default -> item.put(reason,"conflict");
  }
  var stub=when(f.upstream.lookupCards(java.util.List.of("UPSTREAM")));
  if(reason.equals("outage"))stub.thenThrow(new IllegalStateException());else stub.thenReturn(rows);
  assertEquals(reason.equals("outage")?503:409,assertThrows(BizException.class,()->f.service.revoke(1,"admin","expired","OTHER")).getStatus());
  assertEquals("ACTIVE",f.db.queryForObject("SELECT state FROM platform_cards",String.class));
 }
 @ParameterizedTest @ValueSource(strings={" EXPIRED ","Expired  ","unknown",""})
 void confirmsCharlesExpiryForDisabledPlatformCard(String status){
  var f=fixture();
  f.db.update("UPDATE platform_cards SET state='DISABLED'");
  f.db.update("DELETE FROM shop_orders");
  f.db.update("INSERT INTO upstream_card_issues(inventory_id,issue_kind,discovered_at,checked_at) VALUES(1,'EXPIRED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
  when(f.upstream.lookupCards(java.util.List.of("UPSTREAM"))).thenReturn(lookup(status));
  when(f.upstream.verifyCard("UPSTREAM")).thenReturn(new ChannelCard("Plus","expired","masked"));
  assertEquals("ARCHIVED",f.service.revoke(1,"admin","expired","OTHER"));
  verify(f.upstream,times(status.strip().equalsIgnoreCase("expired")?0:1)).verifyCard("UPSTREAM");
 }
 @ParameterizedTest @ValueSource(strings={"unknown","used","locked","other"})
 void oldExpiryDoesNotOverrideLiveConflict(String status){
  var f=fixture();
  f.db.update("INSERT INTO upstream_card_issues(inventory_id,issue_kind,discovered_at,checked_at) VALUES(1,'EXPIRED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
  when(f.upstream.lookupCards(java.util.List.of("UPSTREAM"))).thenReturn(lookup(status));
  assertThrows(BizException.class,()->f.service.revoke(1,"admin","expired","OTHER"));
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM inventory_archives",Integer.class));
 }
 @ParameterizedTest @ValueSource(strings={"none","found","order","number"})
 void charlesVoidedRequiresNoOrder(String evidence){
  var f=fixture();
  f.db.update("UPDATE platform_cards SET state='DISABLED'");
  f.db.update("DELETE FROM shop_orders");
  f.db.update("INSERT INTO upstream_card_issues(inventory_id,issue_kind,discovered_at,checked_at) VALUES(1,'EXPIRED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
  var items=lookup("voided");
  var row=(com.fasterxml.jackson.databind.node.ObjectNode)items.get(0);
  row.putNull("order").put("message","该卡密尚未兑换");
  switch(evidence){
   case "found" -> row.put("found",true);
   case "order" -> row.putObject("order");
   case "number" -> row.put("local_order_no","O1");
  }
  when(f.upstream.lookupCards(java.util.List.of("UPSTREAM"))).thenReturn(items);
  if(evidence.equals("none")){
   assertEquals("ARCHIVED",f.service.revoke(1,"admin","voided","OTHER"));
   assertEquals("INVALID",f.db.queryForObject("SELECT issue_kind FROM upstream_card_issues",String.class));
   assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM inventory_archives",Integer.class));
   assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM platform_cards WHERE state='REVOKED' AND active_inventory_id IS NULL",Integer.class));
  }else{
   assertThrows(BizException.class,()->f.service.revoke(1,"admin","voided","OTHER"));
   assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM inventory_archives",Integer.class));
  }
  verify(f.upstream,never()).verifyCard(anyString());
 }
 @Test void archiveFailureRollsBackRevocation(){
  var f=fixture();
  when(f.upstream.lookupCards(java.util.List.of("UPSTREAM"))).thenReturn(lookup("expired"));
  f.db.execute("DROP TABLE admin_operation_logs");
  assertThrows(org.springframework.dao.DataAccessException.class,()->f.service.revoke(1,"admin","expired","OTHER"));
  assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM platform_cards WHERE state='ACTIVE' AND active_inventory_id=1",Integer.class));
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM inventory_archives",Integer.class));
 }
 @ParameterizedTest @ValueSource(strings={"expired","invalid","unknown","locked","used"})
 void easySubArchivesOnlyConfirmedInactive(String state){
  var f=fixture();
  f.db.update("UPDATE card_inventory SET provider='easysub'");
  var client=mock(EasySubClient.class);
  ReflectionTestUtils.setField(f.service,"easySub",client);
  when(client.stock(java.util.List.of("UPSTREAM"))).thenReturn(java.util.List.of(new ChannelCard("Plus",state,"masked")));
  when(client.query("UPSTREAM",null)).thenReturn(new ChannelOrder(null,null,ChannelOrderStatus.SUBMIT_UNKNOWN,null));
  if(state.equals("expired")||state.equals("invalid")){
   assertEquals("ARCHIVED",f.service.revoke(1,"admin","inactive","OTHER"));
   verify(client).query("UPSTREAM",null);
  }else{
   assertThrows(BizException.class,()->f.service.revoke(1,"admin","inactive","OTHER"));
   assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM inventory_archives",Integer.class));
  }
 }
 @ParameterizedTest @ValueSource(strings={"expired","invalid","unknown","reserved","used"})
 void liuliArchivesOnlyConfirmedInactive(String state){
  var f=fixture();
  f.db.update("UPDATE card_inventory SET provider='liuli'");
  var client=mock(LiuliClient.class);
  ReflectionTestUtils.setField(f.service,"liuli",client);
  when(client.verifyCard("UPSTREAM")).thenReturn(new ChannelCard("plus",state,"masked"));
  if(state.equals("expired")||state.equals("invalid")){
   assertEquals("ARCHIVED",f.service.revoke(1,"admin","inactive","OTHER"));
  }else{
   assertThrows(BizException.class,()->f.service.revoke(1,"admin","inactive","OTHER"));
   assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM inventory_archives",Integer.class));
  }
 }
 @Test void kamiExpiredWithNoOrderArchives(){
  var f=fixture();
  f.db.update("UPDATE card_inventory SET provider='kami'");
  var client=mock(cn.lkx.kami.client.KamiClient.class);
  var limits=mock(RateLimitRegistry.class);
  ReflectionTestUtils.setField(f.service,"kami",client);
  ReflectionTestUtils.setField(f.service,"limits",limits);
  when(limits.tryAcquire(RateLimitRegistry.CARD_QUERY)).thenReturn(true);
  when(client.queryCard("UPSTREAM")).thenReturn(new cn.lkx.kami.client.KamiDtos.CardQueryResp(
    new cn.lkx.kami.client.KamiDtos.Voucher("masked","Plus","expired"),null));
  assertEquals("ARCHIVED",f.service.revoke(1,"admin","expired","OTHER"));
 }
 record Fixture(JdbcTemplate db,PlatformCards service,CharlesClient upstream){}
 Fixture fixture(){var ds=new DriverManagerDataSource("jdbc:h2:mem:revoke"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");var db=new JdbcTemplate(ds);
  db.execute("CREATE TABLE IF NOT EXISTS upstream_card_issues (  inventory_id BIGINT NOT NULL PRIMARY KEY,  issue_kind VARCHAR(24) NOT NULL,  discovered_at DATETIME(6) NOT NULL,  checked_at DATETIME(6) NOT NULL,  upstream_order_no VARCHAR(64) NULL,  account_enc VARBINARY(1024) NULL,  INDEX idx_issue_kind(issue_kind,discovered_at) )");
  db.execute("CREATE TABLE platform_cards(id BIGINT GENERATED BY DEFAULT AS IDENTITY (START WITH 2) PRIMARY KEY,inventory_id BIGINT,state VARCHAR(16),manually_issued BOOLEAN,active_inventory_id BIGINT,updated_at TIMESTAMP)");db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,card_hash VARCHAR(64),card_enc VARBINARY(512),provider VARCHAR(16))");db.execute("CREATE TABLE orders(id BIGINT,card_hash VARCHAR(64),status VARCHAR(32))");db.execute("CREATE TABLE shop_orders(id BIGINT PRIMARY KEY,order_no VARCHAR(64),platform_card_id BIGINT,state VARCHAR(32))");db.execute("CREATE TABLE shop_test_voids(order_no VARCHAR(64),platform_card_id BIGINT,actor VARCHAR(64),created_at TIMESTAMP)");db.execute("CREATE TABLE platform_card_events(card_id BIGINT,action VARCHAR(32),actor VARCHAR(64),reason VARCHAR(255),created_at TIMESTAMP)");db.execute("CREATE TABLE card_inventory_meta(inventory_id BIGINT PRIMARY KEY,deleted BOOLEAN,email_enc VARBINARY(512),version INT,updated_at TIMESTAMP)");
  db.execute("CREATE TABLE inventory_archives(inventory_id BIGINT PRIMARY KEY,actor VARCHAR(64),reason VARCHAR(255),created_at TIMESTAMP)");
  db.execute("CREATE TABLE admin_operation_logs(actor VARCHAR(64),operation VARCHAR(64),details VARCHAR(255))");
  var props=new KamiProperties();props.setDataKey("synthetic-unified-revoke-key");var crypto=new CryptoService(props);db.update("INSERT INTO card_inventory VALUES(1,'HASH',?,'charles')",crypto.encrypt("UPSTREAM"));db.update("INSERT INTO platform_cards VALUES(1,1,'ACTIVE',FALSE,1,NULL)");db.update("INSERT INTO shop_orders VALUES(1,'PAYMENT',1,'READY')");
  var upstream=mock(CharlesClient.class);when(upstream.lookupCards(java.util.List.of("UPSTREAM"))).thenReturn(lookup("unused"));when(upstream.query("UPSTREAM",null)).thenReturn(new ChannelOrder(null,null,null,null));when(upstream.verifyCard("UPSTREAM")).thenReturn(new ChannelCard("Plus","available","masked"));var service=new PlatformCards(db,crypto,new DataSourceTransactionManager(ds));ReflectionTestUtils.setField(service,"charles",upstream);return new Fixture(db,service,upstream);
 }
 @ParameterizedTest @ValueSource(strings={"TEST_PURCHASE","USER_CANCEL","OTHER"})
 void soldUnusedCardCanBeRevokedForEachReasonWithoutRefundOrResale(String category){var f=fixture();f.service.revoke(1,"admin","reason",category);assertEquals("REVOKED",f.db.queryForObject("SELECT state FROM platform_cards",String.class));assertNull(f.db.queryForObject("SELECT active_inventory_id FROM platform_cards",Long.class));assertEquals("READY",f.db.queryForObject("SELECT state FROM shop_orders",String.class));assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM platform_cards",Integer.class));assertEquals(category.equals("TEST_PURCHASE")?1:0,f.db.queryForObject("SELECT COUNT(*) FROM shop_test_voids",Integer.class));assertEquals("REVOKE",f.db.queryForObject("SELECT action FROM platform_card_events",String.class));assertEquals(category+": reason",f.db.queryForObject("SELECT reason FROM platform_card_events",String.class));}
 @ParameterizedTest @EnumSource(OrderStatus.class)
 void completedAndUncertainRedemptionsCannotBeRevokedButVerifiedFailedCan(OrderStatus status){var f=fixture();f.db.update("INSERT INTO orders VALUES(1,'HASH',?)",status.name());if(status==OrderStatus.FAILED){f.service.revoke(1,"admin","reason","USER_CANCEL");assertEquals("REVOKED",f.db.queryForObject("SELECT state FROM platform_cards",String.class));}else{assertEquals(409,assertThrows(BizException.class,()->f.service.revoke(1,"admin","reason","USER_CANCEL")).getStatus());assertEquals("ACTIVE",f.db.queryForObject("SELECT state FROM platform_cards",String.class));assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM platform_card_events",Integer.class));verifyNoInteractions(f.upstream);}}
 @Test void validatesUpstreamAndPaymentAndPreservesManualSource(){var f=fixture();when(f.upstream.verifyCard("UPSTREAM")).thenReturn(new ChannelCard("Plus","used","masked"));assertThrows(BizException.class,()->f.service.revoke(1,"admin","reason","USER_CANCEL"));assertEquals("ACTIVE",f.db.queryForObject("SELECT state FROM platform_cards",String.class));when(f.upstream.verifyCard("UPSTREAM")).thenReturn(new ChannelCard("Plus","available","masked"));f.db.update("UPDATE shop_orders SET state='UNPAID'");assertThrows(BizException.class,()->f.service.revoke(1,"admin","reason","USER_CANCEL"));f.db.update("DELETE FROM shop_orders");assertThrows(BizException.class,()->f.service.revoke(1,"admin","reason","TEST_PURCHASE"));f.db.update("UPDATE platform_cards SET manually_issued=TRUE");f.service.change(1,"REVOKE","admin","other reason");assertEquals("REVOKED",f.db.queryForObject("SELECT state FROM platform_cards",String.class));assertEquals(Boolean.TRUE,f.db.queryForObject("SELECT manually_issued FROM platform_cards",Boolean.class));}
 @Test void legacyTestVoidUsesTheSameRevocationPath(){var f=fixture();f.service.voidTestPurchase(1,"admin");assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM shop_test_voids",Integer.class));assertEquals("REVOKE",f.db.queryForObject("SELECT action FROM platform_card_events",String.class));}
 @ParameterizedTest @ValueSource(booleans={true,false})
 void reissuesCancelledSoldOrManuallyIssuedCard(boolean sold){
  var f=fixture();
  f.db.execute("ALTER TABLE platform_cards ADD (card_hash VARCHAR(64), card_enc VARBINARY(512), masked VARCHAR(64), previous_id BIGINT, reason VARCHAR(255), created_at TIMESTAMP)");
  f.db.execute("CREATE TABLE inventory_denominations(inventory_id BIGINT,usd_value INT)");
  f.db.update("INSERT INTO inventory_denominations VALUES(1,20)");
  if(!sold){
   f.db.update("DELETE FROM shop_orders");
   f.db.update("UPDATE platform_cards SET manually_issued=TRUE");
  }
  f.service.revoke(1,"admin","cancelled","USER_CANCEL");
  assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM inventory_archives",Integer.class));
  assertTrue(f.service.change(1,"REISSUE","admin","replacement").startsWith("GPT-20USD-"));
  assertEquals("REVOKED",f.db.queryForObject("SELECT state FROM platform_cards WHERE id=1",String.class));
  assertEquals(1,f.db.queryForObject("SELECT COUNT(*) FROM platform_cards WHERE previous_id=1 AND state='ACTIVE' AND active_inventory_id=1",Integer.class));
  assertEquals(sold?1:0,f.db.queryForObject("SELECT COUNT(*) FROM shop_orders WHERE platform_card_id=1",Integer.class));
  assertThrows(BizException.class,()->f.service.change(1,"REISSUE","admin","duplicate"));
 }
}
