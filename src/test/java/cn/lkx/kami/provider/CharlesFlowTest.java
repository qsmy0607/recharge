package cn.lkx.kami.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class CharlesFlowTest {
 @Test void submitsObjectTokenAndQueriesByOrderNumber() throws Exception {
  HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  ObjectMapper mapper=new ObjectMapper();
  java.util.concurrent.atomic.AtomicBoolean correct=new java.util.concurrent.atomic.AtomicBoolean();
  server.createContext("/api/orders/redeem",x->{
   var body=mapper.readTree(x.getRequestBody());
   correct.set(body.path("token").isObject() && !body.path("confirm").asBoolean(true));
   byte[] bytes="{\"code\":0,\"data\":{\"local_order_no\":\"sample-order\",\"status\":\"pending\"}}".getBytes(StandardCharsets.UTF_8);
   x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();
  });
  server.createContext("/api/orders/sample-order",x->{
   byte[] bytes="{\"code\":0,\"data\":{\"local_order_no\":\"sample-order\",\"status\":\"success\"}}".getBytes(StandardCharsets.UTF_8);
   x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);x.close();
  });
  server.createContext("/api/orders/verify-card",x->{
   byte[] bytes="{\"code\":40902,\"data\":null}".getBytes(StandardCharsets.UTF_8);
   x.sendResponseHeaders(409,bytes.length);x.getResponseBody().write(bytes);x.close();
  });
  server.start();
  try {
   CharlesClient client=new CharlesClient(RestClient.create(),mapper,"http://127.0.0.1:"+server.getAddress().getPort());
   assertEquals(ChannelOrderStatus.SUBMITTED,client.submit("SAMPLE_ONLY","{}").status());
   assertTrue(correct.get());
   assertEquals(ChannelOrderStatus.SUCCESS,client.query("SAMPLE_ONLY","sample-order").status());
   assertEquals("used",client.verifyCard("SAMPLE_ONLY").status());
  } finally {server.stop(0);}
 }
}
