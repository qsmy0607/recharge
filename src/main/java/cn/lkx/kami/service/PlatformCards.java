package cn.lkx.kami.service;
import cn.lkx.kami.support.*;
import cn.lkx.kami.provider.CharlesClient;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.util.*;
import java.util.function.Function;
import java.util.function.BiFunction;
import cn.lkx.kami.client.KamiClient;
@Service
public class PlatformCards {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private cn.lkx.kami.provider.EasySubClient easySub;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private cn.lkx.kami.provider.LiuliClient liuli;
 private static final java.security.SecureRandom CARD_RANDOM=new java.security.SecureRandom();
 private static final String CARD_ALPHABET="ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
 private final JdbcTemplate db;private final CryptoService crypto;private final TransactionTemplate tx;
 @org.springframework.beans.factory.annotation.Autowired(required=false) private CharlesClient charles;
 @org.springframework.beans.factory.annotation.Autowired private KamiClient kami;
 @org.springframework.beans.factory.annotation.Autowired private RateLimitRegistry limits;
 public PlatformCards(JdbcTemplate db,CryptoService crypto,PlatformTransactionManager manager){this.db=db;this.crypto=crypto;this.tx=new TransactionTemplate(manager);}
 private Map<String,Object> row(String sql,Object...args){var rows=db.queryForList(sql,args);if(rows.size()!=1)throw new BizException(404,"Card not found");return rows.get(0);}
 public <T>T use(String code,Function<String,T> action){return useMapped(code,(provider,raw)->action.apply(raw));}
 public record MappedCard(String provider, String upstreamCode, Integer usdValue) {}

 public <T>T useMapped(String code, BiFunction<String,String,T> action) {
  return withMappedCard(code, card -> action.apply(card.provider(), card.upstreamCode()));
 }

 public boolean canRedeem(String code) {
  String normalized;
  try {
   normalized = CardInventory.card(code);
  } catch (BizException invalidFormat) {
   return false;
  }
  var hashes = db.queryForList(
      "SELECT i.card_hash FROM platform_cards p JOIN card_inventory i ON i.id=p.inventory_id "
          + "WHERE p.card_hash=? AND p.state='ACTIVE'",
      String.class, crypto.fingerprint(normalized));
  if (hashes.isEmpty()) return false;
  String stockHash = hashes.get(0);
  try {
   CardInventory.assertHashAllowed(db, stockHash);
  } catch (BizException unavailable) {
   return false;
  }
  return db.queryForList("SELECT id FROM orders WHERE card_hash=? AND status IN ('SUCCESS','PENDING_SUBMIT','SUBMIT_UNKNOWN','SUBMITTED','PROCESSING','AWAITING_CONFIRMATION','MANUAL_REVIEW')", Long.class, stockHash).isEmpty();
 }

 public boolean isKnownPlatformCard(String code) {
  String normalized;
  try {
   normalized=CardInventory.card(code);
  } catch (BizException invalidFormat) {
   return false;
  }
  return !db.queryForList(
      "SELECT id FROM platform_cards WHERE card_hash=?",
      Long.class,crypto.fingerprint(normalized)).isEmpty();
 }

 private Integer denomination(Object inventoryId) {
  return db.query("SELECT usd_value FROM inventory_denominations WHERE inventory_id=?",
      (rs,n) -> rs.getInt(1), inventoryId).stream().findFirst().orElse(null);
 }

 public Integer denominationForOrder(String cardHash) {
  return db.query("SELECT d.usd_value FROM card_inventory i JOIN inventory_denominations d ON d.inventory_id=i.id WHERE i.card_hash=?",
      (rs,n) -> rs.getInt(1), cardHash).stream().findFirst().orElse(null);
 }

 public <T>T withMappedCard(String code,Function<MappedCard,T> action){
  return mapped(code,null,action);
 }

 public <T>T forRedemption(String code,Function<MappedCard,cn.lkx.kami.provider.ChannelCard> verify,
                            Function<MappedCard,T> action){
  return mapped(code,Objects.requireNonNull(verify),action);
 }

 private <T>T mapped(String code,Function<MappedCard,cn.lkx.kami.provider.ChannelCard> verify,
                      Function<MappedCard,T> action){
  var transaction=tx;
  if(verify!=null){
   transaction=new TransactionTemplate(tx.getTransactionManager());
   transaction.setIsolationLevel(TransactionTemplate.ISOLATION_READ_COMMITTED);
  }
  return transaction.execute(status->{
  var card=row("SELECT * FROM platform_cards WHERE card_hash=? FOR UPDATE",crypto.fingerprint(CardInventory.card(code)));
  if("REDEEMED".equals(card.get("state"))){
   if(verify!=null && !db.queryForList("SELECT source FROM platform_redemptions WHERE platform_card_id=? AND source IN ('UPSTREAM','UNKNOWN')",card.get("id")).isEmpty())
    throw new BizException(409,"上游卡已有使用记录，如未到账请联系客服核实");
   throw new BizException(409,"平台卡已兑换");
  }
  if(!"ACTIVE".equals(card.get("state")))throw new BizException(409,"Platform card disabled or revoked");
  var stock=row("SELECT * FROM card_inventory WHERE id=? FOR UPDATE",card.get("inventory_id"));
  requireHealthy(stock.get("id"));
  CardInventory.assertHashAllowed(db,(String)stock.get("card_hash"));
  var original=new MappedCard((String)stock.get("provider"),crypto.decrypt((byte[])stock.get("card_enc")),denomination(stock.get("id")));
  if(verify!=null && original.usdValue()!=null){
   original=new RedemptionFifo(db,crypto).select(card,stock,original,verify);
  }
  return action.apply(original);
 });}
 public List<Map<String,Object>> list(){return list(false);}
 public List<Map<String,Object>> list(boolean includeRevoked){return db.queryForList("SELECT p.id,p.inventory_id,p.masked,p.state,CASE WHEN p.manually_issued=TRUE OR (NOT EXISTS(SELECT 1 FROM shop_orders sale WHERE sale.platform_card_id=p.id) AND (SELECT redeemed.status FROM orders redeemed WHERE redeemed.card_hash=i.card_hash ORDER BY redeemed.id DESC LIMIT 1)='SUCCESS') THEN TRUE ELSE FALSE END AS manually_issued,p.previous_id,p.created_at,i.masked upstream_masked,d.usd_value,r.status AS redemption_status,(SELECT o.order_no FROM shop_orders o WHERE o.platform_card_id=p.id ORDER BY o.id LIMIT 1) AS sale_order_no FROM platform_cards p JOIN card_inventory i ON i.id=p.inventory_id LEFT JOIN inventory_denominations d ON d.inventory_id=i.id LEFT JOIN orders r ON r.card_hash=i.card_hash "+(includeRevoked?"":"WHERE p.state<>'REVOKED' ")+"ORDER BY p.id DESC LIMIT 300");}
 public String copyForAdmin(long id,String actor){
  return tx.execute(status->{
   var locked=row("SELECT state,card_enc FROM platform_cards WHERE id=? FOR UPDATE",id);
   if("REVOKED".equals(locked.get("state")))throw new BizException(409,"已注销，请刷新列表");
   db.update("INSERT INTO admin_operation_logs(actor,operation,details) VALUES(?,'COPY',?)",
       actor,"SUCCESS; recordId="+id+"; revokeType=null");
   return crypto.decrypt((byte[])locked.get("card_enc"));
  });
 }
 public String copy(long id){return crypto.decrypt((byte[])row("SELECT card_enc FROM platform_cards WHERE id=?",id).get("card_enc"));}
 public String issue(long inventoryId,String actor,String reason){if(reason==null||reason.isBlank()||reason.length()>255)throw new BizException(422,"Reason required (max 255)");return tx.execute(status->{
  var stock=row("SELECT * FROM card_inventory WHERE id=? FOR UPDATE",inventoryId);
  if(!db.queryForList("SELECT id FROM platform_cards WHERE active_inventory_id=?",inventoryId).isEmpty())throw new BizException(409,"Existing active mapping");
  assertUnused(stock);
  return insert(inventoryId,null,actor,reason);
 });}
 public boolean autoIssue(long inventoryId,String actor){return tx.execute(status->{
  var stock=row("SELECT * FROM card_inventory WHERE id=? FOR UPDATE",inventoryId);
  // Never replace existing cards, including disabled or revoked mappings, on re-import.
  if(!db.queryForList("SELECT id FROM platform_cards WHERE inventory_id=?",inventoryId).isEmpty())return false;
  if(!db.queryForList("SELECT inventory_id FROM inventory_archives WHERE inventory_id=?",inventoryId).isEmpty())return false;
  assertUnused(stock);
  insert(inventoryId,null,actor,"system".equals(actor)?"自动补发平台卡":"导入时自动生成平台卡");
  return true;
 });}
 private void requireHealthy(Object inventoryId){
  if(!db.queryForList("SELECT inventory_id FROM upstream_card_issues WHERE inventory_id=?",inventoryId).isEmpty())
   throw new BizException(409,"上游卡异常，请联系管理员核实");
 }
 private void assertUnused(Map<String,Object> stock){
  requireHealthy(stock.get("id"));
  if(!db.queryForList("SELECT id FROM orders WHERE card_hash=?",stock.get("card_hash")).isEmpty())throw new BizException(409,"有历史充值记录，需人工核验");
  assertUpstreamUnused(stock);
 }
 private void assertUpstreamUnused(Map<String,Object> stock){
  CardInventory.assertHashAllowed(db,(String)stock.get("card_hash"));
  String code=crypto.decrypt((byte[])stock.get("card_enc"));
  if("kami".equalsIgnoreCase((String)stock.get("provider"))){
   if(!limits.tryAcquire(RateLimitRegistry.CARD_QUERY))throw new BizException(429,"Kami 卡密查询达到频率限制，请稍后重试");
   var result=kami.queryCard(code);
   if(result==null||result.order()!=null||result.voucher()==null||!"available".equals(result.voucher().status()))
    throw new BizException(409,"Kami 未确认卡密可用，请核对上游卡状态");
   return;
  }
  if("easysub".equals(stock.get("provider"))){
   if(easySub==null)throw new BizException(503,"EasySub 渠道未启用");
   if(!"available".equals(easySub.verifyCard(code).status()))
    throw new BizException(409,"EasySub 未确认卡密可用，请核对卡密状态");
   if(easySub.hasOrderAfterVerification(code))throw new BizException(409,"上游卡已有订单");
   return;
  }
  if("liuli".equals(stock.get("provider"))){
   if(liuli==null)throw new BizException(503,"liuli 渠道未启用");
   if(!"available".equals(liuli.verifyCard(code).status()))
    throw new BizException(409,"liuli 未确认卡密可用，请核对卡密状态");
   return;
  }
  if(!"charles".equals(stock.get("provider")))throw new BizException(422,"该渠道暂不支持生成平台卡");
  if(charles==null)throw new BizException(503,"Charles 渠道未启用");
  var found=charles.query(code,null);
  if(found.upstreamId()!=null)throw new BizException(409,"上游卡已有订单");
  var verified=charles.verifyCard(code);
  String upstreamStatus=verified.status();
  if("used".equalsIgnoreCase(upstreamStatus))throw new BizException(409,"上游卡已使用");
  if(!"available".equals(upstreamStatus))throw new BizException(409,"Charles 未确认卡密可用，请核对上游卡状态");
  ProductNames.checkDenomination("charles",verified.productName(),denomination(stock.get("id")));
 }
 private String insert(long stock,Long previous,String actor,String reason){
  var amounts=db.queryForList("SELECT usd_value FROM inventory_denominations WHERE inventory_id=?",Integer.class,stock);
  if(amounts.size()!=1)throw new BizException(409,"Set inventory denomination before issuing a platform card");
  String prefix="GPT-"+amounts.get(0)+"USD-";
  StringBuilder generated=new StringBuilder(prefix);
  while(generated.length()<21)generated.append(CARD_ALPHABET.charAt(CARD_RANDOM.nextInt(CARD_ALPHABET.length())));
  String code=generated.toString();
  db.update("INSERT INTO platform_cards(inventory_id,card_hash,card_enc,masked,state,active_inventory_id,previous_id,reason,created_at,updated_at) VALUES(?,?,?,?, 'ACTIVE',?,?,?,?,CURRENT_TIMESTAMP)",stock,crypto.fingerprint(code),crypto.encrypt(code),prefix+"****"+code.substring(code.length()-4),stock,previous,reason,java.sql.Timestamp.from(java.time.Instant.now()));
  Long id=db.queryForObject("SELECT id FROM platform_cards WHERE card_hash=?",Long.class,crypto.fingerprint(code));event(id,"ISSUE",actor,reason);return code;
 }
 private void event(long id,String action,String actor,String reason){db.update("INSERT INTO platform_card_events(card_id,action,actor,reason,created_at) VALUES(?,?,?,?,CURRENT_TIMESTAMP)",id,action,actor,reason);}
 public String voidTestPurchase(long id,String actor){return revoke(id,actor,"测试购买","TEST_PURCHASE");}
 public String revoke(long id,String actor,String reason,String category){
  if(reason==null||reason.isBlank()||reason.length()>255)throw new BizException(422,"请填写注销原因（最多255字）");
  if(category==null)category="OTHER";
  if(!Set.of("TEST_PURCHASE","USER_CANCEL","OTHER").contains(category))throw new BizException(422,"注销原因类型不正确");
  final String type=category;
  return tx.execute(status->{var card=row("SELECT * FROM platform_cards WHERE id=? FOR UPDATE",id);var stock=row("SELECT * FROM card_inventory WHERE id=? FOR UPDATE",card.get("inventory_id"));return revokeLocked(card,stock,actor,reason,type);});
 }
 private String revokeLocked(Map<String,Object> card,Map<String,Object> stock,String actor,String reason,String category){
  if((category+": "+reason).length()>255)throw new BizException(422,"注销原因过长");
  long id=((Number)card.get("id")).longValue();
  if("REVOKED".equals(card.get("state")))throw new BizException(409,"平台卡已注销");
  if("REDEEMED".equals(card.get("state")))throw new BizException(409,"已兑换的平台卡不能注销");
  for(var order:db.queryForList("SELECT status FROM orders WHERE card_hash=? FOR UPDATE",stock.get("card_hash"))){
   if("SUCCESS".equals(order.get("status")))throw new BizException(409,"已兑换的平台卡不能注销");
   if(!"FAILED".equals(order.get("status")))throw new BizException(409,"充值中或结果待核验，暂不能注销平台卡");
  }
  var sales=db.queryForList("SELECT order_no,state FROM shop_orders WHERE platform_card_id=? FOR UPDATE",id);
  if(sales.stream().anyMatch(sale->!"READY".equals(sale.get("state"))))throw new BizException(409,"支付交付状态待核对，暂不能注销");
  if("TEST_PURCHASE".equals(category)&&sales.size()!=1)throw new BizException(409,"测试购买原因仅适用于一笔已交付的在线购卡订单");
  long inventoryId=((Number)stock.get("id")).longValue();
  if(!db.queryForList("SELECT inventory_id FROM upstream_card_issues WHERE inventory_id=? AND (issue_kind='UNVERIFIED_USE' OR upstream_order_no IS NOT NULL) FOR UPDATE",inventoryId).isEmpty())
   throw new BizException(409,"上游存在使用记录，核实前不能注销");
  String archiveKind=revocationArchiveKind(stock);
  db.update("UPDATE platform_cards SET state='REVOKED',active_inventory_id=NULL,updated_at=CURRENT_TIMESTAMP WHERE id=?",id);
  if("TEST_PURCHASE".equals(category))db.update("INSERT INTO shop_test_voids(order_no,platform_card_id,actor,created_at) VALUES(?,?,?,CURRENT_TIMESTAMP)",sales.get(0).get("order_no"),id,actor);
  if(archiveKind!=null){
   InventoryRemoval.archiveLocked(db,inventoryId,actor,"平台卡 #"+id+" 注销，"+("EXPIRED".equals(archiveKind)?"上游过期":"上游失效"));
   InventoryIssues.record(db,inventoryId,archiveKind,null,null);
  }
  event(id,"REVOKE",actor,category+": "+reason);
  if(archiveKind!=null)return "ARCHIVED";
  return "OK";
 }
 // Null releases a reusable card. Unknown states must never release or archive stock.
 private String revocationArchiveKind(Map<String,Object> stock){
  CardInventory.assertHashAllowed(db,(String)stock.get("card_hash"));
  String code=crypto.decrypt((byte[])stock.get("card_enc"));
  if("kami".equals(stock.get("provider"))){
   if(!limits.tryAcquire(RateLimitRegistry.CARD_QUERY))throw new BizException(429,"Kami 查询限流，请稍后重试");
   var result=kami.queryCard(code);
   if(result==null || result.order()!=null || result.voucher()==null)
    throw new BizException(409,"Kami 有订单或状态不明，暂不能注销");
   return archiveKind(result.voucher().status(),"available");
  }
  if("easysub".equals(stock.get("provider"))){
   if(easySub==null)throw new BizException(503,"EasySub 渠道未启用");
   String kind=archiveKind(easySub.stock(List.of(code)).get(0).status(),"available");
   if(easySub.query(code,null).upstreamId()!=null)throw new BizException(409,"上游已有订单，暂不能注销");
   return kind;
  }
  if("liuli".equals(stock.get("provider"))){
   if(liuli==null)throw new BizException(503,"liuli 渠道未启用");
   return archiveKind(liuli.verifyCard(code).status(),"available");
  }
  if(!"charles".equals(stock.get("provider")))throw new BizException(422,"该渠道暂不支持注销");
  if(charles==null)throw new BizException(503,"Charles 渠道未启用");
  try{
   var items=charles.lookupCards(List.of(code));
   if(!items.isArray() || items.size()!=1 || !code.equals(items.path(0).path("card_key").asText()))
    throw new BizException(409,"Charles 返回的卡密不匹配，暂不能注销");
   var row=items.get(0);
   if(!row.path("found").isBoolean() || row.path("found").booleanValue()
       || row.hasNonNull("order") || row.hasNonNull("local_order_no"))
    throw new BizException(409,"上游已有订单或订单状态不明，暂不能注销");
   String state=row.path("card_status").asText("").strip().toLowerCase(Locale.ROOT);
   var log=org.slf4j.LoggerFactory.getLogger(PlatformCards.class);
   log.info("REVOKE Charles inventory={} noOrder=true status={}",stock.get("id"),
       CharlesClient.diagnosticStatus(row.path("card_status")));
   if(state.isEmpty() || "unknown".equals(state) || "available".equals(state)){
    // A missing batch status alone never proves expiry. Require a second live confirmation.
    String verified=charles.verifyCard(code).status();
    if("expired".equalsIgnoreCase(verified))return "EXPIRED";
    if("voided".equalsIgnoreCase(verified))return "INVALID";
    if("available".equalsIgnoreCase(verified) && "available".equals(state))return null;
    throw new BizException(409,"Charles 查单未提供明确状态，复核未确认过期，暂不能注销");
   }
   if("used".equals(state))throw new BizException(409,"Charles 返回已使用，暂不能注销");
   if("locked".equals(state))throw new BizException(409,"Charles 返回卡密锁定，暂不能注销");
   if(!"unused".equals(state) && PlatformRedemptionSync.classify(state,false)==null)
    throw new BizException(409,"Charles 返回未识别的卡密状态，暂不能注销");
   String kind=archiveKind(state,"unused");
   if(kind!=null)return kind;
   if(!"available".equals(charles.verifyCard(code).status()))
    throw new BizException(409,"Charles 未确认卡密未使用，暂不能注销");
   return null;
  }catch(IllegalStateException unavailable){
   throw new BizException(503,"Charles 查单暂不可用，未注销，请稍后重试");
  }
 }
 private static String archiveKind(String status,String unused){
  if(unused.equalsIgnoreCase(status))return null;
  String kind=PlatformRedemptionSync.classify(status,false);
  if("EXPIRED".equals(kind)||"INVALID".equals(kind))return kind;
  throw new BizException(409,"上游卡已使用、锁定或状态不明，暂不能注销");
 }
 private boolean hasOnlineSale(long id) {
  return !db.queryForList("SELECT id FROM shop_orders WHERE platform_card_id=?", id).isEmpty();
 }

 private static boolean isManuallyIssued(Map<String,Object> card) {
  Object value = card.get("manually_issued");
  return Boolean.TRUE.equals(value) || (value instanceof Number number && number.intValue() == 1);
 }

 public Map<String,Object> exchange(long id,long expected,long spare,String expectedIssue,String actor,
      Function<MappedCard,cn.lkx.kami.provider.ChannelCard> verify){
  var transaction=new TransactionTemplate(tx.getTransactionManager());
  transaction.setIsolationLevel(TransactionTemplate.ISOLATION_READ_COMMITTED);
  return transaction.execute(status->{
   var card=row("SELECT * FROM platform_cards WHERE id=? AND active_inventory_id=? AND inventory_id=? FOR UPDATE",id,expected,expected);
   var stock=row("SELECT * FROM card_inventory WHERE id=? FOR UPDATE",expected);
   boolean issued=isManuallyIssued(card)||!db.queryForList("SELECT id FROM shop_orders WHERE platform_card_id=? AND state='READY' AND paid_at IS NOT NULL FOR UPDATE",id).isEmpty();
   if(!issued || !"ACTIVE".equals(card.get("state"))
        || !db.queryForList("SELECT platform_card_id FROM platform_redemptions WHERE platform_card_id=? FOR UPDATE",id).isEmpty()
        || !db.queryForList("SELECT id FROM orders WHERE card_hash=? FOR UPDATE",stock.get("card_hash")).isEmpty())
    throw new BizException(409,"仅允许已售或手动发放且未产生充值订单的平台卡换卡");
   CardInventory.assertHashAllowed(db,(String)stock.get("card_hash"));
   var original=new MappedCard((String)stock.get("provider"),crypto.decrypt((byte[])stock.get("card_enc")),denomination(expected));
   var issues=db.queryForList("SELECT issue_kind FROM upstream_card_issues WHERE inventory_id=? FOR UPDATE",String.class,expected);
   String issue=issues.isEmpty()?null:issues.get(0);
   if(issue==null){
    String state=verify.apply(original).status();
    issue=PlatformRedemptionSync.classify(state,false);
    if(issue==null && !"available".equalsIgnoreCase(state))
     throw new BizException(409,"原卡状态不明确，请先核实");
   }
   if(spare!=0 && !Objects.equals(expectedIssue,issue))throw new BizException(409,"原卡状态已变化，请重新预览");
   return new RedemptionFifo(db,crypto).exchange(id,expected,original,actor,spare,issue,verify);
  });
 }

 public String change(long id,String action,String actor,String reason){
  if(reason==null||reason.isBlank()||reason.length()>255)throw new BizException(422,"Reason required (max 255)");
  return tx.execute(status->{
   var card=row("SELECT * FROM platform_cards WHERE id=? FOR UPDATE",id);
   long stockId=((Number)card.get("inventory_id")).longValue();
   var stock=row("SELECT * FROM card_inventory WHERE id=? FOR UPDATE",stockId);
   String state=(String)card.get("state");
   if("REDEEMED".equals(state))throw new BizException(409,"已兑换的平台卡不能修改状态");
   if("REDEEMED".equals(state))throw new BizException(409,"已兑换的平台卡不能修改状态");
   if ("MARK_MANUAL_ISSUE".equals(action) || "CLEAR_MANUAL_ISSUE".equals(action)) {
    if ("REVOKED".equals(state)) {
     throw new BizException(409, "已注销的平台卡无法修改发放状态");
    }
    if (hasOnlineSale(id)) {
     throw new BizException(409, "已通过在线订单售出，无法修改为手动发放");
    }
    boolean issued = "MARK_MANUAL_ISSUE".equals(action);
    if (!issued && !db.queryForList("SELECT id FROM orders WHERE card_hash=?", stock.get("card_hash")).isEmpty()) {
     throw new BizException(409, "已有充值记录，无法撤销发放标记");
    }
    if(issued)requireHealthy(stockId);
    boolean previouslyIssued = isManuallyIssued(card);
    if (issued == previouslyIssued) return "OK";
    db.update("UPDATE platform_cards SET manually_issued=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", issued, id);
    event(id, action, actor, reason);
    return "OK";
   }
   if("REISSUE".equals(action)){
    if(!"REVOKED".equals(state))throw new BizException(409,"请先注销旧平台卡");
    if(!db.queryForList("SELECT id FROM platform_cards WHERE active_inventory_id=?",stockId).isEmpty())throw new BizException(409,"上游卡已绑定其他有效平台卡");
    assertUnused(stock);return insert(stockId,id,actor,reason);
   }
   if("REVOKE".equals(action))return revokeLocked(card,stock,actor,reason,"OTHER");
   if("REVOKED".equals(state))throw new BizException(409,"Revoked cards cannot be restored");
   if("DISABLE".equals(action)&&!db.queryForList("SELECT id FROM orders WHERE card_hash=? AND status='SUCCESS' FOR UPDATE",stock.get("card_hash")).isEmpty())throw new BizException(409,"已兑换的平台卡不能禁用");
   String next=switch(action){case "DISABLE"->"DISABLED";case "ENABLE"->"ACTIVE";case "REVOKE"->"REVOKED";default->throw new BizException(422,"Invalid action");};
   db.update("UPDATE platform_cards SET state=?,active_inventory_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",next,"REVOKED".equals(next)?null:stockId,id);
   event(id,action,actor,reason);return "OK";
  });
 }
}
