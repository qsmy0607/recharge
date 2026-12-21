package cn.lkx.kami.service;
import cn.lkx.kami.support.BizException;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
@Service
public class InventoryRemoval {
 private final JdbcTemplate db;
 public InventoryRemoval(JdbcTemplate db){this.db=db;}
 @Transactional public int remove(List<Long> ids,String actor,String reason){
  if(ids==null||ids.isEmpty()||ids.size()>200||reason==null||reason.isBlank()||reason.length()>255)throw new BizException(422,"Select 1-200 cards and provide a reason");
  var sorted=new TreeSet<Long>(ids);int changed=0;
  for(Long id:sorted){
   var rows=db.queryForList("SELECT id,card_hash FROM card_inventory WHERE id=? FOR UPDATE",id);
   if(rows.size()!=1)throw new BizException(404,"Inventory not found: "+id);
   if(!db.queryForList("SELECT id FROM platform_cards WHERE inventory_id=? AND state<>'REVOKED'",id).isEmpty())throw new BizException(409,"Revoke platform card first; inventory: "+id);
   if(!db.queryForList("SELECT id FROM orders WHERE card_hash=?",rows.get(0).get("card_hash")).isEmpty())throw new BizException(409,"Existing order prevents deletion; inventory: "+id);
   changed+=archiveLocked(db,id,actor,reason);
  }return changed;
 }

 static int archiveLocked(JdbcTemplate db,long id,String actor,String reason){
   int changed=db.update("INSERT IGNORE INTO inventory_archives(inventory_id,actor,reason,created_at) VALUES(?,?,?,CURRENT_TIMESTAMP)",id,actor,reason);
   db.update("INSERT INTO card_inventory_meta(inventory_id,deleted,version,updated_at) VALUES(?,TRUE,0,CURRENT_TIMESTAMP) ON DUPLICATE KEY UPDATE deleted=TRUE,updated_at=CURRENT_TIMESTAMP",id);
   return changed;
 }
}
