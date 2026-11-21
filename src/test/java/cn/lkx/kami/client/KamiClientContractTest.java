package cn.lkx.kami.client;

import cn.lkx.kami.config.KamiProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class KamiClientContractTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private MockRestServiceServer server;
    private KamiClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        KamiProperties props = new KamiProperties();
        // 所有请求均由内存模拟服务器拦截，不使用生产地址。
        props.setBaseUrl("https://kami.invalid");
        client = new KamiClient(builder.build(), mapper, props);
    }

    @Test
    void submitUsesDocumentedStringSessionAndSnakeCaseFields() {
        expect("v1/recharge/submit", "{\"card_code\":\"TEST\",\"session_json\":\"{}\"}",
                "{\"order\":{\"id\":123,\"order_no\":\"UPSTREAM\",\"status\":\"processing\",\"email_masked\":\"t***@example.com\"}}");
        KamiDtos.Order order = client.submit("TEST", "{}").order();
        assertEquals(123L, order.id());
        assertEquals("UPSTREAM", order.orderNo());
        assertEquals("t***@example.com", order.emailMasked());
        server.verify();
    }

    @Test
    void rejectionPreservesFalseAndAckText() {
        expect("v1/recharge/confirm", "{\"card_code\":\"TEST\",\"order_id\":123,\"accepted\":false,\"nonce\":\"nonce\",\"ack_text\":\"\"}", "{\"order\":{\"id\":123,\"status\":\"failed\"}}");
        client.confirm("TEST", 123L, false, "nonce", "");
        server.verify();
    }

    @Test
    void queueForwardsFalseRatherThanAutomaticallyAcknowledging() {
        expect("v1/recharge/queue", "{\"card_code\":\"TEST\",\"order_id\":123,\"enabled\":true,\"ack_paid\":false}", "{\"order\":{\"id\":123,\"status\":\"processing\"}}");
        client.queue("TEST", 123L, true, false);
        server.verify();
    }

    @Test
    void stoppingQueueOmitsPaidAcknowledgement() {
        expect("v1/recharge/queue", "{\"card_code\":\"TEST\",\"order_id\":123,\"enabled\":false}", "{\"order\":{\"id\":123,\"status\":\"processing\"}}");
        client.queue("TEST", 123L, false, true);
        server.verify();
    }

    @Test
    void documentedPreviewAndConfirmationFieldsDeserialize() throws Exception {
        KamiDtos.SessionVerifyResp response = mapper.readValue("""
                {"voucher":{"masked":"TEST-***","product_name":"PLUS","status":"available"},
                 "preview":{"email":"redacted@example.invalid","account_id":"account","plan_type":"free",
                 "organization_id":"未识别","access_token_present":true}}
                """, KamiDtos.SessionVerifyResp.class);
        assertEquals("PLUS", response.voucher().productName());
        assertEquals("account", response.preview().accountId());
        assertEquals("free", response.preview().planType());
        assertEquals("未识别", response.preview().organizationId());
        assertTrue(response.preview().accessTokenPresent());
        KamiDtos.Confirmation confirmation = mapper.readValue("""
                {"nonce":"nonce","kind":"paid","warning":"风险提示","required_text":" 原文 ","expires_at":"2099-01-01T00:00:00Z"}
                """, KamiDtos.Confirmation.class);
        assertEquals(" 原文 ", confirmation.requiredText());
        assertEquals("2099-01-01T00:00:00Z", confirmation.expiresAt());
        JsonNode tree = mapper.valueToTree(confirmation);
        assertTrue(tree.has("required_text"));
        assertFalse(tree.has("requiredText"));
    }

    @Test
    void malformedJsonIsNotAcceptedAsSuccessfulSubmit() {
        server.expect(requestTo("https://kami.invalid/partner-api.php?route=v1/recharge/submit"))
                .andRespond(withSuccess("<html>测试异常</html>", MediaType.APPLICATION_JSON));
        assertThrows(RuntimeException.class, () -> client.submit("TEST", "{}"));
        server.verify();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"", "null", "[]", "{}", "{\"order\":null}"})
    void missingOrNonObjectSubmitResponseIsUnknown(String response) {
        server.expect(requestTo("https://kami.invalid/partner-api.php?route=v1/recharge/submit"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        assertThrows(RuntimeException.class, () -> client.submit("TEST", "{}"));
        server.verify();
    }

    private void expect(String route, String request, String response) {
        server.expect(requestTo("https://kami.invalid/partner-api.php?route=" + route))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json(request, true))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    }
}
