package cn.lkx.kami.service;

import org.springframework.jdbc.core.JdbcTemplate;

// Caller holds both mapping and inventory locks. Never auto-release disputed usage.
final class InventoryIssues {
    private static final java.util.concurrent.ConcurrentHashMap<Long,Long> deferred=new java.util.concurrent.ConcurrentHashMap<>();
    static void defer(long id){
        long now=System.currentTimeMillis();
        if(deferred.size()>10000)deferred.entrySet().removeIf(entry->entry.getValue()<=now);
        deferred.put(id,now+60000L);
    }
    static boolean deferred(long id){
        Long until=deferred.get(id);
        if(until==null)return false;
        if(until>System.currentTimeMillis())return true;
        deferred.remove(id,until);
        return false;
    }
    // A voucher-linked successful order proves upstream consumption only, not site fulfillment.
    static boolean hasKamiSuccess(cn.lkx.kami.client.KamiDtos.Order order){
        return order!=null && "success".equalsIgnoreCase(order.status()) && order.id()!=null && order.id()>0
                && order.orderNo()!=null && order.orderNo().matches("[A-Za-z0-9_-]{1,64}");
    }
    static String confirmKami(JdbcTemplate db,cn.lkx.kami.support.CryptoService crypto,long id,String hash,
                              cn.lkx.kami.client.KamiDtos.Order order){
        if(!hasKamiSuccess(order))
            return "未获得完整成功订单，仍需核验";
        if(db.queryForList("SELECT id FROM card_inventory WHERE id=? AND card_hash=? AND provider='kami' FOR UPDATE",id,hash).isEmpty())
            throw new cn.lkx.kami.support.BizException(409,"上游卡信息已变化，请刷新");
        if(!db.queryForList("SELECT id FROM orders WHERE card_hash=? FOR UPDATE",hash).isEmpty())
            return "有本站订单，请在充值记录中核对原单";
        var previous=db.queryForList("SELECT issue_kind,upstream_order_no FROM upstream_card_issues WHERE inventory_id=? FOR UPDATE",id);
        if(!previous.isEmpty()){
            var prior=previous.get(0);
            if(prior.get("upstream_order_no")!=null && !order.orderNo().equals(prior.get("upstream_order_no")))
                throw new cn.lkx.kami.support.BizException(409,"上游订单号不一致，已保留原记录");
        }
        String email=order.emailMasked();
        byte[] account=email!=null&&!email.isBlank()&&email.length()<=254?crypto.encrypt(email):null;
        if(previous.isEmpty()){
            record(db,id,"UPSTREAM_SUCCESS",order.orderNo(),account);
        }else{
            db.update("""
                UPDATE upstream_card_issues SET issue_kind='UPSTREAM_SUCCESS',checked_at=CURRENT_TIMESTAMP,
                  upstream_order_no=?,account_enc=COALESCE(?,account_enc) WHERE inventory_id=?
                """,order.orderNo(),account,id);
            if(!"UPSTREAM_SUCCESS".equals(previous.get(0).get("issue_kind")))
                db.update("INSERT INTO admin_operation_logs(actor,operation,details) VALUES('system','STOCK_CHECK',?)","库存 "+id+" 已确认上游兑换成功");
        }
        return "已确认上游兑换成功，本站订单及收款记录不变";
    }

    static void record(JdbcTemplate db,long id,String kind,String number,byte[] account){
        var previous=db.queryForList("SELECT issue_kind FROM upstream_card_issues WHERE inventory_id=? FOR UPDATE",String.class,id);
        String old=previous.isEmpty()?null:previous.get(0);
        if("UPSTREAM_SUCCESS".equals(old))return;
        if("UNVERIFIED_USE".equals(old)) kind=old;
        if(kind==null && old==null)return;
        if(number!=null && !number.matches("[A-Za-z0-9_-]{1,64}"))number=null;
        if(kind==null)db.update("DELETE FROM upstream_card_issues WHERE inventory_id=?",id);
        else if(old==null)db.update("""
            INSERT INTO upstream_card_issues(inventory_id,issue_kind,discovered_at,checked_at,upstream_order_no,account_enc)
            VALUES(?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,?,?)
            """,id,kind,number,account);
        else db.update("""
            UPDATE upstream_card_issues SET issue_kind=?,checked_at=CURRENT_TIMESTAMP,
            upstream_order_no=COALESCE(?,upstream_order_no),account_enc=COALESCE(?,account_enc)
            WHERE inventory_id=?
            """,kind,number,account,id);
        if(!java.util.Objects.equals(old,kind))
            db.update("INSERT INTO admin_operation_logs(actor,operation,details) VALUES('system','STOCK_CHECK',?)",
                    "库存 "+id+" "+old+" -> "+(kind==null?"恢复可用":kind));
    }
}
