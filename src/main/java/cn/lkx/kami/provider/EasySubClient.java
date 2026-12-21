package cn.lkx.kami.provider;

import cn.lkx.kami.service.CardInventory;
import cn.lkx.kami.support.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.luben.zstd.Zstd;
import org.springframework.web.client.RestClient;
import org.springframework.http.MediaType;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.security.GeneralSecurityException;

public final class EasySubClient implements ChannelClient {
    private final RestClient http;
    private final String key;
    private final ObjectMapper mapper;

    public EasySubClient(RestClient http, String key, ObjectMapper mapper) {
        this.http=http;
        this.key=key;
        this.mapper=mapper;
    }

    public Channel channel(){return Channel.EASYSUB;}

    private JsonNode post(String route, Object body) {
        JsonNode result;
        try {
            result=http.post().uri("https://api.easysub.site/api/v1/sub/"+route)
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
        } catch (RuntimeException unavailable) {
            throw new BizException(503,"充值渠道暂时不可用，请稍后重试");
        }
        if(result==null || result.path("code").asInt()!=200)
            throw new BizException(422,"precheckAccount".equals(route)?"账号预检未通过，请核对登录态和订阅状态":"渠道未确认请求，请核对卡密状态");
        return result;
    }

    private static String required(JsonNode n,String field){
        String value=n.path(field).textValue();
        if(value==null || value.isBlank())throw new BizException(502,"渠道响应不完整");
        return value;
    }

    private static JsonNode rows(JsonNode response,List<String> cards){
        var rows=response.path("results");
        if(!rows.isArray() || rows.size()!=cards.size())throw new BizException(502,"渠道返回数量异常");
        for(int i=0;i<cards.size();i++)
            if(!cards.get(i).equals(required(rows.get(i),"cdk")))throw new BizException(502,"渠道返回卡密不匹配");
        return rows;
    }

    public List<ChannelCard> stock(List<String> cards){
        if(cards.isEmpty() || cards.size()>100)throw new IllegalArgumentException("Invalid batch size");
        var data=rows(post("queryCdks",Map.of("key",key,"cdks",cards)),cards);
        List<ChannelCard> out=new ArrayList<>();
        for(var row:data){
            String state=switch(required(row,"status")){
                case "unused" -> "active".equals(row.path("reservation_status").asText())?"locked":"available";
                case "activating" -> "locked";
                case "activated" -> "used";
                case "disabled","destroyed","replaced" -> "invalid";
                case "expired" -> "expired";
                default -> "unknown";
            };
            out.add(new ChannelCard(row.path("product_name").asText(""),state,CardInventory.mask(required(row,"cdk"))));
        }
        return out;
    }

    public ChannelCard verifyCard(String card){
        var item=stock(List.of(card)).get(0);
        // Only resume our own reservation. verifyCdk checks the nonce before releasing credentials.
        if("locked".equals(item.status())){
            var lock=lock(card,false);
            return new ChannelCard(required(lock,"product_name"),"available",item.masked());
        }
        return item;
    }

    private String nonce(String card){
        try{
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(("easysub:"+card).getBytes(StandardCharsets.UTF_8)));
        }catch(GeneralSecurityException e){throw new IllegalStateException(e);}
    }

    private JsonNode lock(String card,boolean renew){
        var result=post("verifyCdk",Map.of("cdk",card,"request_nonce",nonce(card),"renew",renew,"expected_provider","openai"));
        if(!"openai".equals(required(result,"provider")) || result.hasNonNull("product_type"))
            throw new BizException(422,"仅支持 ChatGPT 订阅卡");
        return result;
    }

    public ChannelSession verifySession(String card,String session){
        return prepare(card,session).preview();
    }

    public static final class Prepared {
        private final ChannelSession preview;
        private final String payload;
        Prepared(ChannelSession preview,String payload){this.preview=preview;this.payload=payload;}
        public ChannelSession preview(){return preview;}
        public String payload(){return payload;}
    }

    // Store this result encrypted in the existing pending order, never return it to the browser.
    public Prepared prepare(String card,String session){
        if(session==null || session.getBytes(StandardCharsets.UTF_8).length>131072)
            throw new BizException(422,"请检查 Session 长度");
        var lock=lock(card,true);
        var body=mapper.createObjectNode();
        body.put("cdk",card);
        body.put("activation_token",required(lock,"activation_token"));
        body.put("token","zstd64:"+Base64.getEncoder().encodeToString(Zstd.compress(session.getBytes(StandardCharsets.UTF_8))));
        var check=post("precheckAccount",body);
        if(!check.path("eligible").asBoolean() || !"openai".equals(required(check,"provider")))
            throw new BizException(422,"当前账号不符合充值条件");
        if(check.hasNonNull("refreshed_token") && !check.path("refreshed_token").asText().isBlank())
            body.put("token",required(check,"refreshed_token"));
        return new Prepared(new ChannelSession(required(check,"email"),check.path("account_id").asText(null),
                check.path("plan_type").asText(null)),body.toString());
    }

    public ChannelOrder submit(String card,String session){return submitPrepared(card,prepare(card,session).payload()).order();}

    public record Accepted(ChannelOrder order,String queryToken) {
        @Override public String toString(){return "EasySub accepted";}
    }

    public Accepted submitPrepared(String card,String payload){
        JsonNode body;
        try{body=mapper.readTree(payload);}catch(Exception e){throw new BizException(422,"预检数据无效");}
        if(!card.equals(required(body,"cdk")))throw new BizException(409,"预检卡密不匹配");
        required(body,"activation_token");
        required(body,"token");
        var result=post("redeem",body);
        String no=required(result,"order_no");
        // Confirm completion against the order and account, even on immediate success.
        return new Accepted(new ChannelOrder(no,no,ChannelOrderStatus.PROCESSING,null),
                required(result,"order_query_token"));
    }

    public ChannelOrder query(String card,String id){
        var cards=List.of(card);
        var row=rows(post("queryOrder",Map.of("cdks",cards)),cards).get(0);
        if(row.path("code").asInt()!=200 || !row.has("order"))throw new BizException(502,"渠道查单异常");
        var order=row.path("order");
        if(order.isNull())return new ChannelOrder(null,null,ChannelOrderStatus.SUBMIT_UNKNOWN,null);
        return parseOrder(order,id);
    }

    public ChannelOrder poll(String card,String id,String token){
        if(id==null || token==null || token.isBlank())return query(card,id);
        try{
            return parseOrder(post("redeemResult",Map.of("order_query_token",token)).path("order"),id);
        }catch(BizException e){
            if(e.getStatus()!=422)throw e;
            return query(card,id);
        }
    }

    private ChannelOrder parseOrder(JsonNode order,String id){
        String no=required(order,"order_no");
        if(id!=null && !id.equals(no))return new ChannelOrder(no,no,ChannelOrderStatus.MANUAL_REVIEW,null);
        var status=switch(required(order,"status")){
            case "processing" -> ChannelOrderStatus.PROCESSING;
            case "success" -> ChannelOrderStatus.SUCCESS;
            case "failed" -> ChannelOrderStatus.FAILED;
            default -> ChannelOrderStatus.SUBMIT_UNKNOWN;
        };
        return new ChannelOrder(no,no,status,required(order,"account"));
    }
}
