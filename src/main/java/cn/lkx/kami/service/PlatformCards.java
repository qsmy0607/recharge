package cn.lkx.kami.service;
import cn.lkx.kami.support.*;
import cn.lkx.kami.provider.CharlesClient;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.util.*;
import java.util.function.Function;
@Service
public class PlatformCards {
 private static final java.security.SecureRandom CARD_RANDOM=new java.security.SecureRandom();
 private static final String CARD_ALPHABET="ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
 private final JdbcTemplate db;private final CryptoService crypto;private final TransactionTemplate tx;
 @org.springframework.beans.factory.annotation.Autowired(required=false) private CharlesClient charles;
 public PlatformCards(JdbcTemplate db,CryptoService crypto,PlatformTransactionManager manager){this.db=db;this.crypto=crypto;this.tx=new TransactionTemplate(manager);}
 private Map<String,Object> row(String sql,Object...args){var rows=db.queryForList(sql,args);if(rows.size()!=1)throw new BizException(404,"Card not found");return rows.get(0);}
 public <T>T use(String code,Function<String,T> action){return tx.execute(status->{
  var card=row("SELECT * FROM platform_cards WHERE card_hash=? FOR UPDATE",crypto.fingerprint(CardInventory.card(code)));
  if(!"ACTIVE".equals(card.get("state")))throw new BizException(409,"Platform card disabled or revoked");
  var stock=row("SELECT * FROM card_inventory WHERE id=? FOR UPDATE",card.get("inventory_id"));
  CardInventory.assertHashAllowed(db,(String)stock.get("card_hash"));
  return action.apply(crypto.decrypt((byte[])stock.get("card_enc")));
 });}
 public List<Map<String,Object>> list(){return list(false);}
 public List<Map<String,Object>> list(boolean includeRevoked){return db.queryForList("SELECT p.id,p.inventory_id,p.masked,p.state,p.previous_id,p.created_at,i.masked upstream_masked,(SELECT o.order_no FROM shop_orders o WHERE o.platform_card_id=p.id ORDER BY o.id LIMIT 1) AS sale_order_no FROM platform_cards p JOIN card_inventory i ON i.id=p.inventory_id "+(includeRevoked?"":"WHERE p.state<>'REVOKED' ")+"ORDER BY p.id DESC LIMIT 300");}
 public String copy(long id){return crypto.decrypt((byte[])row("SELECT card_enc FROM platform_cards WHERE id=?",id).get("card_enc"));}
 public String issue(long inventoryId,String actor,String reason){if(reason==null||reason.isBlank()||reason.length()>255)throw new BizException(422,"Reason required (max 255)");return tx.execute(status->{
  var stock=row("SELECT * FROM card_inventory WHERE id=? FOR UPDATE",inventoryId);
  if(!"charles".equals(stock.get("provider")))throw new BizException(409,"Charles stock required");
  if(!db.queryForList("SELECT id FROM platform_cards WHERE active_inventory_id=?",inventoryId).isEmpty())throw new BizException(409,"Existing active mapping");
  assertUnused(stock);
  return insert(inventoryId,null,actor,reason);
 });}
 private void assertUnused(Map<String,Object> stock){
  if(!db.queryForList("SELECT id FROM orders WHERE card_hash=?",stock.get("card_hash")).isEmpty())throw new BizException(409,"Existing order: manual verification required");
  CardInventory.assertHashAllowed(db,(String)stock.get("card_hash"));
  if(charles==null)throw new BizException(503,"Charles not enabled");
  String code=crypto.decrypt((byte[])stock.get("card_enc"));
  var found=charles.query(code,null);
  if(found.upstreamId()!=null)throw new BizException(409,"Upstream order exists");
  if(!"available".equals(charles.verifyCard(code).status()))throw new BizException(409,"Upstream card not available");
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
 public String voidTestPurchase(long id,String actor){return tx.execute(status->{
  var card=row("SELECT * FROM platform_cards WHERE id=? FOR UPDATE",id);
  var sales=db.queryForList("SELECT order_no,state FROM shop_orders WHERE platform_card_id=? FOR UPDATE",id);
  if(sales.size()!=1||!"READY".equals(sales.get(0).get("state")))throw new BizException(409,"Only a delivered purchase can be voided as a test");
  if("REVOKED".equals(card.get("state")))throw new BizException(409,"Card already revoked");
  var stock=row("SELECT * FROM card_inventory WHERE id=? FOR UPDATE",card.get("inventory_id"));
  assertUnused(stock);
  db.update("UPDATE platform_cards SET state='REVOKED',active_inventory_id=NULL,updated_at=CURRENT_TIMESTAMP WHERE id=?",id);
  db.update("INSERT INTO shop_test_voids(order_no,platform_card_id,actor,created_at) VALUES(?,?,?,CURRENT_TIMESTAMP)",sales.get(0).get("order_no"),id,actor);
  event(id,"VOID_TEST",actor,"Test purchase voided; payment retained; no automatic refund or resale");
  return "OK";
 });}
 public String change(long id,String action,String actor,String reason){
  if(reason==null||reason.isBlank()||reason.length()>255)throw new BizException(422,"Reason required (max 255)");
  return tx.execute(status->{
   var card=row("SELECT * FROM platform_cards WHERE id=? FOR UPDATE",id);
   long stockId=((Number)card.get("inventory_id")).longValue();
   var stock=row("SELECT * FROM card_inventory WHERE id=? FOR UPDATE",stockId);
   String state=(String)card.get("state");
   if(("REVOKE".equals(action)||"REISSUE".equals(action))&&!db.queryForList("SELECT id FROM shop_orders WHERE platform_card_id=?",id).isEmpty())throw new BizException(409,"Sold card cannot be revoked or reissued; handle the payment order first");
   if("REISSUE".equals(action)){
    if(!"REVOKED".equals(state))throw new BizException(409,"Revoke old card first");
    if(!db.queryForList("SELECT id FROM platform_cards WHERE active_inventory_id=?",stockId).isEmpty())throw new BizException(409,"Mapping already exists");
    assertUnused(stock);return insert(stockId,id,actor,reason);
   }
   if("REVOKED".equals(state))throw new BizException(409,"Revoked cards cannot be restored");
   String next=switch(action){case "DISABLE"->"DISABLED";case "ENABLE"->"ACTIVE";case "REVOKE"->"REVOKED";default->throw new BizException(422,"Invalid action");};
   if("REVOKE".equals(action)&&!db.queryForList("SELECT id FROM orders WHERE card_hash=?",stock.get("card_hash")).isEmpty())throw new BizException(409,"Existing order prevents revocation");
   db.update("UPDATE platform_cards SET state=?,active_inventory_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",next,"REVOKED".equals(next)?null:stockId,id);
   event(id,action,actor,reason);return "OK";
  });
 }
}
