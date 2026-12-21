package cn.lkx.kami.service;

import cn.lkx.kami.provider.ChannelCard;
import cn.lkx.kami.service.PlatformCards.MappedCard;
import cn.lkx.kami.support.BizException;
import cn.lkx.kami.support.CryptoService;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Map;
import cn.lkx.kami.support.ProductNames;
import java.util.function.Function;

// Called inside a verification, replacement or order transaction, with the requesting platform and inventory rows locked.
record RedemptionFifo(JdbcTemplate db, CryptoService crypto) {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(RedemptionFifo.class);
    static <T> T trace(String phase,java.util.function.Supplier<T> work) {
        try(var ignored=org.slf4j.MDC.putCloseable("fifo",phase+"-"+java.util.UUID.randomUUID())) {
            try {
                T result=work.get();
                log.info("FIFO completed phase={}",phase);
                return result;
            } catch(RuntimeException ex) {
                log.warn("FIFO failed phase={} type={}",phase,ex.getClass().getSimpleName());
                throw ex;
            }
        }
    }
    private static final int PAGE_SIZE=16;
    private static final String ELIGIBLE = """
        FROM card_inventory i
        JOIN platform_cards p ON p.active_inventory_id=i.id AND p.inventory_id=i.id
        JOIN inventory_denominations d ON d.inventory_id=i.id
        WHERE p.state='ACTIVE' AND i.provider=? AND d.usd_value=?
          AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.card_hash=i.card_hash)
          AND NOT EXISTS (SELECT 1 FROM platform_redemptions r WHERE r.platform_card_id=p.id)
          AND NOT EXISTS (SELECT 1 FROM upstream_card_issues u WHERE u.inventory_id=i.id)
          AND NOT EXISTS (SELECT 1 FROM inventory_archives a WHERE a.inventory_id=i.id)
          AND NOT EXISTS (SELECT 1 FROM card_inventory_meta m WHERE m.inventory_id=i.id
                          AND (m.deleted=TRUE OR m.email_enc IS NOT NULL))
        """;

    MappedCard select(Map<String,Object> card, Map<String,Object> stock, MappedCard original,
                      Function<MappedCard,ChannelCard> verify) {
        long owner=((Number)card.get("id")).longValue();
        long current=((Number)stock.get("id")).longValue();
        log.info("FIFO platform={} original={} entered={} provider={} usd={}",owner,current,
                stock.get("created_at"),original.provider(),original.usdValue());
        if (!db.queryForList("SELECT platform_card_id FROM platform_redemptions WHERE platform_card_id=?",owner).isEmpty())
            throw new BizException(409,"已存在上游兑换记录，请联系客服核实");
        if (!eligible(owner,current,original)) {
            log.info("FIFO platform={} selected={} reason=local_exclusion",owner,current);
            return original;
        }

        long started=System.nanoTime();
        Object cursorTime=null;
        long cursorId=0;
        int probes=0, consecutiveErrors=0;
        while(true) {
            var args=new java.util.ArrayList<Object>();
            java.util.Collections.addAll(args,original.provider(),original.usdValue(),
                    stock.get("created_at"),stock.get("created_at"),current);
            String after="";
            if(cursorTime!=null) {
                after=" AND (i.created_at>? OR (i.created_at=? AND i.id>?)) ";
                java.util.Collections.addAll(args,cursorTime,cursorTime,cursorId);
            }
            var candidates=db.queryForList("SELECT p.id AS pid,i.id AS iid,i.created_at AS entered "+ELIGIBLE+
                    " AND (i.created_at<? OR (i.created_at=? AND i.id<?)) "+after+
                    " ORDER BY i.created_at,i.id LIMIT "+PAGE_SIZE,args.toArray());
            for(var candidate:candidates) {
                long other=((Number)candidate.get("pid")).longValue();
                long older=((Number)candidate.get("iid")).longValue();
                cursorTime=candidate.get("entered");
                cursorId=older;
                if(InventoryIssues.deferred(older)){
                    log.info("FIFO platform={} candidate={} skip=temporary",owner,older);
                    continue;
                }
                log.info("FIFO platform={} candidate={} entered={} boundPlatform={}",owner,older,cursorTime,other);
                // Don't fall through to newer stock when a slow provider exhausts the scan budget.
                if(System.nanoTime()-started>java.time.Duration.ofSeconds(10).toNanos()) {
                    log.warn("FIFO platform={} probes={} reason=scan_timeout",owner,probes);
                    throw new BizException(503,"库存核验耗时较长，请稍后重试");
                }
                if(db.queryForList("SELECT id FROM platform_cards WHERE id=? AND active_inventory_id=? FOR UPDATE SKIP LOCKED",
                        other,older).isEmpty()) {
                    log.info("FIFO platform={} candidate={} skip=locked_or_rebound",owner,older);
                    continue;
                }
                var rows=db.query("SELECT card_enc FROM card_inventory WHERE id=? FOR UPDATE SKIP LOCKED",
                        (rs,n)->rs.getBytes(1),older);
                if(rows.isEmpty() || !eligible(other,older,original)) {
                    log.info("FIFO platform={} candidate={} skip=locked_or_ineligible",owner,older);
                    continue;
                }
                var target=new MappedCard(original.provider(),crypto.decrypt(rows.get(0)),original.usdValue());
                probes++;
                log.info("FIFO probe inventory={} attempt={}",older,probes);
                var checked=checkCandidate(target,verify);
                consecutiveErrors=checked==null?consecutiveErrors+1:0;
                if(consecutiveErrors>=3) {
                    log.warn("FIFO platform={} candidate={} reason=verification_errors",owner,older);
                    throw new BizException(503,"库存核验暂时失败，请稍后重试");
                }
                if(!matchesPlan(checked,target)) {
                    log.info("FIFO platform={} candidate={} skip={}",owner,older,
                            checked==null?"probe_error":available(checked)?"plan_mismatch":"unavailable");
                    continue;
                }
                // Release one unique active_inventory_id before assigning it to the other owner.
                requireOne(db.update("UPDATE platform_cards SET active_inventory_id=NULL WHERE id=? AND active_inventory_id=?",owner,current));
                bind(other,current);
                bind(owner,older);
                String reason="platform "+owner+": "+current+" -> "+older+", platform "+other+": "+older+" -> "+current;
                for (long id:new long[]{owner,other}) {
                    db.update("INSERT INTO platform_card_events(card_id,action,actor,reason,created_at) VALUES(?,'FIFO_SWAP','system',?,CURRENT_TIMESTAMP)",id,reason);
                }
                db.update("INSERT INTO admin_operation_logs(actor,operation,details) VALUES('system','FIFO_SWAP',?)",reason);
                log.info("FIFO platform={} original={} selected={} probes={}",owner,current,older,probes);
                return target;
            }
            if(candidates.size()<PAGE_SIZE) {
                log.info("FIFO platform={} selected={} probes={} reason=no_older_available",owner,current,probes);
                return original;
            }
        }
    }

    // Admin has independently confirmed non-fulfilment. Never take another customer's card.
    private static final String UNSOLD = """
        AND p.manually_issued=FALSE
        AND NOT EXISTS (SELECT 1 FROM shop_orders s WHERE s.platform_card_id=p.id)
        AND NOT EXISTS (SELECT 1 FROM platform_card_events e WHERE e.card_id=p.id AND e.action='MARK_MANUAL_ISSUE')
        AND NOT EXISTS (SELECT 1 FROM admin_operation_logs l WHERE l.operation='COPY'
                        AND l.details LIKE CONCAT('SUCCESS; recordId=',p.id,';%'))
        """;

    Map<String,Object> exchange(long owner,long current,MappedCard original,String actor,
            long expectedSpare,String issue,Function<MappedCard,ChannelCard> verify) {
        Object cursor=null;
        long last=0;
        long started=System.nanoTime();
        while(true) {
            var args=new java.util.ArrayList<Object>();
            java.util.Collections.addAll(args,original.provider(),original.usdValue(),current);
            String after="";
            if(cursor!=null){
                after=" AND (i.created_at>? OR (i.created_at=? AND i.id>?))";
                java.util.Collections.addAll(args,cursor,cursor,last);
            }
            var candidates=db.queryForList("SELECT p.id AS pid,i.id AS iid,i.masked,i.created_at "+ELIGIBLE+UNSOLD+
                    " AND i.id<>?"+after+" ORDER BY i.created_at,i.id LIMIT "+PAGE_SIZE,args.toArray());
            for(var candidate:candidates) {
                long donor=((Number)candidate.get("pid")).longValue();
                long spare=((Number)candidate.get("iid")).longValue();
                cursor=candidate.get("created_at");
                last=spare;
                if(System.nanoTime()-started>java.time.Duration.ofSeconds(10).toNanos())
                    throw new BizException(503,"核验超时，请稍后重试");
                if(InventoryIssues.deferred(spare))continue;
                if(db.queryForList("SELECT id FROM platform_cards WHERE id=? AND active_inventory_id=? FOR UPDATE SKIP LOCKED",
                        donor,spare).isEmpty()) continue;
                var enc=db.query("SELECT card_enc FROM card_inventory WHERE id=? FOR UPDATE SKIP LOCKED",
                        (rs,n)->rs.getBytes(1),spare);
                if(enc.isEmpty() || db.queryForList("SELECT p.id "+ELIGIBLE+UNSOLD+" AND p.id=? AND i.id=?",
                        original.provider(),original.usdValue(),donor,spare).isEmpty()) continue;
                var target=new MappedCard(original.provider(),crypto.decrypt(enc.get(0)),original.usdValue());
                if(!matchesPlan(checkCandidate(target,verify),target)) continue;
                candidate.put("issue",issue);
                if(expectedSpare==0)return candidate;
                if(expectedSpare!=spare)throw new BizException(409,"待售库存已变化，请重新预览");
                if(issue!=null)InventoryIssues.record(db,current,issue,null,null);
                requireOne(db.update("UPDATE platform_cards SET active_inventory_id=NULL WHERE id=? AND active_inventory_id=?",owner,current));
                bind(donor,current);
                bind(owner,spare);
                String reason="平台卡 "+owner+" 确认未履约，库存 "+current+" -> "+spare+"，待售卡 "+donor+" 绑定 "+current+"，原库存 "+(issue==null?"可用":issue);
                for(long id:new long[]{owner,donor})
                    db.update("INSERT INTO platform_card_events(card_id,action,actor,reason,created_at) VALUES(?,'CARD_EXCHANGE',?,?,CURRENT_TIMESTAMP)",id,actor,reason);
                db.update("INSERT INTO admin_operation_logs(actor,operation,details) VALUES(?,'CARD_EXCHANGE',?)",actor,reason);
                return candidate;
            }
            if(candidates.size()<PAGE_SIZE)break;
        }
        throw new BizException(409,"暂无核验通过的同渠道同套餐待售卡，请刷新或补货");
    }

    private static ChannelCard checkCandidate(MappedCard target,Function<MappedCard,ChannelCard> verify) {
        try {
            return verify.apply(target);
        } catch (BizException | cn.lkx.kami.client.KamiException | IllegalStateException |
                 org.springframework.web.client.RestClientException ex) {
            if ((ex instanceof BizException biz && biz.getStatus()==429)
                    || (ex instanceof cn.lkx.kami.client.KamiException kami && kami.getStatus()==429))
                throw ex;
            log.warn("FIFO probe failed type={}",ex.getClass().getSimpleName());
            return null;
        }
    }

    private boolean eligible(long platform,long inventory,MappedCard card) {
        return !db.queryForList("SELECT p.id "+ELIGIBLE+" AND p.id=? AND i.id=?",
                card.provider(),card.usdValue(),platform,inventory).isEmpty();
    }

    private static boolean matchesPlan(ChannelCard checked,MappedCard target) {
        if (!available(checked)) return false;
        if (checked.usdValue()!=null && !checked.usdValue().equals(target.usdValue())) return false;
        String name=ProductNames.display(target.provider(),checked.productName());
        if ("GPT Plus".equals(name)) return target.usdValue()==20;
        for(int value:new int[]{100,200,500}) {
            if(name!=null && name.startsWith("GPT Pro"+value+"美元")) return target.usdValue()==value;
        }
        // For unrecognized provider labels the inventory denomination remains authoritative.
        return true;
    }

    private static boolean available(ChannelCard card) {
        return card!=null && "available".equalsIgnoreCase(card.status());
    }

    private void bind(long id,long inventory) {
        requireOne(db.update("UPDATE platform_cards SET inventory_id=?,active_inventory_id=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                            inventory,inventory,id));
    }

    private static void requireOne(int count) {
        if (count!=1) throw new BizException(409,"库存已变化，请重试");
    }
}
