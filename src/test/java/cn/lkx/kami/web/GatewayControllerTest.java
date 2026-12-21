package cn.lkx.kami.web;

import cn.lkx.kami.support.BizException;
import cn.lkx.kami.web.GatewayController.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;

class GatewayControllerTest {
    @Test void batchAndResults() {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:gateway;MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new FileSystemResource("migrations/029-gateway.sql"),new FileSystemResource("migrations/030-gateway-expiry.sql")).execute(ds);
        String key="k".repeat(40);
        var c=new GatewayController(new JdbcTemplate(ds)){
            @Override String agentKey(int id){return key;}
        };
        var req=new MockHttpServletRequest();
        assertThrows(BizException.class,()->c.list(req));
        req.getSession().setAttribute("console","test");
        var profile=new Edit(1,"one","https://example.org",null);
        assertThrows(BizException.class,()->c.edit("profile",profile,req));
        req.addHeader("X-CSRF-Token","test");
        c.edit("profile",profile,req);
        c.edit("node",new Edit(1,"server","BASE_URL",null),req);
        var batch=new Apply(1,profile.value(),List.of(1,2,3),false);
        assertThrows(BizException.class,()->c.apply(batch,req));
        assertThrows(BizException.class,()->c.poll(new Report(1,null,null,null),"bad"));
        for(int id:batch.nodes()) c.poll(new Report(id,null,null,null),key);
        assertThrows(BizException.class,()->c.edit("profile",new Edit(1,"one",profile.value(),"2026-02-29"),req));
        c.edit("profile",new Edit(1,"one",profile.value(),"2020-02-29"),req);
        c.edit("profile",profile,req);
        assertThrows(BizException.class,()->c.apply(batch,req));
        c.edit("profile",new Edit(1,"one",profile.value(),""),req);
        c.apply(batch,req);
        assertThrows(BizException.class,()->c.apply(batch,req));
        c.edit("profile",new Edit(1,"one","https://edited.org",null),req);
        for(int id:batch.nodes()){
            var job=(Map<?,?>)c.poll(new Report(id,null,null,null),key).data();
            assertEquals(profile.value(),job.get("value"));
            assertNull(c.poll(new Report(id,null,null,null),key).data());
            c.poll(new Report(id,(String)job.get("job"),id==2?"deploy":"ok",null),key);
        }
        var nodes=(List<?>)((Map<?,?>)c.list(req).data()).get("nodes");
        assertEquals(profile.value(),((Node)nodes.get(0)).applied());
        assertNull(((Node)nodes.get(1)).applied());
        assertEquals("ok",((Node)nodes.get(2)).state());
        var snapshot=new Snapshot("CHATPROXY","https://live.example","https://updated.example");
        c.poll(new Report(3,null,null,snapshot),key);
        var updated=(List<?>)((Map<?,?>)c.list(req).data()).get("nodes");
        assertEquals(snapshot,((Node)updated.get(2)).snapshot());
        assertNull(((Node)updated.get(0)).snapshot());
    }
}
