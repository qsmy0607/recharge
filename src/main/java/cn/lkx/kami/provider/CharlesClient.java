package cn.lkx.kami.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.client.RestClient;
import org.springframework.http.MediaType;
import java.util.Map;

/** Charles 协议：token 必须是 JSON 对象，不能再次序列化。 */
public final class CharlesClient implements ChannelClient {
    private final RestClient http; private final ObjectMapper mapper; private final String baseUrl;
    public CharlesClient(RestClient http,ObjectMapper mapper,String baseUrl){this.http=http.mutate().requestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(8)).build())).build();this.mapper=mapper;this.baseUrl=baseUrl.replaceAll("/+$","");}
    @Override public Channel channel(){return Channel.CHARLES;}
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(CharlesClient.class);

    // Log only short status tokens. Never log a response body, key or account.
    public static String diagnosticStatus(JsonNode node) {
        if(node.isMissingNode()) return "<missing>";
        if(node.isNull()) return "<null>";
        if(!node.isValueNode()) return "<structured>";
        String token=node.asText();
        if(token.isBlank()) return "<blank>";
        if(!token.strip().matches("[A-Za-z_]{1,24}|[0-9]{1,3}")) return "<redacted>";
        return token.equals(token.strip())?token:"<padded>"+token.strip();
    }

    @Override public ChannelCard verifyCard(String cardCode) {
        JsonNode data=post("/orders/verify-card",Map.of("cardKey",cardCode));
        String plan=data.path("plan_type").asText(null);
        String state=data.path("card_status").asText("").strip().toLowerCase(java.util.Locale.ROOT);
        boolean missing=data.path("card_status").isMissingNode() || data.path("card_status").isNull();
        log.info("FIFO Charles verify card_status={} planPresent={} valid={}",
                diagnosticStatus(data.path("card_status")),plan!=null && !plan.isBlank(),
                diagnosticStatus(data.path("valid")));
        boolean needsLookup=missing || state.isEmpty() || "unknown".equals(state);
        if (needsLookup || "available".equals(state) || "unused".equals(state)) {
            // A successful verify response can contain only plan_type. Require positive
            // unused evidence for this exact key before returning a redeemable state.
            JsonNode items=lookupCards(java.util.List.of(cardCode));
            JsonNode item=items.path(0);
            boolean matched=items.isArray() && items.size()==1 && cardCode.equals(item.path("card_key").asText());
            boolean unused="unused".equalsIgnoreCase(item.path("card_status").asText());
            boolean noOrder=item.path("found").isBoolean() && !item.path("found").booleanValue()
                    && !item.hasNonNull("order") && !item.hasNonNull("local_order_no");
            log.info("FIFO Charles lookup card_status={} found={} matched={} hasOrder={} hasOrderNumber={} items={}",
                    diagnosticStatus(item.path("card_status")),diagnosticStatus(item.path("found")),matched,
                    item.hasNonNull("order"),item.hasNonNull("local_order_no"),items.size());
            if(matched && noOrder && !data.hasNonNull("order") && !data.hasNonNull("local_order_no")
                    && "expired".equalsIgnoreCase(item.path("card_status").asText()))
                return new ChannelCard(plan,"expired","CHARLES_****");
            if (!matched || !unused || !noOrder || (needsLookup && (plan==null || plan.isBlank()))
                    || data.hasNonNull("order") || data.hasNonNull("local_order_no")
                    || data.path("valid").asBoolean(true)==false) {
                log.warn("Charles verification inconclusive: missingStatus={} matched={} unused={} noOrder={}",
                        missing,matched,unused,noOrder);
                throw new cn.lkx.kami.support.BizException(409,"上游订单状态待核实，请稍后重试");
            }
            state="available";
        }
        return new ChannelCard(plan,state,"CHARLES_****");
    }
    @Override public ChannelSession verifySession(String cardCode,String sessionJson){try{JsonNode n=mapper.readTree(sessionJson);String email=n.at("/user/email").asText(null);if(email==null)email=n.at("/account/email").asText(null);String account=n.at("/account/id").asText(null);String token=n.path("accessToken").asText(null);if(token==null||token.isBlank())token=n.path("access_token").asText(null);if(email==null||account==null||token==null||token.isBlank())throw new IllegalArgumentException("Session 缺少账号或 accessToken");return new ChannelSession(email,account,n.at("/account/plan_type").asText("free"));}catch(Exception e){throw new IllegalArgumentException("Session 格式无效",e);}}
    @Override public ChannelOrder submit(String cardCode,String sessionJson){try{JsonNode token=mapper.readTree(sessionJson);JsonNode d=post("/orders/redeem",Map.of("cardKey",cardCode,"token",token,"confirm",false));if(d.path("needs_confirm").asBoolean(false))return new ChannelOrder(null,null,ChannelOrderStatus.MANUAL_REVIEW,null);return order(d);}catch(Exception e){throw new IllegalStateException("Charles request failed",e);}}
    @Override public ChannelOrder query(String cardCode,String upstreamOrderId){
        if(upstreamOrderId!=null && !upstreamOrderId.isBlank()) {
            if(!upstreamOrderId.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid upstream order id");
            String raw=http.get().uri(baseUrl+"/api/orders/"+upstreamOrderId).accept(MediaType.APPLICATION_JSON).retrieve().body(String.class);
            try { JsonNode root=mapper.readTree(raw); if(!root.path("code").isIntegralNumber()||root.path("code").intValue()!=0||!root.path("data").isObject()) throw new IllegalStateException("Invalid order response"); return order(root.get("data")); }
            catch(java.io.IOException e){throw new IllegalStateException("Invalid order response",e);}
        }
        JsonNode items=lookupCards(java.util.List.of(cardCode));
        if(!items.isArray()||items.size()!=1) throw new IllegalStateException("Invalid Charles card lookup");
        JsonNode row=items.get(0);
        if(!cardCode.equals(row.path("card_key").asText()) || !row.path("found").isBoolean()) throw new IllegalStateException("Charles card lookup mismatch");
        if(!row.path("found").booleanValue()){if(!"unused".equals(row.path("card_status").asText())||row.path("order").isObject())throw new IllegalStateException("Uncertain upstream stock");return new ChannelOrder(null,null,ChannelOrderStatus.SUBMIT_UNKNOWN,null);}
        JsonNode d=row.path("order");
        // Some Charles deployments return the order directly in the item.
        if(!d.isObject()&&row.path("local_order_no").isTextual()) d=row;
        return d.isObject()?order(d):new ChannelOrder(null,null,ChannelOrderStatus.SUBMIT_UNKNOWN,null);
    }
    public JsonNode lookupCards(java.util.List<String> cardCodes) {
        return post("/orders/lookup/batch", Map.of("cardKeys", cardCodes)).path("items");
    }

    private ChannelOrder order(JsonNode d){return new ChannelOrder(d.path("local_order_no").asText(null),d.path("local_order_no").asText(null),ChannelOrderStatus.fromCharles(d.path("status").asText()),d.path("email").asText(null));}
    private JsonNode post(String path,Object body){try{String raw=http.post().uri(baseUrl+"/api"+path).contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON).header("User-Agent","independent-recharge-client/1.0").body(body).exchange((request,response)->new String(response.getBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));JsonNode n=mapper.readTree(raw);int code=n.path("code").asInt(-1);if(path.equals("/orders/verify-card")&&code==40902){return mapper.createObjectNode().put("card_status","used");}if(path.equals("/orders/verify-card")&&code==40402){return mapper.createObjectNode().put("card_status","not_found");}if(code!=0||!n.path("data").isObject())throw new IllegalStateException("Charles business error: "+raw);return n.get("data");}catch(Exception e){throw new IllegalStateException("Charles request failed: "+e.getMessage(),e);}}
}
