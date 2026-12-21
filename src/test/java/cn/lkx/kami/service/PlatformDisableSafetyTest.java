package cn.lkx.kami.service;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.support.*;
import cn.lkx.kami.config.KamiProperties;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import static org.junit.jupiter.api.Assertions.*;
class PlatformDisableSafetyTest {
 @ParameterizedTest @EnumSource(OrderStatus.class)
 void redeemedCardsRejectDisableWithoutChangingOtherStatuses(OrderStatus status){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:disableSafety"+status+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");var db=new JdbcTemplate(ds);
  db.execute("CREATE TABLE platform_cards(id BIGINT PRIMARY KEY,inventory_id BIGINT,state VARCHAR(16),active_inventory_id BIGINT,updated_at TIMESTAMP)");db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,card_hash VARCHAR(64))");db.execute("CREATE TABLE orders(id BIGINT,card_hash VARCHAR(64),status VARCHAR(32))");db.execute("CREATE TABLE platform_card_events(card_id BIGINT,action VARCHAR(32),actor VARCHAR(64),reason VARCHAR(255),created_at TIMESTAMP)");
  db.update("INSERT INTO platform_cards VALUES(1,1,'ACTIVE',1,NULL)");db.update("INSERT INTO card_inventory VALUES(1,'TEST_HASH')");db.update("INSERT INTO orders VALUES(1,'TEST_HASH',?)",status.name());
  var props=new KamiProperties();props.setDataKey("synthetic-disable-safety-key");var service=new PlatformCards(db,new CryptoService(props),new DataSourceTransactionManager(ds));
  if(status==OrderStatus.SUCCESS){var error=assertThrows(BizException.class,()->service.change(1,"DISABLE","admin","test"));assertEquals(409,error.getStatus());assertEquals("已兑换的平台卡不能禁用",error.getMessage());assertEquals("ACTIVE",db.queryForObject("SELECT state FROM platform_cards",String.class));assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM platform_card_events",Integer.class));db.update("UPDATE platform_cards SET state='DISABLED'");}
  else {service.change(1,"DISABLE","admin","test");assertEquals("DISABLED",db.queryForObject("SELECT state FROM platform_cards",String.class));}
  service.change(1,"ENABLE","admin","test");assertEquals("ACTIVE",db.queryForObject("SELECT state FROM platform_cards",String.class));
 }
}
