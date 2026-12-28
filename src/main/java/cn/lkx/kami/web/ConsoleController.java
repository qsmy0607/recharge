package cn.lkx.kami.web;

import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.service.CardInventory;
import cn.lkx.kami.domain.*;
import cn.lkx.kami.service.OrderService;
import cn.lkx.kami.support.BizException;
import jakarta.servlet.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@RestController
@RequestMapping("/api/console")
public class ConsoleController {
 @org.springframework.beans.factory.annotation.Autowired
 private cn.lkx.kami.support.CryptoService crypto;
 @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.service.PlatformCards platformCards;
 @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.service.InventoryRemoval inventoryRemoval;
 @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.service.PlatformStockOverview stockOverview;
 @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.service.AdminCardQueries cardQueries;
 @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.service.RechargeHistory rechargeHistory;
 private final String username;
 private final String passwordHash;
 private final CardInventory inventory;
 private final OrderRepository orders;
 private final OrderService views;
 private final JdbcTemplate jdbc;
 private long window=0; private int attempts=0;
 public ConsoleController(@org.springframework.beans.factory.annotation.Value("${ADMIN_USERNAME:}") String username,@org.springframework.beans.factory.annotation.Value("${ADMIN_PASSWORD_HASH:}") String passwordHash,CardInventory inventory,OrderRepository orders,OrderService views,JdbcTemplate jdbc){this.username=username;this.passwordHash=passwordHash;this.inventory=inventory;this.orders=orders;this.views=views;this.jdbc=jdbc;}
 public record Login(String username,String password,boolean remember){public Login(String username,String password){this(username,password,false);}}
 public record Import(String cards,String provider,Integer usdValue){public Import(String cards){this(cards,"charles",20);}}
 @org.springframework.beans.factory.annotation.Autowired(required=false)
 private cn.lkx.kami.provider.LiuliClient liuli;

 @PostMapping("/liuli/verify")
 public ApiResp<?> verifyLiuli(HttpServletRequest req,@RequestBody Map<String,String> input){
  authorized(req,true);
  if(liuli==null)throw new BizException(503,"liuli 渠道未启用");
  return ApiResp.ok(liuli.verify(input.get("cardKey")));
 }

 @PostMapping("/login")
 public synchronized ApiResp<Map<String,String>> login(@RequestBody Login body,HttpServletRequest req,HttpServletResponse response){
  long now=System.currentTimeMillis();if(now-window>60000){window=now;attempts=0;}
  if(++attempts>10)throw new BizException(429,"Too many login attempts; wait one minute");
  if(username.isBlank()||passwordHash.isBlank())throw new BizException(503,"Admin account is not configured");
  boolean passwordMatches=cn.lkx.kami.support.AdminPasswords.matches(body.password(),passwordHash);
  boolean usernameMatches=body.username()!=null && MessageDigest.isEqual(username.getBytes(StandardCharsets.UTF_8),body.username().getBytes(StandardCharsets.UTF_8));
  if(!passwordMatches||!usernameMatches)throw new BizException(401,"Invalid username or password");
  if(body.remember())req.setAttribute("consoleRemember",Boolean.TRUE);
  HttpSession old=req.getSession(false);if(old!=null)old.invalidate();
  HttpSession session=req.getSession(true);session.setMaxInactiveInterval(body.remember()?604800:1800);
  String csrf=UUID.randomUUID().toString();session.setAttribute("console",csrf);
  return ApiResp.ok(Map.of("csrf",csrf));
 }
 private String authorized(HttpServletRequest req,boolean write){
  HttpSession s=req.getSession(false);String csrf=s==null?null:(String)s.getAttribute("console");
  if(csrf==null)throw new BizException(401,"Login required");
  if(write&&!csrf.equals(req.getHeader("X-CSRF-Token")))throw new BizException(403,"Invalid CSRF token");
  if(write){req.setAttribute("auditActor",username);req.setAttribute("auditOperation",req.getRequestURI().substring(req.getRequestURI().lastIndexOf('/')+1));req.setAttribute("auditDetails","");}
  return csrf;
 }
 @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.service.SmsBridge smsBridge;
 @GetMapping("/sms-orders") public ApiResp<?> smsOrders(HttpServletRequest req){authorized(req,false);return ApiResp.ok(smsBridge.adminOrders());}
 @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.service.SmsAccounts smsAccounts;
 public record SmsEmail(String email,String hash,String action){}
 public record SmsOrder(String orderId,String action){}
 @GetMapping("/sms-emails") public ApiResp<?> smsEmails(HttpServletRequest req,
     @RequestParam(defaultValue="") String query,@RequestParam(defaultValue="1") int page){
  authorized(req,false);return ApiResp.ok(smsAccounts.emails(query,page));
 }
 @PostMapping("/sms-emails") public ApiResp<?> smsEmail(HttpServletRequest req,@RequestBody SmsEmail body){
  authorized(req,true);
  if("CREATE".equals(body.action()))smsAccounts.add(smsBridge.normalize(body.email()));
  else smsAccounts.change(body.hash(),body.action());
  req.setAttribute("auditDetails","action="+body.action()+"; emailHash="+
      ("CREATE".equals(body.action())?smsBridge.hash(smsBridge.normalize(body.email())):body.hash()));
  return ApiResp.ok(Map.of("saved",true));
 }
 @PostMapping("/sms-order") public ApiResp<?> smsOrder(HttpServletRequest req,@RequestBody SmsOrder body){
  authorized(req,true);req.setAttribute("auditDetails","orderId="+body.orderId()+"; action="+body.action());
  return ApiResp.ok(smsBridge.adminAction(body.orderId(),body.action()));
 }
 public record ContactUpload(String image){}
 @PostMapping("/contact-qr")
 public ApiResp<?> saveContactQr(HttpServletRequest req,@RequestBody ContactUpload upload){
  authorized(req,true);
  byte[] png=ContactQrController.normalize(upload.image());
  jdbc.update("INSERT INTO contact_qr(id,image_png) VALUES(1,?) ON DUPLICATE KEY UPDATE image_png=?",png,png);
  return ApiResp.ok(true);
 }
 @PostMapping("/contact-qr-reset")
 public ApiResp<?> resetContactQr(HttpServletRequest req){
  authorized(req,true);
  jdbc.update("DELETE FROM contact_qr WHERE id=1");
  return ApiResp.ok(true);
 }
 @GetMapping("/session") public ApiResp<Map<String,String>> session(HttpServletRequest req){return ApiResp.ok(Map.of("csrf",authorized(req,false)));}
 @PostMapping("/logout") public ApiResp<Map<String,Boolean>> logout(HttpServletRequest req){authorized(req,true);req.getSession(false).invalidate();return ApiResp.ok(Map.of("loggedOut",true));}
 @GetMapping("/stats") public ApiResp<Map<String,Long>> stats(HttpServletRequest req){authorized(req,false);Map<String,Long> data=new LinkedHashMap<>();for(OrderStatus s:OrderStatus.values())data.put(s.name(),orders.countByStatus(s));return ApiResp.ok(data);}
 @GetMapping("/platform-cards-page") public ApiResp<?> platformPage(HttpServletRequest req,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int pageSize,@RequestParam(required=false) Integer usdValue,@RequestParam(defaultValue="CURRENT") String status,@RequestParam(defaultValue="ALL") String source,@RequestParam(defaultValue="") String query){authorized(req,false);return ApiResp.ok(cardQueries.platform(page,pageSize,usdValue,status,source,query));}
 @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.service.UpstreamInventory upstreamInventory;
 @PostMapping("/upstream/list")
 public ApiResp<?> upstreamList(HttpServletRequest req,@RequestBody cn.lkx.kami.service.UpstreamInventory.Filter filter){
  authorized(req,true);
  req.removeAttribute("auditOperation"); // Read-only POST keeps card searches out of URL logs.
  return ApiResp.ok(upstreamInventory.list(filter));
 }
 @GetMapping("/upstream/{id}")
 public ApiResp<?> upstreamDetail(HttpServletRequest req,@PathVariable long id){
  authorized(req,false);
  return ApiResp.ok(upstreamInventory.detail(id));
 }
 @PostMapping("/upstream/{id}/check")
 public ApiResp<?> upstreamCheck(HttpServletRequest req,@PathVariable long id){
  authorized(req,true);
  req.setAttribute("auditOperation","STOCK_CHECK");
  req.setAttribute("auditDetails","inventoryId="+id);
  return ApiResp.ok(Map.of("message",upstreamInventory.check(id)));
 }
 @GetMapping("/inventory-page") public ApiResp<?> inventoryPage(HttpServletRequest req,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="50") int pageSize){authorized(req,false);return ApiResp.ok(cardQueries.inventory(page,pageSize));}
 @GetMapping("/stock-thresholds") public ApiResp<?> thresholds(HttpServletRequest req){authorized(req,false);return ApiResp.ok(cardQueries.thresholds());}
 public record StockThreshold(int usdValue,int minimum){}
 @PostMapping("/stock-thresholds") public ApiResp<?> threshold(HttpServletRequest req,@RequestBody StockThreshold body){authorized(req,true);cardQueries.threshold(body.usdValue(),body.minimum());req.setAttribute("auditDetails","usdValue="+body.usdValue()+"; minimum="+body.minimum());return ApiResp.ok(Map.of("saved",true));}
 @GetMapping("/platform-stock") public ApiResp<?> platformStock(HttpServletRequest req){authorized(req,false);return ApiResp.ok(stockOverview.summary());}
 @GetMapping("/recharge-history") public ApiResp<?> rechargeHistory(HttpServletRequest req,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int pageSize,@RequestParam(defaultValue="ALL") String status,@RequestParam(required=false) Integer usdValue,@RequestParam(defaultValue="") String email,@RequestParam(defaultValue="") String query,@RequestParam(defaultValue="") String from,@RequestParam(defaultValue="") String to,@RequestParam(defaultValue="created") String timeField){authorized(req,false);return ApiResp.ok(rechargeHistory.search(page,pageSize,status,usdValue,email,query,from,to,timeField));}
 @GetMapping("/orders") public ApiResp<?> orders(HttpServletRequest req,@RequestParam(defaultValue="SUCCESS") String status,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="50") int pageSize){authorized(req,false);cn.lkx.kami.service.AdminCardQueries.validatePage(page,pageSize);OrderStatus s;try{s=OrderStatus.valueOf(status);}catch(Exception e){throw new BizException(422,"Invalid status");}long total=orders.countByStatus(s);int actual=(int)Math.min(page,Math.max(1,(total+pageSize-1)/pageSize));var items=orders.listByStatusPage(s,pageSize,(actual-1)*pageSize).stream().map(order->{
   OrderView view=views.toView(order);
   Map<String,Object> row=new LinkedHashMap<>();
   row.put("orderNo",view.orderNo());row.put("status",view.status());row.put("statusText",view.statusText());
   row.put("productName",view.productName());row.put("usdValue",view.usdValue());row.put("emailMasked",view.emailMasked());row.put("updatedAt",view.updatedAt());
   String masked="****";
   try {String card=crypto.decrypt(order.getCardEnc());if(card!=null&&card.length()>8)masked=card.substring(0,4)+"****"+card.substring(card.length()-4);}catch(RuntimeException unavailable){/* Never fall back to exposing encrypted or raw data. */}
   row.put("cardMasked",masked);return row;
  }).toList();return ApiResp.ok(Map.of("items",items,"total",total,"page",actual,"pageSize",pageSize));}
 @GetMapping("/inventory") public ApiResp<?> inventory(HttpServletRequest req){authorized(req,false);return ApiResp.ok(jdbc.queryForList("SELECT i.id,i.masked,i.provider,i.created_at,d.usd_value,EXISTS(SELECT 1 FROM platform_cards p WHERE p.inventory_id=i.id AND p.state IN ('ACTIVE','DISABLED')) AS platform_mapped FROM card_inventory i LEFT JOIN inventory_denominations d ON d.inventory_id=i.id WHERE NOT EXISTS (SELECT 1 FROM inventory_archives a WHERE a.inventory_id=i.id) ORDER BY i.id DESC LIMIT 200"));}
 @PostMapping("/inventory") public ApiResp<?> add(HttpServletRequest req,@RequestBody Import body){authorized(req,true);req.setAttribute("auditDetails","provider="+body.provider()+"; usdValue="+body.usdValue()+"; count="+(body.cards()==null?0:body.cards().lines().filter(v->!v.isBlank()).count()));int value=body.usdValue()==null?20:body.usdValue();if(!Set.of(20,100,200,500).contains(value))throw new BizException(422,"Invalid denomination");
 var result=inventory.add(body.provider()==null||body.provider().isBlank()?"charles":CardInventory.provider(body.provider()),body.cards());
 for(String raw:body.cards().split("\\R")){if(raw.isBlank())continue;String hash=crypto.fingerprint(CardInventory.card(raw));jdbc.update("INSERT IGNORE INTO inventory_denominations(inventory_id,usd_value) SELECT id,? FROM card_inventory WHERE card_hash=?",value,hash);}
 for(String raw:body.cards().split("\\R")){if(raw.isBlank())continue;String hash=crypto.fingerprint(CardInventory.card(raw));var ids=jdbc.queryForList("SELECT i.id FROM card_inventory i JOIN inventory_archives a ON a.inventory_id=i.id WHERE i.card_hash=? AND NOT EXISTS(SELECT 1 FROM upstream_card_issues u WHERE u.inventory_id=i.id)",Long.class,hash);for(Long id:ids){jdbc.update("UPDATE inventory_denominations SET usd_value=? WHERE inventory_id=?",value,id);jdbc.update("UPDATE card_inventory_meta SET deleted=FALSE,updated_at=CURRENT_TIMESTAMP WHERE inventory_id=?",id);jdbc.update("DELETE FROM inventory_archives WHERE inventory_id=?",id);}}
 int generated=0,skipped=0;
 var failed=new ArrayList<Map<String,Object>>();var processed=new LinkedHashSet<Long>();
 for(String raw:body.cards().split("\\R")){
  if(raw.isBlank())continue;
  var ids=jdbc.queryForList("SELECT id FROM card_inventory WHERE card_hash=?",Long.class,crypto.fingerprint(CardInventory.card(raw)));
  for(Long id:ids){
   if(!processed.add(id))continue;
   try{if(platformCards.autoIssue(id,username))generated++;else skipped++;}
   catch(BizException e){
    String reason=switch(Objects.toString(e.getMessage(),"")){
     case "上游套餐对应 100 美元，请核对库存面额","EasySub 渠道未启用","EasySub 未确认卡密可用，请核对卡密状态","liuli 渠道未启用","liuli 未确认卡密可用，请核对卡密状态","上游卡已有订单","上游卡已使用","Charles 渠道未启用","该渠道暂不支持生成平台卡",
          "Kami 卡密查询达到频率限制，请稍后重试","Kami 未确认卡密可用，请核对上游卡状态",
          "Charles 未确认卡密可用，请核对上游卡状态","有历史充值记录，需人工核验" -> e.getMessage();
     default -> "请核对上游卡状态后重试";
    };
    failed.add(Map.of("inventoryId",id,"message","未生成平台卡。"+reason));
   }
   catch(cn.lkx.kami.client.KamiException e){
    String reason=switch(e.getStatus()){
     case 403 -> "Kami 拒绝访问，请核对出口 IP 和卡密归属";
     case 422 -> "Kami 未通过校验，请核对买家密钥和卡密";
     case 429 -> "Kami 查询限流，稍后自动重试";
     case 503 -> "请检查 Kami 密钥配置和服务状态";
     default -> "Kami 查询暂不可用，稍后自动重试";
    };
    failed.add(Map.of("inventoryId",id,"message",reason));
   }
   catch(RuntimeException e){failed.add(Map.of("inventoryId",id,"message","上游卡已入库，校验或生成平台卡未完成，请稍后重试"));}
  }
 }
 var response=new LinkedHashMap<String,Object>(result);
 response.put("generated",generated);response.put("skipped",skipped);response.put("failed",failed.size());response.put("failures",failed);
 req.setAttribute("auditDetails",req.getAttribute("auditDetails")+"; generated="+generated+"; skipped="+skipped+"; failed="+failed.size());
 return ApiResp.ok(response);}
 public record Reveal(String kind,String id){}
 @org.springframework.transaction.annotation.Transactional
 @PostMapping("/card-copy") public ApiResp<?> copyCard(HttpServletRequest req,@RequestBody Reveal body){
  authorized(req,true);req.setAttribute("auditDetails","kind="+body.kind()+"; recordId="+body.id());
  String sql;
  Object id;
  if("order".equals(body.kind())){sql="SELECT card_enc FROM orders WHERE order_no=?";id=body.id();}
  else if("inventory".equals(body.kind())){sql="SELECT card_enc FROM card_inventory WHERE id=?";try{id=Long.parseLong(body.id());}catch(Exception invalid){throw new BizException(422,"Invalid inventory id");}}
  else throw new BizException(422,"Invalid record type");
  var rows=jdbc.query(sql,(rs,n)->rs.getBytes(1),id);
  if(rows.size()!=1)throw new BizException(404,"Card not found");
  String code=crypto.decrypt(rows.get(0));
  if("inventory".equals(body.kind())){
   // Inventory copies are audited without reserving the card.
   jdbc.update("INSERT INTO admin_operation_logs(actor,operation,details) VALUES(?,'card-copy',?)",
       username,"SUCCESS; kind=inventory; recordId="+id);
   req.removeAttribute("auditOperation");
  }
  return ApiResp.ok(Map.of("cardCode",code));
 }
 @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.service.ChannelOrderService channelOrders;
 public record Exchange(long id,long inventoryId,long spareId,String issue,boolean confirmed){}
 @PostMapping("/exchange-card") public ApiResp<?> exchangeCard(HttpServletRequest req,@RequestBody Exchange body){
  authorized(req,true);
  req.setAttribute("auditDetails","platform="+body.id()+" inventory="+body.inventoryId());
  if(body.id()<=0 || body.inventoryId()<=0 || body.spareId()<0 || (body.spareId()>0)!=body.confirmed())
   throw new BizException(422,"请重新预览并确认换卡");
  var result=platformCards.exchange(body.id(),body.inventoryId(),body.spareId(),body.issue(),username,
    c->channelOrders.verifyRawCard(c.provider(),c.upstreamCode()));
  req.removeAttribute("auditOperation");
  return ApiResp.ok(result);
 }
 public record PlatformAction(long id,String action,String reason,String revokeType){public PlatformAction(long id,String action,String reason){this(id,action,reason,null);}}
 @GetMapping("/platform-cards") public ApiResp<?> platformList(HttpServletRequest req,@RequestParam(defaultValue="false") boolean includeRevoked){authorized(req,false);return ApiResp.ok(platformCards.list(includeRevoked));}
 @PostMapping("/platform-cards") public ApiResp<?> platformAction(HttpServletRequest req,@RequestBody PlatformAction body){authorized(req,true);req.setAttribute("auditOperation",body.action());req.setAttribute("auditDetails","recordId="+body.id()+"; revokeType="+String.valueOf(body.revokeType()));String value;
  if("REVOKE".equals(body.action()))value=platformCards.revoke(body.id(),username,body.reason(),body.revokeType());
  else if("VOID_TEST".equals(body.action()))value=platformCards.voidTestPurchase(body.id(),username);
  else if("ISSUE".equals(body.action()))value=platformCards.issue(body.id(),username,body.reason());
  else if("COPY".equals(body.action())||"COPY_FOR_SALE".equals(body.action())){
   req.setAttribute("auditOperation","COPY");
   if("COPY_FOR_SALE".equals(body.action()) && !jdbc.queryForList(
      "SELECT p.id FROM platform_cards p JOIN upstream_card_issues u ON u.inventory_id=p.inventory_id WHERE p.id=?",body.id()).isEmpty())
    throw new BizException(409,"上游卡异常，暂停发放");
   value=platformCards.copyForAdmin(body.id(),username);
   req.removeAttribute("auditOperation");
   if("COPY_FOR_SALE".equals(body.action()))value=cardQueries.formatPlatformCopy(body.id(),value);
  }
  else value=platformCards.change(body.id(),body.action(),username,body.reason());
  return ApiResp.ok(Map.of("result",value));
 }
 public record CopyTemplate(String template,boolean reset){}
 @GetMapping("/platform-copy-template") public ApiResp<?> copyTemplate(HttpServletRequest req){
  authorized(req,false);
  return ApiResp.ok(Map.of("template",cardQueries.copyTemplate()));
 }
 @PostMapping("/platform-copy-template") public ApiResp<?> copyTemplate(HttpServletRequest req,@RequestBody CopyTemplate body){
  authorized(req,true);
  return ApiResp.ok(Map.of("template",cardQueries.saveCopyTemplate(body.template(),body.reset())));
 }

 public record ChannelNote(String provider,String note){}
 @GetMapping("/channels") public ApiResp<?> channels(HttpServletRequest req){authorized(req,false);return ApiResp.ok(channelNotes(jdbc));}

 static List<ChannelNote> channelNotes(JdbcTemplate db){
  var notes=new TreeMap<String,String>();
  for(var channel:cn.lkx.kami.provider.Channel.values())notes.put(channel.name().toLowerCase(Locale.ROOT),"");
  db.query("SELECT provider,note FROM admin_channel_notes",rs->{
   notes.put(rs.getString("provider").toLowerCase(Locale.ROOT),Objects.toString(rs.getString("note"),""));
  });
  return notes.entrySet().stream().map(row->new ChannelNote(row.getKey(),row.getValue())).toList();
 }

 static void saveChannelNote(JdbcTemplate db,String provider,String note){
  db.update("INSERT INTO admin_channel_notes(provider,note,updated_at) VALUES(?,?,CURRENT_TIMESTAMP) ON DUPLICATE KEY UPDATE note=?,updated_at=CURRENT_TIMESTAMP",provider,note,note);
 }
 @PostMapping("/channels") public ApiResp<?> channelNote(HttpServletRequest req,@RequestBody ChannelNote body){authorized(req,true);String provider=CardInventory.provider(body.provider());String note=body.note()==null?"":body.note().trim();if(note.length()>200)throw new BizException(422,"Note too long");saveChannelNote(jdbc,provider,note);return ApiResp.ok(Map.of("saved",true));}
 public record Denomination(long id,int value){}
 @PostMapping("/inventory-denomination") public ApiResp<?> denomination(HttpServletRequest req,@RequestBody Denomination body){authorized(req,true);if(!Set.of(20,100,200,500).contains(body.value()))throw new BizException(422,"Invalid denomination");
 if(!jdbc.queryForList("SELECT id FROM platform_cards WHERE inventory_id=?",body.id()).isEmpty())throw new BizException(409,"Existing mapping prevents type changes");
 if(jdbc.queryForList("SELECT id FROM card_inventory WHERE id=?",body.id()).isEmpty())throw new BizException(404,"Inventory not found");
 jdbc.update("INSERT INTO inventory_denominations(inventory_id,usd_value) VALUES(?,?) ON DUPLICATE KEY UPDATE usd_value=VALUES(usd_value)",body.id(),body.value());return ApiResp.ok(Map.of("saved",true));}
 public record RemoveInventory(List<Long> ids,String reason){}
 @PostMapping("/inventory-delete") public ApiResp<?> deleteInventory(HttpServletRequest req,@RequestBody RemoveInventory body){authorized(req,true);req.setAttribute("auditDetails","inventoryIds="+String.valueOf(body.ids()).substring(0,Math.min(450,String.valueOf(body.ids()).length())));return ApiResp.ok(Map.of("deleted",inventoryRemoval.remove(body.ids(),username,body.reason())));}
 @GetMapping("/operation-logs") public ApiResp<?> operationLogs(HttpServletRequest req,@RequestParam(defaultValue="1") int page){authorized(req,false);int offset=(Math.max(1,Math.min(page,100000))-1)*100;return ApiResp.ok(Map.of("items",jdbc.queryForList("SELECT id,actor,operation,details,created_at FROM admin_operation_logs ORDER BY id DESC LIMIT 100 OFFSET ?",offset),"total",jdbc.queryForObject("SELECT COUNT(*) FROM admin_operation_logs",Long.class)));}
 public record BatchIssue(List<Long> ids){}
 @PostMapping("/platform-cards-batch") public ApiResp<?> batchIssue(HttpServletRequest req,@RequestBody BatchIssue body){
  authorized(req,true);
  if(body.ids()==null||body.ids().isEmpty()||body.ids().size()>50||body.ids().stream().anyMatch(Objects::isNull))throw new BizException(422,"Select 1-50 inventory cards");
  var ids=new LinkedHashSet<Long>(body.ids());req.setAttribute("auditOperation","BATCH_ISSUE");req.setAttribute("auditDetails","inventoryIds="+ids);
  List<Map<String,Object>> results=new ArrayList<>();int added=0;
  for(Long id:ids){try{platformCards.issue(id,username,"Admin batch issue");results.add(Map.of("inventoryId",id,"success",true,"message","Generated"));added++;}
   catch(BizException e){results.add(Map.of("inventoryId",id,"success",false,"message",e.getMessage()));}
   catch(RuntimeException e){results.add(Map.of("inventoryId",id,"success",false,"message","Verification or generation failed; check mapping before retry"));}
  }
  return ApiResp.ok(Map.of("generated",added,"failed",ids.size()-added,"items",results));
 }
}
