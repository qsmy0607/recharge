package cn.lkx.kami.provider;

import cn.lkx.kami.support.BizException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class LiuliClientTest {
    final RestClient.Builder builder = RestClient.builder();
    final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    final ObjectMapper mapper = new ObjectMapper();
    final LiuliClient client = new LiuliClient(builder.build(), mapper, "test", "secret");
    final String base = "https://aipay.585dg.com/api/open/v1/recharge/";

    final String fullSession = """
        {
          "user": {"id": "user_1", "email": "customer@example.com", "name": "Customer"},
          "account": {"id": "acct_1", "planType": "free"},
          "accessToken": "acc_token_123",
          "sessionToken": "sess_token_456",
          "expires": "2026-12-31T00:00:00.000Z",
          "extraField": "must-be-preserved"
        }
        """;

    @Test
    void signedReadOnlyCheck() {
        server.expect(requestTo(base + "capabilities")).andExpect(method(HttpMethod.GET))
                .andExpect(content().bytes(new byte[0])).andExpect(header("X-API-Key", "test"))
                .andRespond(withSuccess("""
                    {"code":"OK","data":{"cardKeyVerification":true,"liveExecutionEnabled":false}}
                    """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "card-keys/verify")).andExpect(method(HttpMethod.POST))
                .andExpect(request -> {
                    try {
                        var h = request.getHeaders();
                        var hex = java.util.HexFormat.of();
                        var bytes = ((MockClientHttpRequest) request).getBodyAsBytes();
                        assertEquals("{\"cardKey\":\"PLUS-X\"}", new String(bytes, UTF_8));
                        var msg = "POST\n/open/v1/recharge/card-keys/verify\n" + h.getFirst("X-Timestamp") + "\n"
                                + h.getFirst("X-Nonce") + "\n"
                                + hex.formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
                        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
                        mac.init(new javax.crypto.spec.SecretKeySpec("secret".getBytes(UTF_8), "HmacSHA256"));
                        assertEquals(hex.formatHex(mac.doFinal(msg.getBytes(UTF_8))), h.getFirst("X-Signature"));
                    } catch (java.security.GeneralSecurityException e) {
                        throw new AssertionError(e);
                    }
                }).andRespond(withSuccess("""
                    {"code":"OK","data":{"valid":true,"status":"unused","plan":"plus"}}
                    """, MediaType.APPLICATION_JSON));
        assertEquals(new LiuliClient.Check(true, "unused", "plus", false), client.verify("PLUS-X"));
        server.verify();
    }

    @Test
    void deniedBeforeSendingCard() {
        assertThrows(BizException.class, () -> client.verify("x".repeat(129)));
        server.expect(requestTo(base + "capabilities"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"IP_DENIED\",\"message\":\"来源 IP 不在白名单\",\"data\":{\"sourceIp\":\"198.51.100.8\"}}"));
        BizException ex = assertThrows(BizException.class, () -> client.verify("X"));
        assertEquals(403, ex.getStatus());
        assertTrue(ex.getMessage().contains("198.51.100.8"));
        server.verify();
    }

    @Test
    void verifyCardMapsStatusesSafely() {
        expectVerify(true, "unused", "plus", true);
        var ok = client.verifyCard("PLUS-123456789");
        assertEquals("available", ok.status());
        assertEquals("plus", ok.productName());
        server.verify();
        server.reset();

        expectVerify(false, "unused", "plus", true);
        assertEquals("unknown", client.verifyCard("PLUS-123456789").status());
        server.verify();
        server.reset();

        expectVerify(false, "expired", "plus", true);
        assertEquals("expired", client.verifyCard("PLUS-123456789").status());
        server.verify();
        server.reset();

        expectVerify(false, "void", "plus", true);
        assertEquals("invalid", client.verifyCard("PLUS-123456789").status());
        server.verify();
        server.reset();

        expectVerify(false, "frozen", "plus", true);
        assertEquals("invalid", client.verifyCard("PLUS-123456789").status());
        server.verify();
        server.reset();

        expectVerify(false, "used", "plus", true);
        assertEquals("used", client.verifyCard("PLUS-123456789").status());
        server.verify();
        server.reset();

        expectVerify(false, "reserved", "plus", true);
        assertEquals("reserved", client.verifyCard("PLUS-123456789").status());
        server.verify();
    }

    @Test
    void verifySessionValidatesWithoutReservingCard() {
        assertThrows(BizException.class, () -> client.verifySession("PLUS-X", "{\"user\":{\"email\":\"a@b.com\"}}"));

        expectVerify(true, "unused", "plus", true);
        ChannelSession preview = client.verifySession("PLUS-X", fullSession);
        assertEquals("customer@example.com", preview.email());
        assertEquals("acct_1", preview.accountId());
        assertEquals("free", preview.planType());
        server.verify();
        server.reset();

        expectVerify(true, "unused", "plus", false);
        assertEquals(503, assertThrows(BizException.class,
                () -> client.verifySession("PLUS-X", fullSession)).getStatus());
        server.verify();
    }

    @Test
    void prepareConfirmQueryAndCancelFlow() {
        server.expect(requestTo(base + "capabilities")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                    {"code":"OK","data":{"cardKeyVerification":true,"liveExecutionEnabled":true}}
                    """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "prepare")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "order-idemp-12345678"))
                .andExpect(request -> {
                    var bytes = ((MockClientHttpRequest) request).getBodyAsBytes();
                    var tree = mapper.readTree(bytes);
                    assertEquals("PLUS-X", tree.path("cardKey").asText());
                    assertEquals("auto", tree.path("channel").asText());
                    assertEquals("sess_token_456", tree.path("session").path("sessionToken").asText());
                    assertEquals("must-be-preserved", tree.path("session").path("extraField").asText());
                })
                .andRespond(withSuccess("""
                    {"code":"OK","data":{
                      "taskId":"rt_0123456789abcdef",
                      "accountEmail":"customer@example.com",
                      "overallStatus":"prepared",
                      "chargeStatus":"prepared",
                      "renewalStatus":"not_started"
                    }}
                    """, MediaType.APPLICATION_JSON));

        ChannelOrder prepared = client.prepare("PLUS-X", fullSession, "order-idemp-12345678");
        assertEquals("rt_0123456789abcdef", prepared.upstreamId());
        assertEquals(ChannelOrderStatus.RESERVED, prepared.status());
        assertEquals("customer@example.com", prepared.emailMasked());
        server.verify();
        server.reset();

        server.expect(requestTo(base + "confirm")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"taskId\":\"rt_0123456789abcdef\"}"))
                .andRespond(withSuccess("""
                    {"code":"OK","data":{
                      "taskId":"rt_0123456789abcdef",
                      "accountEmail":"customer@example.com",
                      "overallStatus":"processing",
                      "chargeStatus":"pending",
                      "renewalStatus":"not_started"
                    }}
                    """, MediaType.APPLICATION_JSON));
        ChannelOrder confirmed = client.confirm("rt_0123456789abcdef");
        assertEquals(ChannelOrderStatus.PROCESSING, confirmed.status());
        server.verify();
        server.reset();

        server.expect(requestTo(base + "tasks/rt_0123456789abcdef")).andExpect(method(HttpMethod.GET))
                .andExpect(content().bytes(new byte[0]))
                .andRespond(withSuccess("""
                    {"code":"OK","data":{
                      "taskId":"rt_0123456789abcdef",
                      "accountEmail":"customer@example.com",
                      "overallStatus":"manual_pending",
                      "chargeStatus":"success",
                      "renewalStatus":"failed"
                    }}
                    """, MediaType.APPLICATION_JSON));
        ChannelOrder queried = client.query("PLUS-X", "rt_0123456789abcdef");
        assertEquals(ChannelOrderStatus.SUCCESS, queried.status());
        server.verify();
        server.reset();

        server.expect(requestTo(base + "cancel")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"taskId\":\"rt_0123456789abcdef\"}"))
                .andRespond(withSuccess("""
                    {"code":"OK","data":{
                      "taskId":"rt_0123456789abcdef",
                      "overallStatus":"cancelled",
                      "chargeStatus":"cancelled"
                    }}
                    """, MediaType.APPLICATION_JSON));
        assertEquals(ChannelOrderStatus.FAILED, client.cancel("rt_0123456789abcdef").status());
        server.verify();
    }

    @Test
    void taskStatusMappingMatchesSpec() {
        assertEquals(ChannelOrderStatus.SUCCESS, LiuliClient.mapTaskStatus("success", "success"));
        assertEquals(ChannelOrderStatus.SUCCESS, LiuliClient.mapTaskStatus("processing", "success"));
        assertEquals(ChannelOrderStatus.SUCCESS, LiuliClient.mapTaskStatus("manual_pending", "success"));
        assertEquals(ChannelOrderStatus.MANUAL_REVIEW, LiuliClient.mapTaskStatus("manual_pending", "failed"));
        assertEquals(ChannelOrderStatus.RESERVED, LiuliClient.mapTaskStatus("prepared", "prepared"));
        assertEquals(ChannelOrderStatus.PROCESSING, LiuliClient.mapTaskStatus("queued", "pending"));
        assertEquals(ChannelOrderStatus.PROCESSING, LiuliClient.mapTaskStatus("processing", "submitting"));
        assertEquals(ChannelOrderStatus.SUBMIT_UNKNOWN, LiuliClient.mapTaskStatus("unknown", "unconfirmed"));
        assertEquals(ChannelOrderStatus.SUBMIT_UNKNOWN, LiuliClient.mapTaskStatus("failed", "unrecognized"));
        assertEquals(ChannelOrderStatus.FAILED, LiuliClient.mapTaskStatus("failed", "failed"));
        assertEquals(ChannelOrderStatus.FAILED, LiuliClient.mapTaskStatus("failed", "ineligible"));
        assertEquals(ChannelOrderStatus.FAILED, LiuliClient.mapTaskStatus("cancelled", "cancelled"));
    }

    @Test
    void prepareCancelsTaskWhenAccountEmailMismatchesSession() {
        server.expect(requestTo(base + "capabilities")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                    {"code":"OK","data":{"cardKeyVerification":true,"liveExecutionEnabled":true}}
                    """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "prepare")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                    {"code":"OK","data":{
                      "taskId":"rt_mismatch",
                      "accountEmail":"other@example.com",
                      "overallStatus":"prepared",
                      "chargeStatus":"prepared"
                    }}
                    """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "cancel")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"taskId\":\"rt_mismatch\"}"))
                .andRespond(withSuccess("""
                    {"code":"OK","data":{
                      "taskId":"rt_mismatch",
                      "overallStatus":"cancelled",
                      "chargeStatus":"cancelled"
                    }}
                    """, MediaType.APPLICATION_JSON));

        BizException ex = assertThrows(BizException.class,
                () -> client.prepare("PLUS-X", fullSession, "order-idemp-mismatch"));
        assertEquals(409, ex.getStatus());
        server.verify();
    }

    private void expectVerify(boolean valid, String status, String plan, boolean live) {
        server.expect(requestTo(base + "capabilities")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "{\"code\":\"OK\",\"data\":{\"cardKeyVerification\":true,\"liveExecutionEnabled\":" + live + "}}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "card-keys/verify")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(
                        "{\"code\":\"OK\",\"data\":{\"valid\":" + valid + ",\"status\":\"" + status + "\",\"plan\":\"" + plan + "\"}}",
                        MediaType.APPLICATION_JSON));
    }
}
