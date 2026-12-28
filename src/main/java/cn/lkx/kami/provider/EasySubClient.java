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
    private final String nonceKey;
    private volatile long retryAt;

    public boolean hasBatchKey(){return key!=null && !key.isBlank();}
    private final ObjectMapper mapper;

    public EasySubClient(RestClient http, String key, ObjectMapper mapper,String nonceKey) {
        this.nonceKey=nonceKey;
        this.http=http;
        this.key=key;
        this.mapper=mapper;
    }

    public Channel channel(){return Channel.EASYSUB;}

    private JsonNode post(String route, Object body) {
        if(System.currentTimeMillis()<retryAt)throw new BizException(429,"渠道限流，请稍后重试");
        JsonNode result;
        try {
            result=http.post().uri("https://api.easysub.site/api/v1/sub/"+route)
                    .accept(MediaType.APPLICATION_JSON).header("User-Agent","YourClient/1.0")
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
        } catch (org.springframework.web.client.RestClientResponseException e) {
            int status=e.getStatusCode().value();
            if(status==429 || status==503){
                int seconds=30;
                var headers=e.getResponseHeaders();
                if(headers!=null){
                    try{seconds=Math.max(1,Integer.parseInt(headers.getFirst("Retry-After")));}
                    catch(NumberFormatException ignored){}
                }
                retryAt=Math.max(retryAt,System.currentTimeMillis()+seconds*1000L);
                throw new BizException(status,"渠道繁忙，请稍后重试");
            }
            throw new BizException(502,"渠道请求失败，请稍后重试");
        } catch (RuntimeException unavailable) {
            throw new BizException(503,"充值渠道暂时不可用，请稍后重试");
        }
        if(result==null || !result.hasNonNull("code"))throw new BizException(502,"渠道响应不完整");
        if(result.path("code").asInt()!=200)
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
        if(!hasBatchKey())throw new BizException(503,"EasySub 批量查卡需配置批次查询密钥");
        if(cards.isEmpty() || cards.size()>100 || cards.stream().anyMatch(c->c==null || c.isBlank()))throw new IllegalArgumentException("Invalid batch size");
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
        var result=post("verifyCdk",Map.of("cdk",card,"expected_provider","openai"));
        validateProvider(result);
        if(!result.path("valid").asBoolean(true) || !result.path("available").asBoolean(true)
                || "active".equals(result.path("reservation_status").asText())
                || !Set.of("unused","available").contains(result.path("status").asText("unused")))
            throw new BizException(409,"EasySub 未确认卡密可用，请核对卡密状态");
        return new ChannelCard(required(result,"product_name"),"available",CardInventory.mask(card));
    }

    private static void validateProvider(JsonNode result){
        if((result.hasNonNull("provider") && !"openai".equals(required(result,"provider"))) || result.hasNonNull("product_type"))
            throw new BizException(422,"仅支持 ChatGPT 订阅卡");
    }

    private String nonce(String card){
        try{
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(nonceKey.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(("easysub:"+card).getBytes(StandardCharsets.UTF_8)));
        }catch(GeneralSecurityException e){throw new IllegalStateException(e);}
    }

    private JsonNode lock(String card,boolean renew){
        var result=post("verifyCdk",Map.of("cdk",card,"request_nonce",nonce(card),"renew",renew,"expected_provider","openai"));
        validateProvider(result);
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
    private String encodeSession(String session){
        if(session==null || session.getBytes(StandardCharsets.UTF_8).length>131072)
            throw new BizException(422,"请检查 Session 长度");
        return "zstd64:"+Base64.getEncoder().encodeToString(Zstd.compress(session.getBytes(StandardCharsets.UTF_8)));
    }

    public JsonNode queryBilling(String session){
        return post("queryBilling",Map.of("token",encodeSession(session)));
    }

    public Prepared prepare(String card,String session){
        String token=encodeSession(session);
        JsonNode local;
        try{local=mapper.readTree(session);}catch(Exception e){throw new BizException(422,"Session 格式无效");}
        String email=required(local.path("user"),"email");
        String account=required(local.path("account"),"id");
        var lock=lock(card,true);
        var body=mapper.createObjectNode();
        body.put("cdk",card);
        body.put("activation_token",required(lock,"activation_token"));
        body.put("token",token);
        var check=post("precheckAccount",body);
        if(!check.path("eligible").asBoolean() || (check.hasNonNull("provider") && !"openai".equals(required(check,"provider"))))
            throw new BizException(422,"当前账号不符合充值条件");
        if(!email.equalsIgnoreCase(required(check,"email")) || !account.equals(required(check,"account_id")))
            throw new BizException(409,"预检账号与 Session 不一致，已中止充值");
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
        return parseRow(queryOrders(List.of(card)).get(0),id);
    }

    public boolean hasOrderAfterVerification(String card){
        if(card==null || card.isBlank())throw new IllegalArgumentException("Invalid card");
        var cards=List.of(card);
        var response=post("queryOrder",Map.of("cdks",cards));
        // EasySub can omit results for a single card. Never infer a completed order.
        if(response.isObject() && response.size()==2 && response.path("code").isIntegralNumber()
                && "".equals(response.path("error").textValue()))
            return false;
        return parseRow(rows(response,cards).get(0),null).upstreamId()!=null;
    }

    public JsonNode queryOrders(List<String> cards){
        if(cards.isEmpty() || cards.size()>50 || cards.stream().anyMatch(c->c==null || c.isBlank()))
            throw new IllegalArgumentException("Invalid order batch");
        return rows(post("queryOrder",Map.of("cdks",cards)),cards);
    }

    private ChannelOrder parseRow(JsonNode row,String id){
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
