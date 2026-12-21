package cn.lkx.kami.service;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.support.*;
import cn.lkx.kami.config.KamiProperties;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import static org.junit.jupiter.api.Assertions.*;
class PlatformTestVoidSafetyTest {
 @ParameterizedTest @EnumSource(value=OrderStatus.class,names="FAILED",mode=EnumSource.Mode.EXCLUDE)
 void anyRechargeRecordPreventsVoidingDeliveredPurchase(OrderStatus status){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:voidSafety"+status+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");var db=new JdbcTemplate(ds);
  db.execute("CREATE TABLE platform_cards(id BIGINT PRIMARY KEY,inventory_id BIGINT,state VARCHAR(16))");
  db.execute("CREATE TABLE card_inventory(id BIGINT PRIMARY KEY,card_hash VARCHAR(64))");
  db.execute("CREATE TABLE orders(id BIGINT,card_hash VARCHAR(64),status VARCHAR(32))");
  db.execute("CREATE TABLE shop_orders(order_no VARCHAR(64),platform_card_id BIGINT,state VARCHAR(32))");
  db.update("INSERT INTO platform_cards VALUES(1,1,'ACTIVE')");db.update("INSERT INTO card_inventory VALUES(1,'SYNTHETIC_HASH')");db.update("INSERT INTO orders VALUES(1,'SYNTHETIC_HASH',?)",status.name());db.update("INSERT INTO shop_orders VALUES('TEST_PURCHASE',1,'READY')");
  var props=new KamiProperties();props.setDataKey("synthetic-void-safety-key");var service=new PlatformCards(db,new CryptoService(props),new DataSourceTransactionManager(ds));
  var error=assertThrows(BizException.class,()->service.voidTestPurchase(1,"admin"));assertEquals(409,error.getStatus());assertTrue(error.getMessage().contains("不能注销"));
  assertEquals("ACTIVE",db.queryForObject("SELECT state FROM platform_cards WHERE id=1",String.class));assertEquals("READY",db.queryForObject("SELECT state FROM shop_orders WHERE platform_card_id=1",String.class));
 }
}
