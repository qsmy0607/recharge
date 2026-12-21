package cn.lkx.kami.web;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.service.CardInventory;
import cn.lkx.kami.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class ConsoleControllerTest {
 @Test void loginAndCsrfProtectInventory(){
  KamiProperties p=new KamiProperties();p.setAdminToken("synthetic-admin-token-for-test");
  CardInventory inventory=mock(CardInventory.class);
  ConsoleController c=new ConsoleController("test-admin","pbkdf2-sha256:600000:c3ludGhldGljLXRlc3Qtc2FsdC1vbmx5:6z3dPHXRXYAUHEZHDAdwd1b4G8eKyqUXLIje6JHBf7U=",inventory,mock(OrderRepository.class),mock(OrderService.class),mock(JdbcTemplate.class));
  p.setDataKey("synthetic-import-test-key");
  org.springframework.test.util.ReflectionTestUtils.setField(c,"crypto",new cn.lkx.kami.support.CryptoService(p));
  MockHttpServletRequest req=new MockHttpServletRequest();
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.inventory(req));
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.platformStock(req));
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.platformPage(req,1,50,null,"ALL","ALL",""));
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.inventoryPage(req,1,50));
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.thresholds(req));
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.rechargeHistory(req,1,50,"ALL",null,"","","","","created"));
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.threshold(req,new ConsoleController.StockThreshold(20,12)));
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.login(new ConsoleController.Login("test-admin","wrong"),req,new org.springframework.mock.web.MockHttpServletResponse()));
  c.login(new ConsoleController.Login("test-admin","synthetic-test-password"),req,new org.springframework.mock.web.MockHttpServletResponse());
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.add(req,new ConsoleController.Import("SAMPLE_ONLY")));
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.threshold(req,new ConsoleController.StockThreshold(20,12)));
  req.addHeader("X-CSRF-Token",req.getSession().getAttribute("console"));
  c.add(req,new ConsoleController.Import("SAMPLE_ONLY"));
  verify(inventory).add("charles","SAMPLE_ONLY");
  c.logout(req);
  assertThrows(cn.lkx.kami.support.BizException.class,()->c.session(req));
 }
}
