package cn.lkx.kami.service;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.support.*;
import static org.junit.jupiter.api.Assertions.*;
import cn.lkx.kami.provider.ChannelCard;
import org.junit.jupiter.api.BeforeEach;
import java.util.concurrent.*;

class RedemptionFifoTest {
 JdbcTemplate db;
 CryptoService crypto;
 PlatformCards cards;

 @BeforeEach void setup(){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:"+java.util.UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
  db=new JdbcTemplate(ds);
  db.execute("CREATE TABLE IF NOT EXISTS upstream_card_issues (  inventory_id BIGINT NOT NULL PRIMARY KEY,  issue_kind VARCHAR(24) NOT NULL,  discovered_at DATETIME(6) NOT NULL,  checked_at DATETIME(6) NOT NULL,  upstream_order_no VARCHAR(64) NULL,  account_enc VARBINARY(1024) NULL,  INDEX idx_issue_kind(issue_kind,discovered_at) )");
  db.execute("CREATE TABLE platform_cards(id BIGINT PRIMARY KEY,inventory_id BIGINT,card_hash VARCHAR(64),state VARCHAR(16),active_inventory_id BIGINT UNIQUE,updated_at TIMESTAMP,manually_issued BOOLEAN DEFAULT FALSE)");
  db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,card_hash VARCHAR(64),card_enc VARBINARY(512),provider VARCHAR(16),created_at TIMESTAMP)");
  db.execute("CREATE TABLE orders(id BIGINT,card_hash VARCHAR(64),status VARCHAR(32) DEFAULT 'SUCCESS')");
  db.execute("CREATE TABLE inventory_denominations(inventory_id BIGINT PRIMARY KEY,usd_value INT)");

  db.execute("CREATE TABLE platform_card_events(card_id BIGINT,action VARCHAR(32),actor VARCHAR(64),reason VARCHAR(255),created_at TIMESTAMP)");
  db.execute("CREATE TABLE shop_orders(id BIGINT,platform_card_id BIGINT,state VARCHAR(20),paid_at TIMESTAMP)");
  db.execute("CREATE TABLE card_inventory_meta(inventory_id BIGINT PRIMARY KEY,deleted BOOLEAN,email_enc VARBINARY(512),version INT,updated_at TIMESTAMP)");
  var props=new KamiProperties();props.setDataKey("synthetic-platform-test-key");crypto=new CryptoService(props);
  cards=new PlatformCards(db,crypto,new DataSourceTransactionManager(ds));

  db.execute("CREATE TABLE inventory_archives(inventory_id BIGINT)");
  db.execute("CREATE TABLE platform_redemptions(platform_card_id BIGINT PRIMARY KEY,source VARCHAR(16))");
  db.execute("CREATE TABLE admin_operation_logs(actor VARCHAR(64),operation VARCHAR(64),details VARCHAR(255))");
  for(int i=1;i<=5;i++){
   db.update("INSERT INTO card_inventory(id,card_hash,card_enc,provider,created_at) VALUES(?,?,?,'kami',?)",i,crypto.fingerprint("UPSTREAM"+i),crypto.encrypt("UPSTREAM"+i),java.sql.Timestamp.valueOf("2026-01-0"+(i==2?1:i+1)+" 00:00:00"));
   db.update("INSERT INTO inventory_denominations VALUES(?,20)",i);
   db.update("INSERT INTO platform_cards(id,inventory_id,active_inventory_id,card_hash,state,manually_issued) VALUES(?,?,?,?,'ACTIVE',?)",i,i,i,crypto.fingerprint("GPT-TEST"+i),i==2);
  }
  db.execute("ALTER TABLE card_inventory ADD masked VARCHAR(64)");
  db.update("INSERT INTO shop_orders VALUES(1,1,'READY',CURRENT_TIMESTAMP)");
 }

 ChannelCard verify(PlatformCards.MappedCard card){return new ChannelCard("Plus","available","***");}
 String redeem(int n){
  return cards.forRedemption("GPT-TEST"+n,this::verify,c->{
   db.update("INSERT INTO orders VALUES(1,?,'PENDING_SUBMIT')",crypto.fingerprint(c.upstreamCode()));
   return c.upstreamCode();
  });
 }
 @Test void swapsManualAndSoldOnlyAtSubmission(){
  assertEquals("UPSTREAM5",cards.use("GPT-TEST5",v->v));
  assertEquals("UPSTREAM2",redeem(5));
  assertEquals("UPSTREAM5",cards.use("GPT-TEST2",v->v));
  assertEquals("UPSTREAM1",redeem(4));
  assertEquals("UPSTREAM4",cards.use("GPT-TEST1",v->v));
  assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM platform_card_events",Integer.class));
  assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM admin_operation_logs",Integer.class));
 }
 @Test void rollbackRestoresBothBindings(){
  assertThrows(IllegalStateException.class,()->cards.forRedemption("GPT-TEST5",this::verify,c->{
   assertEquals("UPSTREAM2",c.upstreamCode()); throw new IllegalStateException();
  }));
  assertEquals("UPSTREAM2",cards.use("GPT-TEST2",v->v));
  assertEquals("UPSTREAM5",cards.use("GPT-TEST5",v->v));
  assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM admin_operation_logs",Integer.class));
 }
 @Test void skipsIncompatibleAndRedeemed(){
  db.update("UPDATE card_inventory SET provider='charles' WHERE id=2");
  db.update("UPDATE inventory_denominations SET usd_value=100 WHERE inventory_id=1");
  db.update("UPDATE platform_cards SET state='DISABLED' WHERE id=3");
  db.update("INSERT INTO platform_redemptions VALUES(4,'SITE')");
  assertEquals("UPSTREAM5",redeem(5));
 }
 @Test void copiedInventoryCanBeBothSourceAndTargetWithoutDeletingAudit(){
  for(int id:new int[]{2,5})
   db.update("INSERT INTO admin_operation_logs VALUES('admin','card-copy',?)","SUCCESS; kind=inventory; recordId="+id);
  assertEquals("UPSTREAM2",redeem(5));
  assertEquals("UPSTREAM5",cards.use("GPT-TEST2",v->v));
  assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM admin_operation_logs WHERE operation='card-copy'",Integer.class));
 }
 @Test void skipsOccupiedAndUnavailable(){
  db.update("INSERT INTO orders VALUES(1,?,'MANUAL_REVIEW')",crypto.fingerprint("UPSTREAM2"));
  db.update("INSERT INTO card_inventory_meta(inventory_id,deleted,email_enc) VALUES(1,TRUE,NULL)");
  db.update("INSERT INTO inventory_archives VALUES(3)");
  assertEquals("UPSTREAM5",cards.forRedemption("GPT-TEST5",c->new ChannelCard("Plus",c.upstreamCode().endsWith("4")?"used":"available","***"),PlatformCards.MappedCard::upstreamCode));
 }
 @Test void retryStaysOnTheOrderEvenWhenOlderStockReturns(){
  db.update("UPDATE platform_cards SET state='DISABLED' WHERE id<>5");
  assertEquals("UPSTREAM5",redeem(5));
  db.update("UPDATE platform_cards SET state='ACTIVE'");
  assertEquals("UPSTREAM5",cards.forRedemption("GPT-TEST5",c->fail("must reuse existing order"),PlatformCards.MappedCard::upstreamCode));
 }
 @Test void publicQuerySwapsAndCachesButDoesNotCreateOrder(){
  var service=org.mockito.Mockito.spy(new ChannelOrderService(null));
  org.springframework.test.util.ReflectionTestUtils.setField(service,"platformCards",cards);
  org.mockito.Mockito.doReturn(new ChannelCard("Plus","available","***")).when(service).verifyRawCard(org.mockito.Mockito.anyString(),org.mockito.Mockito.anyString());
  var verified=service.verifyCard("auto","GPT-TEST5");
  assertEquals("available",verified.status());
  assertTrue(verified.allowExistingPlus());
  assertEquals("UPSTREAM2",cards.use("GPT-TEST5",v->v));
  org.mockito.Mockito.verify(service,org.mockito.Mockito.times(1)).verifyRawCard("kami","UPSTREAM2");
  org.mockito.Mockito.verify(service,org.mockito.Mockito.never()).verifyRawCard("kami","UPSTREAM5");
  assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM orders",Integer.class));
  assertEquals("UPSTREAM2",redeem(4));
 }
 @Test void selectionNeverProbesOriginalWhenOlderStockWorks(){
  var calls=new java.util.ArrayList<String>();
  var chosen=cards.forRedemption("GPT-TEST5",c->{
   calls.add(c.upstreamCode());
   return new ChannelCard(c.upstreamCode().equals("UPSTREAM2")?"GPT Pro 100":"Plus","available","***");
  },PlatformCards.MappedCard::upstreamCode);
  assertEquals(java.util.List.of("UPSTREAM2","UPSTREAM1"),calls);
  assertEquals("UPSTREAM1",chosen);
  assertEquals("UPSTREAM5",cards.use("GPT-TEST1",v->v));
 }
 @Test void oldestOriginalIsVerifiedOnceAsSelectedCard(){
  var service=org.mockito.Mockito.spy(new ChannelOrderService(null));
  org.springframework.test.util.ReflectionTestUtils.setField(service,"platformCards",cards);
  org.mockito.Mockito.doReturn(new ChannelCard("Plus","available","***")).when(service).verifyRawCard("kami","UPSTREAM2");
  assertEquals("available",service.verifyCard("auto","GPT-TEST2").status());
  org.mockito.Mockito.verify(service).verifyRawCard("kami","UPSTREAM2");
 }
 @Test void fourthOlderCardWinsBeforeOriginal(){
  var calls=new java.util.ArrayList<String>();
  String selected=cards.forRedemption("GPT-TEST5",c->{
   calls.add(c.upstreamCode());
   return c.upstreamCode().equals("UPSTREAM4")?verify(c):new ChannelCard("Plus","used","***");
  },PlatformCards.MappedCard::upstreamCode);
  assertEquals("UPSTREAM4",selected);
  assertEquals(java.util.List.of("UPSTREAM2","UPSTREAM1","UPSTREAM3","UPSTREAM4"),calls);
 }
 @Test void continuesPastFirstPageWithEqualTimestamps(){
  db.update("UPDATE card_inventory SET created_at=TIMESTAMP '2026-01-01 00:00:00'");
  for(int i=6;i<=19;i++){
   db.update("INSERT INTO card_inventory(id,card_hash,card_enc,provider,created_at) VALUES(?,?,?,'kami',TIMESTAMP '2026-01-01 00:00:00')",i,crypto.fingerprint("UPSTREAM"+i),crypto.encrypt("UPSTREAM"+i));
   db.update("INSERT INTO inventory_denominations VALUES(?,20)",i);
   db.update("INSERT INTO platform_cards(id,inventory_id,active_inventory_id,card_hash,state) VALUES(?,?,?,?,'ACTIVE')",i,i,i,crypto.fingerprint("GPT-TEST"+i));
  }
  assertEquals("UPSTREAM17",cards.forRedemption("GPT-TEST19",c->
      c.upstreamCode().equals("UPSTREAM17")?verify(c):new ChannelCard("Plus","used","***"),
      PlatformCards.MappedCard::upstreamCode));
 }
 @Test void repeatedProbeErrorsDoNotSilentlyConsumeNewStock(){
  assertThrows(BizException.class,()->cards.forRedemption("GPT-TEST5",c->{
   throw new IllegalStateException();
  },c->fail("must not create an order")));
  assertEquals("UPSTREAM5",cards.use("GPT-TEST5",v->v));
 }
 @Test void probeFailureSkipsCandidate(){
  assertEquals("UPSTREAM1",cards.forRedemption("GPT-TEST5",c->{
   if(c.upstreamCode().endsWith("2"))throw new IllegalStateException();
   return verify(c);
  },PlatformCards.MappedCard::upstreamCode));
 }
 @Test void expiredExchangeKeepsBothBindingsAndPreventsSale(){
  InventoryIssues.record(db,1,"EXPIRED",null,null);
  assertThrows(BizException.class,()->cards.use("GPT-TEST1",c->c));
  var preview=cards.exchange(1,1,0,null,"admin",this::verify);
  assertEquals(3L,preview.get("iid"));
  assertEquals(1L,db.queryForObject("SELECT inventory_id FROM platform_cards WHERE id=1",Long.class));
  cards.exchange(1,1,3,"EXPIRED","admin",this::verify);
  assertEquals("UPSTREAM3",cards.use("GPT-TEST1",v->v));
  assertEquals(1L,db.queryForObject("SELECT active_inventory_id FROM platform_cards WHERE id=3",Long.class));
  assertThrows(BizException.class,()->cards.change(3,"MARK_MANUAL_ISSUE","admin","test"));
  assertThrows(BizException.class,()->cards.exchange(1,1,3,"EXPIRED","admin",this::verify));
 }
 @Test void replacementSearchContinuesAfterManyUnavailableCards(){
  for(int i=6;i<=22;i++){
   db.update("INSERT INTO card_inventory(id,card_hash,card_enc,provider,created_at) VALUES(?,?,?,'kami',TIMESTAMP '2026-02-01 00:00:00')",i,crypto.fingerprint("UPSTREAM"+i),crypto.encrypt("UPSTREAM"+i));
   db.update("INSERT INTO inventory_denominations VALUES(?,20)",i);
   db.update("INSERT INTO platform_cards(id,inventory_id,active_inventory_id,card_hash,state) VALUES(?,?,?,?,'ACTIVE')",i,i,i,crypto.fingerprint("GPT-TEST"+i));
  }
  InventoryIssues.record(db,1,"EXPIRED",null,null);
  var preview=cards.exchange(1,1,0,null,"admin",c->c.upstreamCode().equals("UPSTREAM22")?verify(c):new ChannelCard("Plus","used","***"));
  assertEquals(22L,preview.get("iid"));
 }
 @Test void normalManualCardCanSwapButUnsoldAndOccupiedCannot(){
  assertThrows(BizException.class,()->cards.exchange(3,3,0,null,"admin",this::verify));
  assertThrows(BizException.class,()->cards.exchange(2,2,4,null,"admin",this::verify));
  cards.exchange(2,2,3,null,"admin",this::verify);
  assertEquals("UPSTREAM2",cards.use("GPT-TEST3",c->c));
  db.update("INSERT INTO orders VALUES(1,?,'SUBMIT_UNKNOWN')",crypto.fingerprint("UPSTREAM1"));
  assertThrows(BizException.class,()->cards.exchange(1,1,0,null,"admin",c->fail()));
 }
 @Test void cannotReplaceRedeemedOrResolveDisputedUsageByRescan(){
  db.update("UPDATE platform_cards SET state='REDEEMED' WHERE id=1");
  db.update("INSERT INTO platform_redemptions VALUES(1,'UPSTREAM')");
  assertThrows(BizException.class,()->cards.exchange(1,1,0,null,"admin",this::verify));
  InventoryIssues.record(db,3,"UNVERIFIED_USE","ABC",null);
  InventoryIssues.record(db,3,null,null,null);
  assertEquals("UNVERIFIED_USE",db.queryForObject("SELECT issue_kind FROM upstream_card_issues",String.class));
 }
 @Test void unsyncedUsedRequiresConfirmationAndNeverTakesACopiedCard(){
  db.update("ALTER TABLE platform_cards ADD card_enc VARBINARY(512)");
  db.update("UPDATE platform_cards SET card_enc=? WHERE id=3",crypto.encrypt("GPT-TEST3"));
  cards.copyForAdmin(3,"admin");
  java.util.function.Function<PlatformCards.MappedCard,ChannelCard> verify=c->
      new ChannelCard("Plus",c.upstreamCode().endsWith("1")?"used":"available","***");
  db.update("UPDATE card_inventory SET created_at=TIMESTAMP '2025-01-01 00:00:00' WHERE id=1");
  assertEquals("UPSTREAM1",cards.forRedemption("GPT-TEST1",verify,PlatformCards.MappedCard::upstreamCode));
  cards.exchange(1,1,4,"UNVERIFIED_USE","admin",verify);
  assertEquals("UPSTREAM4",cards.use("GPT-TEST1",v->v));
  assertEquals("UPSTREAM3",cards.use("GPT-TEST3",v->v));
 }
 @Test void noSpareLeavesOriginalAndEvidenceUntouched(){
  db.update("UPDATE platform_cards SET manually_issued=TRUE");
  InventoryIssues.record(db,1,"EXPIRED",null,null);
  assertThrows(BizException.class,()->cards.exchange(1,1,0,null,"admin",this::verify));
  assertEquals(1L,db.queryForObject("SELECT inventory_id FROM upstream_card_issues",Long.class));
  assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM platform_cards WHERE state='REVOKED'",Integer.class));
 }
 @Test void charlesScanSeparatesUsageFromEntitlementAndRestoresExpired() throws Exception{
  db.update("UPDATE card_inventory SET provider='charles'");
  db.execute("ALTER TABLE orders ADD (channel VARCHAR(16),upstream_order_id VARCHAR(64),upstream_order_no VARCHAR(64))");
  db.execute("ALTER TABLE platform_redemptions ADD account_enc VARBINARY(1024)");
  db.update("INSERT INTO orders(id,card_hash,status) VALUES(1,?,'SUBMIT_UNKNOWN')",crypto.fingerprint("UPSTREAM4"));
  var client=org.mockito.Mockito.mock(cn.lkx.kami.provider.CharlesClient.class);
  var provider=new org.springframework.beans.factory.support.DefaultListableBeanFactory();
  provider.registerSingleton("charles",client);
  var scan=new PlatformRedemptionSync(db,crypto,provider.getBeanProvider(cn.lkx.kami.provider.CharlesClient.class),
      new DataSourceTransactionManager(db.getDataSource()));
  var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
  var first=mapper.readTree("""
   [{"card_key":"UPSTREAM1","card_status":"expired","found":false},
    {"card_key":"UPSTREAM2","card_status":"used","found":true,"order":{"status":"success","local_order_no":"UP-2","email":"test@example.invalid"}},
    {"card_key":"UPSTREAM3","card_status":"unknown","found":false},
    {"card_key":"UPSTREAM4","card_status":"expired","found":false}]
   """);
  var next=mapper.readTree("""
   [{"card_key":"UPSTREAM1","card_status":"unused","found":false}]
   """);
  org.mockito.Mockito.when(client.lookupCards(org.mockito.Mockito.anyList())).thenReturn(first,next);
  scan.scanCharles();
  assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM upstream_card_issues",Integer.class));
  assertEquals("EXPIRED",db.queryForObject("SELECT issue_kind FROM upstream_card_issues WHERE inventory_id=1",String.class));
  assertEquals("UP-2",db.queryForObject("SELECT upstream_order_no FROM upstream_card_issues WHERE inventory_id=2",String.class));
  assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM platform_redemptions",Integer.class));
  assertEquals("ACTIVE",db.queryForObject("SELECT state FROM platform_cards WHERE id=2",String.class));
  scan.scanCharles();
  assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM upstream_card_issues",Integer.class));
  scan.shutdown();
 }

 @Test void kamiScanIsolatesOnlyConfirmedIssues(){
  var provider=new org.springframework.beans.factory.support.DefaultListableBeanFactory();
  var scan=new PlatformRedemptionSync(db,crypto,provider.getBeanProvider(cn.lkx.kami.provider.CharlesClient.class),
      new DataSourceTransactionManager(db.getDataSource()));
  var client=org.mockito.Mockito.mock(cn.lkx.kami.client.KamiClient.class);
  var limits=org.mockito.Mockito.mock(RateLimitRegistry.class);
  org.mockito.Mockito.when(limits.tryAcquire(RateLimitRegistry.CARD_QUERY)).thenReturn(true);
  org.mockito.Mockito.when(client.queryCard("UPSTREAM2")).thenReturn(new cn.lkx.kami.client.KamiDtos.CardQueryResp(
      new cn.lkx.kami.client.KamiDtos.Voucher("MASK","Plus","disabled"),null));
  org.springframework.test.util.ReflectionTestUtils.setField(scan,"kami",client);
  org.springframework.test.util.ReflectionTestUtils.setField(scan,"limits",limits);
  scan.scanKami();
  assertEquals("INVALID",db.queryForObject("SELECT issue_kind FROM upstream_card_issues",String.class));
  db.update("UPDATE upstream_card_issues SET issue_kind='UNVERIFIED_USE' WHERE inventory_id=2");
  org.mockito.Mockito.when(client.queryCard("UPSTREAM2")).thenReturn(new cn.lkx.kami.client.KamiDtos.CardQueryResp(
      new cn.lkx.kami.client.KamiDtos.Voucher("MASK","Plus","used"),
      new cn.lkx.kami.client.KamiDtos.Order(42L,"K42","success","a***@example.com",null,null,null,null,null,null)));
  scan.scanKami();
  assertEquals("UPSTREAM_SUCCESS",db.queryForObject("SELECT issue_kind FROM upstream_card_issues WHERE inventory_id=2",String.class));
  assertEquals("UPSTREAM1",redeem(5));
  scan.shutdown();
 }

 @Test void concurrentRequestsCannotTakeSameStock() throws Exception {
  var pool=Executors.newFixedThreadPool(2);
  var ready=new CountDownLatch(1);
  var finish=new CountDownLatch(1);
  try {
   var first=pool.submit(()->cards.forRedemption("GPT-TEST5",this::verify,c->{
    ready.countDown();
    try{assertTrue(finish.await(10,TimeUnit.SECONDS));}catch(InterruptedException ex){throw new AssertionError(ex);}
    return c.upstreamCode();
   }));
   assertTrue(ready.await(5,TimeUnit.SECONDS));
   assertEquals("UPSTREAM1",pool.submit(()->redeem(4)).get(5,TimeUnit.SECONDS));
   finish.countDown();
   assertEquals("UPSTREAM2",first.get());
  } finally {finish.countDown();pool.shutdownNow();}
 }
 @Test void onlyKamiAllowsExistingPlus(){
  var plus=new cn.lkx.kami.provider.ChannelSession("user@example.org",null,"Plus");
  var free=new cn.lkx.kami.provider.ChannelSession("user@example.org",null,"free");
  String session="{\"account\":{\"plan_type\":\"plus\"}}";
  ChannelOrderService.checkExistingPlus("kami",session,plus);
  for(String channel:java.util.List.of("easysub","charles","xiaoxin","unknown")){
   assertFalse(ChannelOrderService.allowsExistingPlus(channel));
   assertThrows(cn.lkx.kami.support.BizException.class,()->ChannelOrderService.checkExistingPlus(channel,"{}",plus));
   assertThrows(cn.lkx.kami.support.BizException.class,()->ChannelOrderService.checkExistingPlus(channel,session,free));
   ChannelOrderService.checkExistingPlus(channel,"{}",free);
  }
 }
}
