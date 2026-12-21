package cn.lkx.kami.service;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.support.*;
import cn.lkx.kami.provider.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class PlatformAutoIssueTest {
 @Test void charlesAliasesOnlyMatchTheExistingHundredDollarPlan(){
  assertEquals("GPT Pro100美元(10X)",ProductNames.display("charles"," PRO5 "));
  assertEquals("pro5",ProductNames.display("kami","pro5"));
  assertEquals("GPT Pro500美元",ProductNames.display("charles","pro500"));
  for(int value:new int[]{20,200,500})assertThrows(BizException.class,()->ProductNames.checkDenomination("charles","pro5",value));
 }
 @Test void verifiesAndGeneratesOnceWithCorrectDenominationAndRejectsUsedUpstream(){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:autoIssue;MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");var db=new JdbcTemplate(ds);
  db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,card_hash VARCHAR(64),card_enc VARBINARY(512),provider VARCHAR(16))");
  db.execute("CREATE TABLE IF NOT EXISTS upstream_card_issues (  inventory_id BIGINT NOT NULL PRIMARY KEY,  issue_kind VARCHAR(24) NOT NULL,  discovered_at DATETIME(6) NOT NULL,  checked_at DATETIME(6) NOT NULL,  upstream_order_no VARCHAR(64) NULL,  account_enc VARBINARY(1024) NULL,  INDEX idx_issue_kind(issue_kind,discovered_at) )");
  db.execute("CREATE TABLE platform_cards(id BIGINT AUTO_INCREMENT PRIMARY KEY,inventory_id BIGINT,card_hash VARCHAR(64) UNIQUE,card_enc VARBINARY(512),masked VARCHAR(64),state VARCHAR(16),active_inventory_id BIGINT UNIQUE,previous_id BIGINT,reason VARCHAR(255),created_at TIMESTAMP,updated_at TIMESTAMP)");
  db.execute("CREATE TABLE inventory_archives(inventory_id BIGINT PRIMARY KEY)");
  db.execute("CREATE TABLE orders(id BIGINT,card_hash VARCHAR(64))");
  db.execute("CREATE TABLE card_inventory_meta(inventory_id BIGINT,deleted BOOLEAN,email_enc VARBINARY(512))");
  db.execute("CREATE TABLE inventory_denominations(inventory_id BIGINT,usd_value INT)");
  db.execute("CREATE TABLE platform_card_events(card_id BIGINT,action VARCHAR(32),actor VARCHAR(64),reason VARCHAR(255),created_at TIMESTAMP)");
  var props=new KamiProperties();props.setDataKey("synthetic-auto-issue-key");var crypto=new CryptoService(props);
  var service=new PlatformCards(db,crypto,new DataSourceTransactionManager(ds));var upstream=mock(CharlesClient.class);ReflectionTestUtils.setField(service,"charles",upstream);
  for(int i=1;i<=2;i++){String raw="SAMPLE_"+i;db.update("INSERT INTO card_inventory VALUES(?,?,?,'charles')",i,crypto.fingerprint(raw),crypto.encrypt(raw));db.update("INSERT INTO inventory_denominations VALUES(?,100)",i);when(upstream.query(raw,null)).thenReturn(new ChannelOrder(null,null,null,null));}
  when(upstream.verifyCard("SAMPLE_1")).thenReturn(new ChannelCard("pro5","available","masked"));
  when(upstream.verifyCard("SAMPLE_2")).thenReturn(new ChannelCard("Pro","used","masked"));
  db.update("UPDATE inventory_denominations SET usd_value=20 WHERE inventory_id=1");
  assertThrows(BizException.class,()->service.autoIssue(1,"admin"));
  assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM platform_cards",Integer.class));
  db.update("UPDATE inventory_denominations SET usd_value=100 WHERE inventory_id=1");
  assertTrue(service.autoIssue(1,"admin"));assertFalse(service.autoIssue(1,"admin"));
  assertTrue(service.copy(1).startsWith("GPT-100USD-"));assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM platform_card_events",Integer.class));
  verify(upstream,times(2)).verifyCard("SAMPLE_1");
  assertThrows(BizException.class,()->service.autoIssue(2,"admin"));assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM platform_cards",Integer.class));
  for(int i=3;i<=9;i++){
   db.update("INSERT INTO card_inventory VALUES(?,?,?,'charles')",i,"hash"+i,crypto.encrypt("SAMPLE_"+i));
   db.update("INSERT INTO inventory_denominations VALUES(?,100)",i);
  }
  db.update("INSERT INTO inventory_archives VALUES(4)");
  db.update("INSERT INTO orders VALUES(5,'hash5')");
  db.update("INSERT INTO card_inventory_meta VALUES(6,TRUE,NULL)");
  db.update("INSERT INTO upstream_card_issues(inventory_id,issue_kind,discovered_at,checked_at) VALUES(7,'EXPIRED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
  db.update("INSERT INTO card_inventory_meta VALUES(8,FALSE,?)",crypto.encrypt("registered"));
  for(String code:java.util.List.of("SAMPLE_3","SAMPLE_9")){
   when(upstream.query(code,null)).thenReturn(new ChannelOrder(null,null,null,null));
   when(upstream.verifyCard(code)).thenReturn(new ChannelCard("pro5","available","masked"));
  }
  when(upstream.query("SAMPLE_3",null)).thenThrow(new IllegalStateException("temporary")).thenReturn(new ChannelOrder(null,null,null,null));
  assertThrows(IllegalStateException.class,()->service.autoIssue(3,"admin"));
  var job=new InventoryAutoIssue(db,service);
  job.scan();job.scan();
  assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM platform_cards WHERE inventory_id IN (3,9)",Integer.class));
  assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM platform_cards WHERE inventory_id BETWEEN 4 AND 8",Integer.class));
  verify(upstream,never()).query("SAMPLE_4",null);
  verify(upstream,times(1)).verifyCard("SAMPLE_3");
  db.update("UPDATE platform_cards SET state='REVOKED',active_inventory_id=NULL");assertFalse(service.autoIssue(1,"admin"));job.scan();job.close();assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM platform_cards",Integer.class));
 }
}
