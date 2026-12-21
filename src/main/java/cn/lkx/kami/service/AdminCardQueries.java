package cn.lkx.kami.service;
import cn.lkx.kami.support.*;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
@Service
public class AdminCardQueries {
 private final JdbcTemplate db;private final CryptoService crypto;
 public AdminCardQueries(JdbcTemplate db,CryptoService crypto){this.db=db;this.crypto=crypto;}
 public record Page(List<Map<String,Object>> items,long total,int page,int pageSize){}
 public static void validatePage(int page,int size){if(page<1||page>1000000||size<1||size>100)throw new BizException(422,"Invalid page");}
 private Page page(String select,String where,List<Object> args,int page,int size){
  validatePage(page,size);long total=db.queryForObject("SELECT COUNT(*) FROM ("+select+") cards WHERE "+where,Long.class,args.toArray());
  int actual=(int)Math.min(page,Math.max(1,(total+size-1)/size));var values=new ArrayList<Object>(args);values.add(size);values.add((actual-1)*size);
  return new Page(db.queryForList("SELECT * FROM ("+select+") cards WHERE "+where+" ORDER BY id DESC LIMIT ? OFFSET ?",values.toArray()),total,actual,size);
 }
 public Page platform(int page,int size,Integer usd,String status,String source,String query){
  String base="SELECT p.id,p.inventory_id,p.masked,p.state,CASE WHEN p.manually_issued=TRUE OR (NOT EXISTS(SELECT 1 FROM shop_orders sale WHERE sale.platform_card_id=p.id) AND (SELECT redeemed.status FROM orders redeemed WHERE redeemed.card_hash=i.card_hash ORDER BY redeemed.id DESC LIMIT 1)='SUCCESS') THEN TRUE ELSE FALSE END AS manually_issued,p.previous_id,p.created_at,u.issue_kind,u.discovered_at,u.checked_at,u.upstream_order_no issue_order_no,u.account_enc issue_account_enc,i.masked upstream_masked,i.provider upstream_provider,i.created_at upstream_created_at,d.usd_value,p.card_hash platform_hash,i.card_hash upstream_hash,CASE WHEN x.platform_card_id IS NOT NULL THEN 'SUCCESS' ELSE (SELECT r.status FROM orders r WHERE r.card_hash=i.card_hash ORDER BY r.id DESC LIMIT 1) END redemption_status,x.source redemption_source,x.account_enc redemption_account_enc,x.upstream_order_no redemption_order_no,x.ordered_at redemption_ordered_at,x.completed_at redemption_completed_at,(SELECT r.email_masked FROM orders r WHERE r.card_hash=i.card_hash AND r.status='SUCCESS' ORDER BY r.id DESC LIMIT 1) site_redemption_account,(SELECT o.order_no FROM shop_orders o WHERE o.platform_card_id=p.id ORDER BY o.id LIMIT 1) sale_order_no FROM platform_cards p JOIN card_inventory i ON i.id=p.inventory_id LEFT JOIN inventory_denominations d ON d.inventory_id=i.id LEFT JOIN upstream_card_issues u ON u.inventory_id=i.id AND p.state<>'REVOKED' LEFT JOIN platform_redemptions x ON x.platform_card_id=p.id";
  String state="CASE WHEN state='REVOKED' THEN 'REVOKED' WHEN redemption_status='SUCCESS' THEN 'SUCCESS' WHEN state='DISABLED' THEN 'DISABLED' WHEN redemption_status='FAILED' THEN 'FAILED' WHEN redemption_status IN ('RESERVED','PENDING_SUBMIT','SUBMITTED','PROCESSING','AWAITING_CONFIRMATION') THEN 'PROCESSING' WHEN redemption_status IS NOT NULL OR state<>'ACTIVE' THEN 'REVIEW' WHEN sale_order_no IS NOT NULL THEN 'SOLD' WHEN manually_issued=TRUE THEN 'ISSUED' WHEN issue_kind IS NOT NULL THEN 'REVIEW' ELSE 'AVAILABLE' END";
  List<Object> args=new ArrayList<>();String where="1=1";
  if(usd!=null){if(!Set.of(20,100,200,500).contains(usd))throw new BizException(422,"Invalid denomination");where+=" AND usd_value=?";args.add(usd);}
  if("CURRENT".equals(status))where+=" AND state<>'REVOKED'";
  else if("ISSUES".equals(status))where+=" AND issue_kind IS NOT NULL";
  else if(!"ALL".equals(status)){if(!Set.of("REVOKED","DISABLED","SUCCESS","FAILED","PROCESSING","REVIEW","SOLD","ISSUED","AVAILABLE").contains(status))throw new BizException(422,"Invalid status");where+=" AND ("+state+")=?";args.add(status);}
  switch(source){case "ALL":break;case "ONLINE":where+=" AND sale_order_no IS NOT NULL";break;case "MANUAL":where+=" AND sale_order_no IS NULL AND manually_issued=TRUE";break;case "NONE":where+=" AND sale_order_no IS NULL AND manually_issued=FALSE";break;default:throw new BizException(422,"Invalid source");}
  String q=query==null?"":query.trim();if(q.length()>128)throw new BizException(422,"Search too long");
  if(!q.isEmpty()){String like="%"+q.replace("!","!!").replace("%","!%").replace("_","!_")+"%";where+=" AND (masked LIKE ? ESCAPE '!' OR upstream_masked LIKE ? ESCAPE '!' OR sale_order_no LIKE ? ESCAPE '!' OR platform_hash=? OR upstream_hash=?)";args.addAll(List.of(like,like,like,crypto.fingerprint(q),crypto.fingerprint(q)));}
  var result=page(base,where,args,page,size);for(var item:result.items()){item.remove("platform_hash");item.remove("upstream_hash");
   Object evidence=item.remove("issue_account_enc");
   if(evidence instanceof byte[] bytes)item.put("issue_account",crypto.decrypt(bytes));
   Object encrypted=item.remove("redemption_account_enc");
   Object siteAccount=item.remove("site_redemption_account");
   item.put("redemption_account",encrypted instanceof byte[] value?crypto.decrypt(value):
       item.get("redemption_source")==null?siteAccount:null);
   for(String field:List.of("redemption_ordered_at","redemption_completed_at")){
    if(item.get(field) instanceof java.sql.Timestamp time){
     item.put(field,time.toLocalDateTime().toInstant(java.time.ZoneOffset.UTC).toString());
    }else if(item.get(field) instanceof java.time.LocalDateTime time){
     item.put(field,time.toInstant(java.time.ZoneOffset.UTC).toString());
    }
   }
  }return result;
 }
 public Page inventory(int page,int size){return page("SELECT i.id,i.masked,i.provider,i.created_at,d.usd_value,EXISTS(SELECT 1 FROM platform_cards p WHERE p.inventory_id=i.id AND p.state IN ('ACTIVE','DISABLED')) AS platform_mapped FROM card_inventory i LEFT JOIN inventory_denominations d ON d.inventory_id=i.id WHERE NOT EXISTS(SELECT 1 FROM inventory_archives a WHERE a.inventory_id=i.id)","1=1",List.of(),page,size);}
 private static final String DEFAULT_COPY_TEMPLATE = "官方独享账号自助充值网站 recharge.gptxr.net，卡密：{卡密}";
 private static final String CARD_PLACEHOLDER = "{卡密}";

 public String copyTemplate(){
  return db.queryForList("SELECT template FROM platform_copy_template WHERE id=1",String.class)
      .stream().findFirst().orElse(DEFAULT_COPY_TEMPLATE);
 }

 public String saveCopyTemplate(String template,boolean reset){
  String value=reset?DEFAULT_COPY_TEMPLATE:template;
  if(value==null||value.length()>1000||!value.contains(CARD_PLACEHOLDER)){
   throw new BizException(422,"模板必须包含 "+CARD_PLACEHOLDER+"，且不超过 1000 字符");
  }
  db.update("INSERT INTO platform_copy_template(id,template) VALUES(1,?) ON DUPLICATE KEY UPDATE template=VALUES(template)",value);
  return value;
 }

 public String formatPlatformCopy(long id,String cardCode){
  boolean available=Boolean.TRUE.equals(db.queryForObject(
      "SELECT EXISTS(SELECT 1 FROM platform_cards p JOIN card_inventory i ON i.id=p.inventory_id "+
      "WHERE p.id=? AND p.state='ACTIVE' AND p.manually_issued=FALSE "+
      "AND NOT EXISTS(SELECT 1 FROM upstream_card_issues u WHERE u.inventory_id=i.id) "+
      "AND NOT EXISTS(SELECT 1 FROM shop_orders s WHERE s.platform_card_id=p.id) "+
      "AND NOT EXISTS(SELECT 1 FROM orders o WHERE o.card_hash=i.card_hash))",Boolean.class,id));
  return available?copyTemplate().replace(CARD_PLACEHOLDER,cardCode):cardCode;
 }

 public Map<Integer,Integer> thresholds(){var result=new LinkedHashMap<Integer,Integer>();for(int usd:List.of(20,100,200,500))result.put(usd,20);db.query("SELECT usd_value,minimum_stock FROM stock_alert_thresholds",rs->{result.put(rs.getInt(1),rs.getInt(2));});return result;}
 public void threshold(int usd,int minimum){if(!Set.of(20,100,200,500).contains(usd)||minimum<0||minimum>1000000)throw new BizException(422,"Invalid threshold");db.update("INSERT INTO stock_alert_thresholds(usd_value,minimum_stock) VALUES(?,?) ON DUPLICATE KEY UPDATE minimum_stock=VALUES(minimum_stock)",usd,minimum);}
}
