package cn.lkx.kami.provider;

import cn.lkx.kami.support.BizException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.client.RestClient;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CharlesAvailabilityTest {
    @org.junit.jupiter.api.Test
    void safeStatusTokens() {
        var data=new ObjectMapper().createObjectNode();
        assertEquals("<missing>",CharlesClient.diagnosticStatus(data.path("status")));
        for(String token:new String[]{"unused","available","unknown","0","false"})
            assertEquals(token,CharlesClient.diagnosticStatus(data.put("status",token).path("status")));
        for(String token:new String[]{"user@example.invalid","SAMPLE-KEY-123","used\nsecret"})
            assertEquals("<redacted>",CharlesClient.diagnosticStatus(data.put("status",token).path("status")));
        assertEquals("<null>",CharlesClient.diagnosticStatus(data.putNull("status").path("status")));
        assertEquals("<blank>",CharlesClient.diagnosticStatus(data.put("status"," ").path("status")));
    }

    @ParameterizedTest
    @CsvSource({
        "missing,unused,false,TEST,available",
        "unknown,unused,false,TEST,available",
        "unused,unused,false,TEST,available",
        "available,unused,false,TEST,available",
        "missing,used,true,TEST,blocked",
        "missing,unused,true,TEST,blocked",
        "missing,unused,false,OTHER,blocked",
        "missing,unknown,false,TEST,blocked",
        "used,unused,false,TEST,used"
    })
    void verifiesOnlyConfirmedUnusedCards(String state,String lookup,boolean found,String key,String expected) throws Exception {
        var mapper=new ObjectMapper();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var calls=new AtomicInteger();
        server.createContext("/api/orders/verify-card",x->{
            var data=mapper.createObjectNode().put("plan_type","plus");
            if(!state.equals("missing")) data.put("card_status",state);
            var bytes=mapper.writeValueAsBytes(Map.of("code",0,"data",data));
            x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();
        });
        server.createContext("/api/orders/lookup/batch",x->{
            calls.incrementAndGet();
            var item=Map.of("card_key",key,"card_status",lookup,"found",found);
            var bytes=mapper.writeValueAsBytes(Map.of("code",0,"data",Map.of("items",java.util.List.of(item))));
            x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();
        });
        server.start();
        try {
            var client=new CharlesClient(RestClient.create(),mapper,"http://127.0.0.1:"+server.getAddress().getPort());
            if(expected.equals("blocked")) assertThrows(BizException.class,()->client.verifyCard("TEST"));
            else assertEquals(expected,client.verifyCard("TEST").status());
            assertEquals(expected.equals("used")?0:1,calls.get());
        } finally {server.stop(0);}
    }
}
