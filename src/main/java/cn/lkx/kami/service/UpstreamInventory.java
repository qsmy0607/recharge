package cn.lkx.kami.service;

import cn.lkx.kami.client.KamiClient;
import cn.lkx.kami.provider.*;
import cn.lkx.kami.support.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.time.*;

@Service
public class UpstreamInventory {
    private final JdbcTemplate db;
    private final CryptoService crypto;
    private final ChannelRegistry channels;
    private final KamiClient kami;
    private final RateLimitRegistry limits;
    private final TransactionTemplate tx;

    public UpstreamInventory(JdbcTemplate db,CryptoService crypto,ChannelRegistry channels,
            KamiClient kami,RateLimitRegistry limits,org.springframework.transaction.PlatformTransactionManager manager){
        this.db=db;this.crypto=crypto;this.channels=channels;this.kami=kami;this.limits=limits;
        tx=new TransactionTemplate(manager);
    }

    public record Filter(int page,int pageSize,String state,Integer usd,String provider,
                         String issue,String archive,String query,LocalDate start,LocalDate end){}
    public record Result(List<Map<String,Object>> items,long total,int page,int pageSize,Map<String,Long> counts){}

    // Select one current or latest historical mapping per physical upstream card.
    private static final String SOURCE="""
        FROM card_inventory i
        LEFT JOIN inventory_denominations d ON d.inventory_id=i.id
        LEFT JOIN inventory_archives a ON a.inventory_id=i.id
        LEFT JOIN card_inventory_meta m ON m.inventory_id=i.id
        LEFT JOIN upstream_card_issues u ON u.inventory_id=i.id
        LEFT JOIN platform_cards p ON p.id=(SELECT MAX(pc.id) FROM platform_cards pc WHERE pc.inventory_id=i.id)
        LEFT JOIN platform_redemptions x ON x.platform_card_id=p.id
        LEFT JOIN orders o ON o.id=(SELECT MAX(ro.id) FROM orders ro WHERE ro.card_hash=i.card_hash)
        """;
    private static final String STATUS="""
        CASE WHEN o.status='SUCCESS' OR x.source='SITE' THEN 'SITE'
             WHEN u.issue_kind='UPSTREAM_SUCCESS' OR x.source='UPSTREAM' THEN 'UPSTREAM'
             WHEN x.source='UNKNOWN' OR u.issue_kind='UNVERIFIED_USE' THEN 'UNVERIFIED_USE'
             WHEN p.state='REDEEMED' OR m.email_enc IS NOT NULL THEN 'REDEEMED'
             WHEN o.status IN ('MANUAL_REVIEW','UPDATE_REQUIRED','SUBMIT_UNKNOWN') THEN 'REVIEW'
             WHEN o.status='FAILED' THEN 'FAILED'
             WHEN o.id IS NOT NULL THEN 'PROCESSING'
             WHEN u.issue_kind IS NOT NULL THEN u.issue_kind
             WHEN m.deleted=TRUE AND a.inventory_id IS NULL THEN 'INVALID'
             WHEN p.state IN ('ACTIVE','DISABLED') THEN 'BOUND'
             ELSE 'FREE' END
        """;
    private static final String GROUPING="""
        CASE WHEN detail IN ('SITE','REDEEMED','UPSTREAM') THEN 'USED'
             WHEN detail IN ('FREE','BOUND','PROCESSING') THEN 'UNUSED'
             ELSE 'ISSUES' END
        """;
    private static final String FIELDS="""
        i.id,i.masked,i.provider,i.created_at,d.usd_value,a.created_at archived_at,
        p.id platform_id,p.masked platform_masked,p.state platform_state,
        """;
    private static boolean selected(String value){return value!=null&&!value.isBlank()&&!"ALL".equals(value);}
    private static LocalDateTime utc(LocalDate date){
        return date.atStartOfDay(ZoneId.of("Asia/Shanghai")).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    @org.springframework.transaction.annotation.Transactional(readOnly=true)
    public Result list(Filter f){
        AdminCardQueries.validatePage(f.page(),f.pageSize());
        String where=" WHERE 1=1";
        List<Object> args=new ArrayList<>();
        if(f.usd()!=null){where+=" AND d.usd_value=?";args.add(f.usd());}
        if(selected(f.provider())){where+=" AND i.provider=?";args.add(f.provider());}
        if(selected(f.archive()))where+="HISTORY".equals(f.archive())?" AND a.inventory_id IS NOT NULL":" AND a.inventory_id IS NULL";
        if(f.start()!=null && f.end()!=null && f.end().isBefore(f.start()))throw new BizException(422,"结束日期不能早于开始日期");
        if(f.start()!=null){where+=" AND i.created_at>=?";args.add(utc(f.start()));}
        if(f.end()!=null){where+=" AND i.created_at<?";args.add(utc(f.end().plusDays(1)));}
        if(f.query()!=null && !f.query().isBlank()){
            String q=f.query().strip();
            if(q.length()>64)throw new BizException(422,"搜索内容过长");
            if(q.length()<=4){
                where+=" AND (i.card_hash=? OR RIGHT(i.masked,?)=?)";
                args.add(crypto.fingerprint(q));args.add(q.length());args.add(q);
            }else{
                where+=" AND (i.card_hash=? OR i.masked=?)";args.add(crypto.fingerprint(q));args.add(q);
            }
        }
        String base=" FROM (SELECT "+FIELDS+STATUS+" AS detail "+SOURCE+where+") cards WHERE 1=1";
        if(selected(f.issue())){base+=" AND detail=?";args.add(f.issue());}
        var counts=new LinkedHashMap<String,Long>();
        for(String key:List.of("ALL","USED","UNUSED","ISSUES"))counts.put(key,0L);
        db.query("SELECT "+GROUPING+" AS category,COUNT(*) AS amount"+base+" GROUP BY category",rs->{
            counts.put(rs.getString(1),rs.getLong(2));
            counts.merge("ALL",rs.getLong(2),Long::sum);
        },args.toArray());
        String state=selected(f.state())?f.state():"ALL";
        if(!counts.containsKey(state))throw new BizException(422,"未知状态");
        if(!state.equals("ALL")){base+=" AND "+GROUPING+"=?";args.add(state);}
        long total=counts.get(state);
        int size=f.pageSize(),page=(int)Math.min(f.page(),Math.max(1,(total+size-1)/size));
        args.add(size);args.add((page-1)*size);
        return new Result(db.queryForList("SELECT *"+base+" ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",args.toArray()),total,page,size,counts);
    }

    public Map<String,Object> detail(long id){
        var rows=db.queryForList("SELECT "+FIELDS+STATUS+"""
             AS detail,a.reason archive_reason,u.discovered_at,u.checked_at,
             COALESCE(o.upstream_order_no,x.upstream_order_no,u.upstream_order_no) upstream_no,
             u.account_enc issue_email,o.email_masked account,COALESCE(x.completed_at,CASE WHEN o.status='SUCCESS' THEN o.updated_at END) completed_at
             """+SOURCE+" WHERE i.id=?",id);
        if(rows.isEmpty())throw new BizException(404,"上游卡不存在");
        var data=rows.get(0);
        Object encrypted=data.remove("issue_email");
        if("UPSTREAM".equals(data.get("detail")) && encrypted instanceof byte[] bytes)
            data.put("account",crypto.decrypt(bytes));
        Object email=data.get("account");
        if(email instanceof String value){
            int at=value.lastIndexOf('@');
            data.put("account",at>0?value.substring(0,1)+"***"+value.substring(at):"***");
        }
        data.put("history",db.queryForList("""
            SELECT p.masked,e.action,e.created_at FROM platform_cards p JOIN platform_card_events e ON e.card_id=p.id
            WHERE p.inventory_id=? ORDER BY e.created_at DESC LIMIT 30
            """,id));
        return data;
    }

    public String check(long id){
        var rows=db.queryForList("SELECT provider,card_enc,card_hash FROM card_inventory WHERE id=?",id);
        if(rows.isEmpty())throw new BizException(404,"上游卡不存在");
        var row=rows.get(0);
        String code=crypto.decrypt((byte[])row.get("card_enc"));
        String provider=(String)row.get("provider");
        if(!limits.tryAcquire(RateLimitRegistry.CARD_QUERY))throw new BizException(429,"核验频率过高，请稍后再试");
        String state;
        try{
            if("kami".equals(provider)){
                var response=kami.queryCard(code);
                var linked=response.order();
                if(InventoryIssues.hasKamiSuccess(linked)){
                    return tx.execute(status->InventoryIssues.confirmKami(db,crypto,id,(String)row.get("card_hash"),linked));
                }
                state=linked!=null?linked.status():response.voucher().status();
                if(response.order()!=null && "available".equals(state))state="unknown";
            }else{
                var client=channels.get(ChannelSelection.parse(provider));
                if(client instanceof EasySubClient easy)state=easy.stock(List.of(code)).get(0).status();
                else if(client instanceof CharlesClient charles){
                    var items=charles.lookupCards(List.of(code));
                    var item=items.path(0);
                    if(!items.isArray()||items.size()!=1||!code.equals(item.path("card_key").asText()))
                        throw new BizException(409,"核验结果不匹配");
                    state=item.path("card_status").asText("").strip().toLowerCase(Locale.ROOT);
                    if("unused".equals(state)||"available".equals(state)){
                        state=item.path("found").isBoolean()&&!item.path("found").booleanValue()
                                &&!item.hasNonNull("order")&&!item.hasNonNull("local_order_no")?"available":"unknown";
                    }
                }else state=client.verifyCard(code).status();
            }
        }catch(BizException e){throw e;}
        catch(RuntimeException e){throw new BizException(503,"渠道核验暂不可用，已保留原状态");}
        boolean available="available".equalsIgnoreCase(state);
        String issue=PlatformRedemptionSync.classify(state,available);
        if(!available && issue==null)throw new BizException(409,"上游状态未确认，已保留原记录");
        return tx.execute(status->{
            if(db.queryForList("SELECT id FROM card_inventory WHERE id=? AND card_hash=? FOR UPDATE",id,row.get("card_hash")).isEmpty())
                throw new BizException(409,"库存发生变化，请刷新");
            boolean history=!db.queryForList("SELECT id FROM orders WHERE card_hash=?",row.get("card_hash")).isEmpty()
                || !db.queryForList("SELECT inventory_id FROM inventory_archives WHERE inventory_id=?",id).isEmpty()
                || !db.queryForList("SELECT p.id FROM platform_cards p JOIN platform_redemptions x ON x.platform_card_id=p.id WHERE p.inventory_id=?",id).isEmpty();
            if(!history){
                if(!db.queryForList("SELECT inventory_id FROM upstream_card_issues WHERE inventory_id=? AND (issue_kind='UNVERIFIED_USE' OR upstream_order_no IS NOT NULL) FOR UPDATE",id).isEmpty())
                    return "存在上游使用记录，已保留原状态，请人工核验";
                InventoryIssues.record(db,id,issue,null,null);
            }
            if("UNVERIFIED_USE".equals(issue))return "上游仅确认已使用，缺少可核对的成功订单，保留待核验";
            String result=available?"上游返回可用":"EXPIRED".equals(issue)?"上游已过期":"INVALID".equals(issue)?"上游已失效":"上游已使用";
            return result+(history?"，历史记录保持不变":"，已核验");
        });
    }
}
