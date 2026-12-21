package cn.lkx.kami.service;
import cn.lkx.kami.domain.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import static org.junit.jupiter.api.Assertions.*;
class OrderPageTest {
 @Test void pagesBeyondTheFormerLimitWithStableOrdering(){
  var ds=new DriverManagerDataSource("jdbc:h2:mem:orderPages;MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");new ResourceDatabasePopulator(new ClassPathResource("orders-test-schema.sql")).execute(ds);var db=new JdbcTemplate(ds);
  for(int i=1;i<=105;i++)db.update("INSERT INTO orders(order_no,card_hash,channel,card_enc,status,next_poll_at,created_at,updated_at) VALUES(?,?,'charles',?,'SUCCESS',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?)","ORDER_"+i,"HASH_"+i,new byte[]{1},java.sql.Timestamp.valueOf("2026-11-23 12:00:00"));
  var repo=new OrderRepository(db);assertEquals(105,repo.countByStatus(OrderStatus.SUCCESS));
  var first=repo.listByStatusPage(OrderStatus.SUCCESS,50,0);var last=repo.listByStatusPage(OrderStatus.SUCCESS,50,100);
  assertEquals("ORDER_105",first.get(0).getOrderNo());assertEquals(5,last.size());assertEquals("ORDER_5",last.get(0).getOrderNo());assertEquals("ORDER_1",last.get(4).getOrderNo());assertEquals(0,repo.listByStatusPage(OrderStatus.FAILED,50,0).size());
 }
}

