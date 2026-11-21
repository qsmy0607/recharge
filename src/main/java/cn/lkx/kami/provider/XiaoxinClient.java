package cn.lkx.kami.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.client.RestClient;

import java.util.Map;

/** Xiaoxin 协议：token 始终是完整 Session JSON 字符串。 */
public final class XiaoxinClient implements ChannelClient {
    private final RestClient http; private final ObjectMapper mapper; private final String baseUrl;
    public XiaoxinClient(RestClient http, ObjectMapper mapper, String baseUrl) {
        this.http=http; this.mapper=mapper; this.baseUrl=baseUrl.replaceAll("/+$", "");
    }
    @Override public Channel channel(){ return Channel.XIAOXIN; }
    @Override public ChannelCard verifyCard(String cardCode){
        JsonNode d=post("/cards/validate", Map.of("cardCode", cardCode));
        return new ChannelCard(text(d,"productName"), d.path("cardStatus").asInt()==1?"available":text(d,"cardStatusText"), null);
    }
    @Override public ChannelSession verifySession(String cardCode,String sessionJson){
        JsonNode d=post("/tokens/validate", Map.of("token",sessionJson));
        return new ChannelSession(text(d,"email"),null,null);
    }
    @Override public ChannelOrder submit(String cardCode,String sessionJson){
        JsonNode d=post("/orders", Map.of("cardCode",cardCode,"token",sessionJson));
        return order(d);
    }
    @Override public ChannelOrder query(String cardCode,String upstreamOrderId){
        JsonNode d=post("/orders/query-by-card", Map.of("cardCodes",java.util.List.of(cardCode)));
        if(!d.isArray() || d.size()!=1 || !cardCode.equals(d.get(0).path("cardCode").asText())) throw new IllegalStateException("invalid Xiaoxin lookup response");
        JsonNode x=d.get(0); if(!x.path("found").asBoolean(false)) return new ChannelOrder(null,null,ChannelOrderStatus.SUBMIT_UNKNOWN,null);
        return new ChannelOrder(x.path("orderId").asText(),null,ChannelOrderStatus.fromXiaoxin(x.path("status").asText()),x.path("email").asText(null));
    }
    private ChannelOrder order(JsonNode d){ return new ChannelOrder(d.path("orderId").asText(),null,ChannelOrderStatus.fromXiaoxin(d.path("status").asText()),d.path("email").asText(null)); }
    private JsonNode post(String path,Object body){
        try { String raw=http.post().uri(baseUrl+"/api/v1/guest"+path).body(body).retrieve().body(String.class); JsonNode n=mapper.readTree(raw); if(n.path("code").asInt()!=200||n.path("data").isNull()) throw new IllegalStateException("Xiaoxin business error"); return n.get("data"); }
        catch(Exception e){ throw new IllegalStateException("Xiaoxin request failed",e); }
    }
    private static String text(JsonNode n,String k){ return n.path(k).isMissingNode()?null:n.path(k).asText(null); }
}
