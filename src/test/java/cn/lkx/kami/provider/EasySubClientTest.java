package cn.lkx.kami.provider;

import cn.lkx.kami.support.BizException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class EasySubClientTest {
    static final String SESSION="""
        {"user":{"email":"a@example.com"},"account":{"id":"A"}}
        """;
    final RestClient.Builder builder=RestClient.builder();
    final MockRestServiceServer server=MockRestServiceServer.bindTo(builder).build();
    final EasySubClient client=new EasySubClient(builder.build(),"test-key",new ObjectMapper(),"nonce-secret");
    final String base="https://api.easysub.site/api/v1/sub/";

    @Test void singleCardNeedsNoBatchKey(){
        var single=new EasySubClient(builder.build(),"",new ObjectMapper(),"secret");
        server.expect(requestTo(base+"verifyCdk")).andExpect(header("Accept","application/json"))
            .andExpect(header("User-Agent","YourClient/1.0"))
            .andExpect(content().json("""
                {"cdk":"X","expected_provider":"openai"}
                """,true)).andRespond(withSuccess("""
                {"code":200,"product_name":"Plus","provider":"openai"}
                """,MediaType.APPLICATION_JSON));
        assertEquals("available",single.verifyCard("X").status());
        assertThrows(BizException.class,()->single.stock(List.of("X")));
        server.verify();
    }

    @Test void mismatchStopsBeforeRedeem(){
        server.expect(requestTo(base+"verifyCdk")).andRespond(withSuccess("""
            {"code":200,"activation_token":"lock"}
            """,MediaType.APPLICATION_JSON));
        server.expect(requestTo(base+"precheckAccount")).andRespond(withSuccess("""
            {"code":200,"eligible":true,"email":"a@example.com","account_id":"B"}
            """,MediaType.APPLICATION_JSON));
        assertEquals(409,assertThrows(BizException.class,()->client.submit("X",SESSION)).getStatus());
        server.verify();
    }

    @Test void throttledRequestsWait(){
        server.expect(requestTo(base+"verifyCdk")).andRespond(withStatus(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS)
            .header("Retry-After","60"));
        for(int i=0;i<2;i++)assertEquals(429,assertThrows(BizException.class,()->client.verifyCard("X")).getStatus());
        server.verify();
    }

    @Test void stockIsReadOnly(){
        server.expect(requestTo(base+"queryCdks")).andExpect(jsonPath("$.key").value("test-key"))
                .andRespond(withSuccess("""
                    {"code":200,"results":[{"cdk":"X","status":"unused"},{"cdk":"Y","status":"activated"},
                     {"cdk":"Z","status":"unused","reservation_status":"active"}]}
                    """,MediaType.APPLICATION_JSON));
        assertEquals(List.of("available","used","locked"),client.stock(List.of("X","Y","Z")).stream().map(ChannelCard::status).toList());
        server.verify();
    }

    @Test void precheckRefreshAndConfirm(){
        server.expect(requestTo(base+"verifyCdk")).andExpect(jsonPath("$.renew").value(true))
            .andExpect(jsonPath("$.request_nonce").isNotEmpty())
            .andRespond(withSuccess("""
                {"code":200,"provider":"openai","activation_token":"lock"}
                """,MediaType.APPLICATION_JSON));
        server.expect(requestTo(base+"precheckAccount")).andExpect(jsonPath("$.activation_token").value("lock"))
            .andExpect(jsonPath("$.token").value(org.hamcrest.Matchers.startsWith("zstd64:")))
            .andRespond(withSuccess("""
                {"code":200,"provider":"openai","eligible":true,"account_id":"A","email":"a@example.com","refreshed_token":"zstd64:new"}
                """,MediaType.APPLICATION_JSON));
        server.expect(requestTo(base+"redeem")).andExpect(jsonPath("$.token").value("zstd64:new"))
            .andRespond(withSuccess("""
                {"code":200,"order_no":"N","status":"processing","order_query_token":"ticket"}
                """,MediaType.APPLICATION_JSON));
        server.expect(requestTo(base+"redeemResult")).andExpect(jsonPath("$.order_query_token").value("ticket")).andRespond(withSuccess("""
                {"code":200,"order":{"order_no":"N","status":"success","account":"a@example.com"}}
                """,MediaType.APPLICATION_JSON));
        assertEquals(ChannelOrderStatus.PROCESSING,client.submit("X",SESSION).status());
        assertEquals(ChannelOrderStatus.SUCCESS,client.poll("X","N","ticket").status());
        server.verify();
    }

    @Test void businessFailureIsNotSuccess(){
        server.expect(requestTo(base+"verifyCdk")).andRespond(withSuccess("""
            {"code":0,"error":"private detail"}
            """,MediaType.APPLICATION_JSON));
        assertFalse(assertThrows(BizException.class,()->client.submit("X",SESSION)).getMessage().contains("private detail"));
        server.verify();
    }

    @Test void failedOrder(){
        server.expect(requestTo(base+"queryOrder")).andRespond(withSuccess("""
            {"code":200,"results":[{"code":200,"cdk":"X","order":{"order_no":"N","status":"failed","account":"a@example.com"}}]}
            """,MediaType.APPLICATION_JSON));
        assertEquals(ChannelOrderStatus.FAILED,client.query("X","N").status());
        server.verify();
    }

    @Test void verifiedCardWithEmptyOrderEnvelope(){
        server.expect(requestTo(base+"verifyCdk")).andRespond(withSuccess("""
            {"code":200,"error":"","provider":"openai","product_name":"ChatGPT Plus","plan":"chatgptplusplan","activation_token":"dummy"}
            """,MediaType.APPLICATION_JSON));
        server.expect(requestTo(base+"queryOrder")).andRespond(withSuccess("""
            {"code":200,"error":""}
            """,MediaType.APPLICATION_JSON));
        assertEquals("available",client.verifyCard("X").status());
        assertFalse(client.hasOrderAfterVerification("X"));
        server.verify();
        server.reset();
        server.expect(requestTo(base+"queryOrder")).andRespond(withSuccess("""
            {"code":200,"error":""}
            """,MediaType.APPLICATION_JSON));
        assertThrows(BizException.class,()->client.query("X","N"));
        server.verify();
    }

    @Test void incompleteOrUnexpectedOrderDataStillBlocks(){
        for(String body:List.of("""
            {"code":200}
            ""","""
            {"code":200,"error":"unavailable"}
            ""","""
            {"code":200,"error":"","order":{"order_no":"N"}}
            """)){
            server.expect(requestTo(base+"queryOrder")).andRespond(withSuccess(body,MediaType.APPLICATION_JSON));
            assertEquals(502,assertThrows(BizException.class,()->client.hasOrderAfterVerification("X")).getStatus());
            server.verify();
            server.reset();
        }
    }

    @Test void expiredTicketFallsBackToCard(){
        server.expect(requestTo(base+"redeemResult")).andRespond(withSuccess("{\"code\":0}",MediaType.APPLICATION_JSON));
        server.expect(requestTo(base+"queryOrder")).andRespond(withSuccess("""
            {"code":200,"results":[{"code":200,"cdk":"X","order":{"order_no":"N","status":"failed","account":"a@example.com"}}]}
            """,MediaType.APPLICATION_JSON));
        assertEquals(ChannelOrderStatus.FAILED,client.poll("X","N","expired").status());
        server.verify();
    }
}
