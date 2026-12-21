package cn.lkx.kami.service;
import cn.lkx.kami.support.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;
@Service
public class RechargeHistory {
 private final JdbcTemplate db;private final CryptoService crypto;
 public RechargeHistory(JdbcTemplate db,CryptoService crypto){this.db=db;this.crypto=crypto;}
 public void created(long orderId,String platformCode,String email){
  Long platformId=db.queryForObject("SELECT id FROM platform_cards WHERE card_hash=?",Long.class,crypto.fingerprint(platformCode.trim()));
  String normalized=normalizeEmail(email);
  db.update("INSERT INTO order_recharge_details(order_id,platform_card_id,email_hash,email_enc) VALUES(?,?,?,?)",orderId,platformId,normalized==null?null:crypto.fingerprint(normalized),normalized==null?null:crypto.encrypt(email.trim()));
 }
 public static String normalizeEmail(String email){if(email==null)return null;String value=email.trim().toLowerCase(Locale.ROOT);return value.contains("@")&&!value.contains("*")?value:null;}
 public void submitted(long orderId){db.update("INSERT INTO order_recharge_details(order_id,submitted_at) VALUES(?,?) ON DUPLICATE KEY UPDATE submitted_at=COALESCE(submitted_at,VALUES(submitted_at))",orderId,now());}
 public void succeeded(long orderId){succeeded(orderId,Instant.now());}
 public void succeeded(long orderId,Instant completedAt){
  db.update("INSERT INTO order_recharge_details(order_id,succeeded_at) VALUES(?,?) ON DUPLICATE KEY UPDATE succeeded_at=COALESCE(succeeded_at,VALUES(succeeded_at))",
      orderId,LocalDateTime.ofInstant(completedAt,ZoneOffset.UTC));
 }
 public Optional<Instant> succeededAt(long orderId){
  return db.query("SELECT succeeded_at FROM order_recharge_details WHERE order_id=? AND succeeded_at IS NOT NULL",
      (rs,n)->rs.getObject(1,LocalDateTime.class).toInstant(ZoneOffset.UTC),orderId).stream().findFirst();
 }
 public Optional<Instant> submittedAt(long orderId){
  return db.query("SELECT submitted_at FROM order_recharge_details WHERE order_id=? AND submitted_at IS NOT NULL",
      (rs,n)->rs.getObject(1,LocalDateTime.class).toInstant(ZoneOffset.UTC),orderId).stream().findFirst();
 }
 private static LocalDateTime now(){return LocalDateTime.ofInstant(Instant.now(),ZoneOffset.UTC);}
 public record Page(List<Map<String,Object>> items,long total,int page,int pageSize){}
 public Page search(int page,int size,String status,Integer usd,String email,String query,String from,String to,String timeField){
  AdminCardQueries.validatePage(page,size);List<Object> args=new ArrayList<>();String where="1=1";
  if(!"ALL".equals(status)){try{cn.lkx.kami.domain.OrderStatus.valueOf(status);}catch(Exception e){throw new BizException(422,"Invalid status");}where+=" AND o.status=?";args.add(status);}
  if(usd!=null){if(!Set.of(20,100,200,500).contains(usd))throw new BizException(422,"Invalid denomination");where+=" AND COALESCE(o.usd_value,d.usd_value)=?";args.add(usd);}
  String account=email==null?"":email.trim().toLowerCase(Locale.ROOT);if(account.length()>254)throw new BizException(422,"Email too long");
  if(!account.isEmpty()){where+=" AND (h.email_hash=? OR LOWER(o.email_masked)=?)";args.add(crypto.fingerprint(account));args.add(account);}
  LocalDate start=date(from),end=date(to);if(start!=null&&end!=null&&end.isBefore(start))throw new BizException(422,"结束日期不能早于开始日期");
  String timeColumn=switch(timeField){case "created"->"o.created_at";case "submitted"->"h.submitted_at";case "succeeded"->"h.succeeded_at";default->throw new BizException(422,"Invalid date field");};
  // All admin dates refer to Beijing time; stored order dates are UTC.
  if(start!=null){where+=" AND "+timeColumn+">=?";args.add(utc(start));}if(end!=null){where+=" AND "+timeColumn+"<?";args.add(utc(end.plusDays(1)));}
  String q=query==null?"":query.trim();if(q.length()>128)throw new BizException(422,"Search too long");
  if(!q.isEmpty()){String like="%"+q.replace("!","!!").replace("%","!%").replace("_","!_")+"%";
   where+=" AND (o.order_no LIKE ? ESCAPE '!' OR p.masked LIKE ? ESCAPE '!' OR p.card_hash=? OR (p.id IS NULL AND EXISTS(SELECT 1 FROM platform_cards old WHERE old.inventory_id=i.id AND (old.masked LIKE ? ESCAPE '!' OR old.card_hash=?))))";
   args.addAll(List.of(like,like,crypto.fingerprint(q),like,crypto.fingerprint(q)));
  }
  String joins=" FROM orders o LEFT JOIN order_recharge_details h ON h.order_id=o.id LEFT JOIN card_inventory i ON i.card_hash=o.card_hash LEFT JOIN inventory_denominations d ON d.inventory_id=i.id LEFT JOIN platform_cards p ON p.id=COALESCE(h.platform_card_id,(SELECT CASE WHEN COUNT(DISTINCT sold.id)=1 THEN MIN(sold.id) ELSE NULL END FROM platform_cards sold JOIN shop_orders sale ON sale.platform_card_id=sold.id WHERE sold.inventory_id=i.id AND sale.state='READY' AND sale.paid_at IS NOT NULL AND sale.paid_at<=o.created_at AND sale.updated_at<=o.created_at AND NOT EXISTS(SELECT 1 FROM platform_card_events revoked WHERE revoked.card_id=sold.id AND revoked.action IN ('REVOKE','VOID_TEST') AND revoked.created_at<=o.created_at) AND (sold.state<>'REVOKED' OR EXISTS(SELECT 1 FROM platform_card_events revoked_after WHERE revoked_after.card_id=sold.id AND revoked_after.action IN ('REVOKE','VOID_TEST') AND revoked_after.created_at>o.created_at)))) ";
  long total=db.queryForObject("SELECT COUNT(*)"+joins+" WHERE "+where,Long.class,args.toArray());int actual=(int)Math.min(page,Math.max(1,(total+size-1)/size));
  var values=new ArrayList<Object>(args);values.add(size);values.add((actual-1)*size);
  String fields="SELECT o.order_no,o.status,COALESCE(o.usd_value,d.usd_value) usd_value,o.email_masked,o.created_at,h.submitted_at,h.succeeded_at,o.updated_at,o.channel,p.id platform_id,p.masked platform_masked,h.platform_card_id recorded_platform_id,(SELECT sale.order_no FROM shop_orders sale WHERE sale.platform_card_id=p.id AND sale.state='READY' AND sale.paid_at<=o.created_at AND sale.updated_at<=o.created_at ORDER BY sale.id LIMIT 1) sale_order_no,h.email_enc,i.masked upstream_masked,(SELECT COUNT(*) FROM platform_cards old WHERE old.inventory_id=i.id) mapping_count,(SELECT old.masked FROM platform_cards old WHERE old.inventory_id=i.id ORDER BY old.id LIMIT 1) historical_platform_masked,(SELECT old.id FROM platform_cards old WHERE old.inventory_id=i.id ORDER BY old.id LIMIT 1) historical_platform_id";
  var items=db.queryForList(fields+joins+" WHERE "+where+" ORDER BY o.created_at DESC,o.id DESC LIMIT ? OFFSET ?",values.toArray());
  for(var item:items){for(String field:List.of("created_at","submitted_at","succeeded_at","updated_at")){Object value=item.get(field);if(value instanceof java.sql.Timestamp timestamp)item.put(field,timestamp.toLocalDateTime().toString());}
   Object encrypted=item.remove("email_enc");if(encrypted instanceof byte[] bytes){try{item.put("account",crypto.decrypt(bytes));}catch(RuntimeException e){item.put("account",item.get("email_masked"));}}else item.put("account",item.get("email_masked"));
   if(item.get("platform_id")!=null)item.put("mapping_note",item.get("recorded_platform_id")!=null?"建单时记录":"历史在线支付发卡记录");
   else if(((Number)item.get("mapping_count")).longValue()==1){item.put("platform_masked",item.get("historical_platform_masked"));item.put("platform_id",item.get("historical_platform_id"));item.put("mapping_note","历史唯一映射");}
   else item.put("mapping_note",((Number)item.get("mapping_count")).longValue()>1?"历史平台卡关联待核对":"历史未关联平台卡");
   item.remove("recorded_platform_id");item.remove("historical_platform_id");item.remove("historical_platform_masked");item.remove("mapping_count");
  }
  return new Page(items,total,actual,size);
 }
 private static LocalDate date(String value){if(value==null||value.isBlank())return null;try{LocalDate date=LocalDate.parse(value);if(date.getYear()<1970||date.getYear()>9998)throw new IllegalArgumentException();return date;}catch(Exception e){throw new BizException(422,"日期格式不正确");}}
 private static LocalDateTime utc(LocalDate date){return date.atStartOfDay(ZoneId.of("Asia/Shanghai")).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();}
}
