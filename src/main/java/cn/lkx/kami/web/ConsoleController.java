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
 @GetMapping("/session") public ApiResp<Map<String,String>> session(HttpServletRequest req){return ApiResp.ok(Map.of("csrf",authorized(req,false)));}
 @PostMapping("/logout") public ApiResp<Map<String,Boolean>> logout(HttpServletRequest req){authorized(req,true);req.getSession(false).invalidate();return ApiResp.ok(Map.of("loggedOut",true));}
 @GetMapping("/stats") public ApiResp<Map<String,Long>> stats(HttpServletRequest req){authorized(req,false);Map<String,Long> data=new LinkedHashMap<>();for(OrderStatus s:OrderStatus.values())data.put(s.name(),orders.countByStatus(s));return ApiResp.ok(data);}
 @GetMapping("/orders") public ApiResp<?> orders(HttpServletRequest req,@RequestParam(defaultValue="SUCCESS") String status){authorized(req,false);OrderStatus s;try{s=OrderStatus.valueOf(status);}catch(Exception e){throw new BizException(422,"Invalid status");}return ApiResp.ok(orders.listByStatus(s,100).stream().map(order->{
   OrderView view=views.toView(order);
   Map<String,Object> row=new LinkedHashMap<>();
   row.put("orderNo",view.orderNo());row.put("status",view.status());row.put("statusText",view.statusText());
   row.put("productName",view.productName());row.put("emailMasked",view.emailMasked());row.put("updatedAt",view.updatedAt());
   String masked="****";
   try {String card=crypto.decrypt(order.getCardEnc());if(card!=null&&card.length()>8)masked=card.substring(0,4)+"****"+card.substring(card.length()-4);}catch(RuntimeException unavailable){/* Never fall back to exposing encrypted or raw data. */}
   row.put("cardMasked",masked);return row;
  }).toList());}
 @GetMapping("/inventory") public ApiResp<?> inventory(HttpServletRequest req){authorized(req,false);return ApiResp.ok(jdbc.queryForList("SELECT i.id,i.masked,i.provider,i.created_at,EXISTS(SELECT 1 FROM platform_cards p WHERE p.inventory_id=i.id AND p.state IN ('ACTIVE','DISABLED')) AS platform_mapped FROM card_inventory i WHERE NOT EXISTS (SELECT 1 FROM inventory_archives a WHERE a.inventory_id=i.id) ORDER BY i.id DESC LIMIT 200"));}
 @PostMapping("/inventory") public ApiResp<?> add(HttpServletRequest req,@RequestBody Import body){authorized(req,true);req.setAttribute("auditDetails","provider="+body.provider()+"; usdValue="+body.usdValue()+"; count="+(body.cards()==null?0:body.cards().lines().filter(v->!v.isBlank()).count()));int value=body.usdValue()==null?20:body.usdValue();if(!Set.of(20,100,200,500).contains(value))throw new BizException(422,"Invalid denomination");
 var result=inventory.add(body.provider()==null||body.provider().isBlank()?"charles":CardInventory.provider(body.provider()),body.cards());
 for(String raw:body.cards().split("\\R")){if(raw.isBlank())continue;String hash=crypto.fingerprint(CardInventory.card(raw));jdbc.update("INSERT IGNORE INTO inventory_denominations(inventory_id,usd_value) SELECT id,? FROM card_inventory WHERE card_hash=?",value,hash);}
 for(String raw:body.cards().split("\\R")){if(raw.isBlank())continue;String hash=crypto.fingerprint(CardInventory.card(raw));var ids=jdbc.queryForList("SELECT i.id FROM card_inventory i JOIN inventory_archives a ON a.inventory_id=i.id WHERE i.card_hash=?",Long.class,hash);for(Long id:ids){jdbc.update("UPDATE inventory_denominations SET usd_value=? WHERE inventory_id=?",value,id);jdbc.update("UPDATE card_inventory_meta SET deleted=FALSE,updated_at=CURRENT_TIMESTAMP WHERE inventory_id=?",id);jdbc.update("DELETE FROM inventory_archives WHERE inventory_id=?",id);}}
 return ApiResp.ok(result);}
 public record Reveal(String kind,String id){}
 @PostMapping("/card-copy") public ApiResp<?> copyCard(HttpServletRequest req,@RequestBody Reveal body){
  authorized(req,true);req.setAttribute("auditDetails","kind="+body.kind()+"; recordId="+body.id());
  String sql;
  Object id;
  if("order".equals(body.kind())){sql="SELECT card_enc FROM orders WHERE order_no=?";id=body.id();}
  else if("inventory".equals(body.kind())){sql="SELECT card_enc FROM card_inventory WHERE id=?";try{id=Long.parseLong(body.id());}catch(Exception invalid){throw new BizException(422,"Invalid inventory id");}}
  else throw new BizException(422,"Invalid record type");
  var rows=jdbc.query(sql,(rs,n)->rs.getBytes(1),id);
  if(rows.size()!=1)throw new BizException(404,"Card not found");
  return ApiResp.ok(Map.of("cardCode",crypto.decrypt(rows.get(0))));
 }
 public record PlatformAction(long id,String action,String reason){}
 @GetMapping("/platform-cards") public ApiResp<?> platformList(HttpServletRequest req,@RequestParam(defaultValue="false") boolean includeRevoked){authorized(req,false);return ApiResp.ok(platformCards.list(includeRevoked));}
 @PostMapping("/platform-cards") public ApiResp<?> platformAction(HttpServletRequest req,@RequestBody PlatformAction body){authorized(req,true);req.setAttribute("auditOperation",body.action());req.setAttribute("auditDetails","recordId="+body.id());String value;
  if("VOID_TEST".equals(body.action()))value=platformCards.voidTestPurchase(body.id(),username);
  else if("ISSUE".equals(body.action()))value=platformCards.issue(body.id(),username,body.reason());
  else if("COPY".equals(body.action()))value=platformCards.copy(body.id());
  else value=platformCards.change(body.id(),body.action(),username,body.reason());
  return ApiResp.ok(Map.of("result",value));
 }
 public record ChannelNote(String provider,String note){}
 @GetMapping("/channels") public ApiResp<?> channels(HttpServletRequest req){authorized(req,false);return ApiResp.ok(jdbc.queryForList("SELECT provider,note FROM admin_channel_notes ORDER BY provider"));}
 @PostMapping("/channels") public ApiResp<?> channelNote(HttpServletRequest req,@RequestBody ChannelNote body){authorized(req,true);String provider=CardInventory.provider(body.provider());String note=body.note()==null?"":body.note().trim();if(note.length()>200)throw new BizException(422,"Note too long");jdbc.update("UPDATE admin_channel_notes SET note=?,updated_at=CURRENT_TIMESTAMP WHERE provider=?",note,provider);return ApiResp.ok(Map.of("saved",true));}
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
