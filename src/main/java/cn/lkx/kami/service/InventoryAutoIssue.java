package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiException;
import cn.lkx.kami.support.BizException;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class InventoryAutoIssue {
    private static final org.slf4j.Logger log=LoggerFactory.getLogger(InventoryAutoIssue.class);
    private final JdbcTemplate db;
    private final PlatformCards cards;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final AtomicBoolean running=new AtomicBoolean();
    private final Map<Long,Long> retryAfter=new HashMap<>();
    private long cursor;

    public InventoryAutoIssue(JdbcTemplate db,PlatformCards cards){
        this.db=db;
        this.cards=cards;
    }

    @PreDestroy void close(){worker.shutdownNow();}

    @Scheduled(initialDelay=30000,fixedDelay=30000)
    public void schedule(){
        if(!running.compareAndSet(false,true))return;
        worker.execute(()->{
            try{scan();}
            catch(RuntimeException e){log.warn("Auto issue scan unavailable type={}",e.getClass().getSimpleName());}
            finally{running.set(false);}
        });
    }

    // Only never-issued inventory is eligible. The issuer rechecks under an inventory row lock.
    void scan(){
        long now=System.currentTimeMillis();
        retryAfter.values().removeIf(t->t<=now);
        var ids=db.queryForList("""
            SELECT i.id FROM card_inventory i
            JOIN inventory_denominations d ON d.inventory_id=i.id
            WHERE i.id>? AND i.provider IN ('kami','charles','easysub','liuli')
              AND d.usd_value IN (20,100,200,500)
              AND NOT EXISTS(SELECT 1 FROM platform_cards p WHERE p.inventory_id=i.id)
              AND NOT EXISTS(SELECT 1 FROM orders o WHERE o.card_hash=i.card_hash)
              AND NOT EXISTS(SELECT 1 FROM inventory_archives a WHERE a.inventory_id=i.id)
              AND NOT EXISTS(SELECT 1 FROM upstream_card_issues u WHERE u.inventory_id=i.id)
              AND NOT EXISTS(SELECT 1 FROM card_inventory_meta m WHERE m.inventory_id=i.id
                             AND (m.deleted=TRUE OR m.email_enc IS NOT NULL))
            ORDER BY i.id LIMIT 200
            """,Long.class,cursor);
        int attempted=0;
        for(Long id:ids){
            if(attempted>=10 || Thread.currentThread().isInterrupted())return;
            cursor=id;
            if(retryAfter.containsKey(id))continue;
            attempted++;
            try{
                if(cards.autoIssue(id,"system"))log.info("Auto issue completed inventory={}",id);
            }catch(RuntimeException e){
                int status=e instanceof BizException b?b.getStatus():e instanceof KamiException k?k.getStatus():0;
                long delay=status==429?60000L:status==0||status>=500?120000L:1800000L;
                retryAfter.put(id,System.currentTimeMillis()+delay);
                log.warn("Auto issue deferred inventory={} status={} type={}",id,status,e.getClass().getSimpleName());
            }
        }
        if(ids.size()<200)cursor=0;
    }
}
