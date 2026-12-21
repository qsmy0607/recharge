package cn.lkx.kami.web;
import cn.lkx.kami.service.*;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.support.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class InventoryAutoIssueTest {
 @Test void importDeduplicatesIssuanceAndReportsPartialFailureWithoutExposingSecrets(){
  var db=mock(JdbcTemplate.class);var inventory=mock(CardInventory.class);var cards=mock(PlatformCards.class);
  var props=new KamiProperties();props.setDataKey("synthetic-import-key");var crypto=new CryptoService(props);
  var controller=new ConsoleController("admin","unused",inventory,mock(OrderRepository.class),mock(OrderService.class),db);
  ReflectionTestUtils.setField(controller,"crypto",crypto);ReflectionTestUtils.setField(controller,"platformCards",cards);
  var request=new MockHttpServletRequest();request.getSession().setAttribute("console","csrf");request.addHeader("X-CSRF-Token","csrf");
  String raw="TEST_A\nTEST_A\nTEST_B\nTEST_C";
  when(inventory.add("charles",raw)).thenReturn(Map.of("added",3,"duplicates",1));
  for(int i=0;i<3;i++)when(db.queryForList("SELECT id FROM card_inventory WHERE card_hash=?",Long.class,crypto.fingerprint("TEST_"+(char)('A'+i)))).thenReturn(List.of((long)i+1));
  when(cards.autoIssue(1,"admin")).thenReturn(true);when(cards.autoIssue(2,"admin")).thenReturn(false);
  when(cards.autoIssue(3,"admin")).thenThrow(new BizException(409,"sensitive upstream data"));
  var data=(Map<?,?>)controller.add(request,new ConsoleController.Import(raw,"charles",100)).data();
  assertEquals(1,data.get("generated"));assertEquals(1,data.get("skipped"));assertEquals(1,data.get("failed"));assertEquals(3,data.get("added"));
  assertFalse(data.toString().contains("sensitive upstream data"));
  verify(cards,times(1)).autoIssue(1,"admin");verify(cards,times(1)).autoIssue(2,"admin");verify(cards,times(1)).autoIssue(3,"admin");
  assertTrue(request.getAttribute("auditDetails").toString().contains("failed=1"));
 }
}
