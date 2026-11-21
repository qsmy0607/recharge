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
  db.execute("CREATE TABLE platform_cards(id BIGINT PRIMARY KEY,inventory_id BIGINT,card_hash VARCHAR(64),state VARCHAR(16),active_inventory_id BIGINT,updated_at TIMESTAMP)");
  db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,card_hash VARCHAR(64),card_enc VARBINARY(512))");
  db.execute("CREATE TABLE orders(id BIGINT,card_hash VARCHAR(64))");
  db.execute("CREATE TABLE card_inventory_meta(inventory_id BIGINT,deleted BOOLEAN,email_enc VARBINARY(512))");
  var props=new KamiProperties();props.setDataKey("synthetic-platform-test-key");var crypto=new CryptoService(props);
  var cards=new PlatformCards(db,crypto,new DataSourceTransactionManager(ds));
  db.update("INSERT INTO card_inventory VALUES(1,?,?)",crypto.fingerprint("SAMPLE_ONLY"),crypto.encrypt("SAMPLE_ONLY"));
  db.update("INSERT INTO platform_cards VALUES(1,1,?,'DISABLED',1,CURRENT_TIMESTAMP)",crypto.fingerprint("GPT-TEST"));
  assertThrows(BizException.class,()->cards.use("GPT-TEST",raw->raw));
  db.update("UPDATE platform_cards SET state='ACTIVE'");
  assertEquals("SAMPLE_ONLY",cards.use("GPT-TEST",raw->raw));
  db.update("INSERT INTO orders VALUES(1,?)",crypto.fingerprint("SAMPLE_ONLY"));
  assertThrows(BizException.class,()->cards.change(1,"REVOKE","test-admin","test reason"));
  assertEquals("ACTIVE",db.queryForObject("SELECT state FROM platform_cards",String.class));
  db.update("UPDATE platform_cards SET state='REVOKED'");
  assertThrows(BizException.class,()->cards.use("GPT-TEST",raw->raw));
  assertThrows(BizException.class,()->cards.use("SAMPLE_ONLY",raw->raw));
 }
}
