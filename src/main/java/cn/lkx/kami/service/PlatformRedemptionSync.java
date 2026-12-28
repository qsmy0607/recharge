package cn.lkx.kami.service;

import cn.lkx.kami.provider.CharlesClient;
import cn.lkx.kami.support.CryptoService;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

@Component
public class PlatformRedemptionSync {
    private static final Logger log = LoggerFactory.getLogger(PlatformRedemptionSync.class);
    private static final int BATCH_SIZE = 200;
    private final JdbcTemplate db;
    private final CryptoService crypto;
    private final ObjectProvider<CharlesClient> clients;
    private final TransactionTemplate transactions;

    public PlatformRedemptionSync(JdbcTemplate db, CryptoService crypto, ObjectProvider<CharlesClient> clients,
                                  PlatformTransactionManager manager) {
        this.db = db;
        this.crypto = crypto;
        this.clients = clients;
        this.transactions = new TransactionTemplate(manager);
    }

    @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.client.KamiClient kami;
    @org.springframework.beans.factory.annotation.Autowired private cn.lkx.kami.support.RateLimitRegistry limits;
    private long kamiCursor;
    private final java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicBoolean running=new java.util.concurrent.atomic.AtomicBoolean();
    @jakarta.annotation.PreDestroy void shutdown(){worker.shutdownNow();}

    private record Card(long platformId, long inventoryId, String hash, byte[] encryptedCode) {}

    @Scheduled(fixedDelayString = "${kami.platform-redemption-sync.delay-ms:1800000}",
               initialDelayString = "${kami.platform-redemption-sync.initial-delay-ms:10000}")
    public void tick() {
        enqueue(this::scanCharles);
    }

    private void enqueue(Runnable work){
        if(!running.compareAndSet(false,true))return;
        worker.execute(()->{
            try{work.run();}
            catch(RuntimeException e){log.warn("Inventory check failed type={}",e.getClass().getSimpleName());}
            finally{running.set(false);}
        });
    }

    void scanCharles(){
        CharlesClient client = clients.getIfAvailable();
        if (client == null) return;
        try {
            scan(client);
        } catch (RuntimeException error) {
            log.warn("Platform card redemption sync will retry. Error type: {}", error.getClass().getSimpleName());
        }
    }

    private void scan(CharlesClient client) {
        long afterId = 0;
        Long lastId = db.queryForObject("SELECT COALESCE(MAX(id),0) FROM platform_cards", Long.class);
        while (afterId < lastId) {
            var cards = db.query("""
                    SELECT p.id,p.inventory_id,i.card_hash,i.card_enc
                    FROM platform_cards p JOIN card_inventory i ON i.id=p.active_inventory_id
                    LEFT JOIN platform_redemptions x ON x.platform_card_id=p.id
                    WHERE p.id>? AND p.id<=? AND i.provider='charles'
                      AND (x.platform_card_id IS NULL OR x.source='UNKNOWN' OR x.account_enc IS NULL)
                      AND (x.platform_card_id IS NOT NULL OR NOT EXISTS (
                          SELECT 1 FROM orders o WHERE o.card_hash=i.card_hash AND o.status='SUCCESS'))
                    ORDER BY p.id LIMIT ?
                    """, (rs, index) -> new Card(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getBytes(4)),
                    afterId, lastId, BATCH_SIZE);
            if (cards.isEmpty()) return;
            afterId = cards.get(cards.size() - 1).platformId();
            var requested = new HashMap<String, Card>();
            for (Card card : cards) {
                try {
                    requested.put(crypto.decrypt(card.encryptedCode()), card);
                } catch (RuntimeException error) {
                    log.warn("Could not decrypt inventory card {}", card.inventoryId());
                }
            }
            if (requested.isEmpty()) continue;
            JsonNode items;
            try {items=client.lookupCards(java.util.List.copyOf(requested.keySet()));}
            catch(RuntimeException ex){
                log.warn("Charles batch unavailable type={}",ex.getClass().getSimpleName());
                for(Card card:requested.values()) InventoryIssues.defer(card.inventoryId());
                continue;
            }
            if (!items.isArray()) throw new IllegalStateException("Invalid Charles batch lookup response");
            Set<String> seen = new HashSet<>();
            Set<String> duplicates = new HashSet<>();
            for (JsonNode item : items) {
                String code = item.path("card_key").asText();
                if (!seen.add(code)) duplicates.add(code);
            }
            for (JsonNode item : items) {
                String code = item.path("card_key").asText();
                if (!duplicates.contains(code) && requested.containsKey(code)) {
                    syncCard(requested.get(code), item);
                }
            }
        }
    }

    private void syncCard(Card card, JsonNode item) {
        JsonNode order = item.path("order");
        if(!order.isObject() && item.hasNonNull("local_order_no"))order=item;
        String orderNo = order.path("local_order_no").asText();
        String state=item.path("card_status").asText("").strip().toLowerCase(java.util.Locale.ROOT);
        boolean unused="unused".equals(state) && item.path("found").isBoolean() &&
                !item.path("found").booleanValue() && !item.hasNonNull("order") && !item.hasNonNull("local_order_no");
        String issue=classify(state,unused);
        if(issue!=null || unused)
            recordIssue(card,issue,orderNo,order.path("email").asText(""));
        // Only a matching local order can establish platform fulfillment.
        if (!item.path("found").isBoolean() || !item.path("found").booleanValue()
                || !"used".equals(item.path("card_status").asText())
                || !"success".equals(order.path("status").asText())
                || !orderNo.matches("[A-Za-z0-9_-]{1,64}")) return;

        String email = order.path("email").asText("").strip();
        byte[] account = email.isEmpty() || email.length() > 254 ? null : crypto.encrypt(email);
        LocalDateTime ordered = utc(order.path("created_at").asText());
        LocalDateTime finished = utc(order.path("finished_at").asText());
        transactions.executeWithoutResult(status -> {
            // Serialize with redemption and admin mapping changes, then recheck the binding.
            var bindings = db.queryForList("SELECT active_inventory_id FROM platform_cards WHERE id=? FOR UPDATE",
                    Long.class, card.platformId());
            if (!bindings.contains(card.inventoryId())) return;
            var local = db.queryForList("""
                    SELECT channel,upstream_order_id,upstream_order_no FROM orders WHERE card_hash=? FOR UPDATE
                    """, card.hash());
            boolean matches = local.stream().anyMatch(row ->
                    "charles".equalsIgnoreCase(String.valueOf(row.get("channel")))
                    && (orderNo.equals(row.get("upstream_order_id")) || orderNo.equals(row.get("upstream_order_no"))));
            if(!matches)return;
            String source="SITE";
            var existing = db.queryForList("""
                    SELECT upstream_order_no FROM platform_redemptions WHERE platform_card_id=?
                    """, String.class, card.platformId());
            if (!existing.isEmpty() && !existing.get(0).equals(orderNo)) return;
            if (existing.isEmpty()) {
                db.update("""
                        INSERT INTO platform_redemptions
                        (platform_card_id,source,account_enc,upstream_order_no,ordered_at,completed_at)
                        VALUES (?,?,?,?,?,?)
                        """, card.platformId(), source, account, orderNo, ordered, finished);
            } else {
                db.update("""
                        UPDATE platform_redemptions SET source=CASE WHEN source='UNKNOWN' THEN ? ELSE source END,
                          account_enc=COALESCE(?,account_enc),ordered_at=COALESCE(?,ordered_at),
                          completed_at=COALESCE(?,completed_at) WHERE platform_card_id=?
                        """, source, account, ordered, finished, card.platformId());
            }
            db.update("""
                    UPDATE platform_cards SET state='REDEEMED',updated_at=CURRENT_TIMESTAMP
                    WHERE id=? AND state IN ('ACTIVE','DISABLED')
                    """, card.platformId());
        });
    }

    static String classify(String raw,boolean unused){
        if(unused)return null;
        return switch(raw==null?"":raw.toLowerCase(java.util.Locale.ROOT)){
            case "expired" -> "EXPIRED";
            case "invalid","disabled","reclaimed","revoked","replaced","voided" -> "INVALID";
            case "used","success" -> "UNVERIFIED_USE";
            default -> null;
        };
    }

    // Re-lock the active pair after the network call. An order or a swap invalidates the scan.
    private void recordIssue(Card card,String kind,String number,String email){
        if(kind==null && db.queryForList("SELECT inventory_id FROM upstream_card_issues WHERE inventory_id=?",card.inventoryId()).isEmpty())return;
        transactions.executeWithoutResult(tx->{
            if(db.queryForList("SELECT id FROM platform_cards WHERE id=? AND active_inventory_id=? AND inventory_id=? AND state IN ('ACTIVE','DISABLED') FOR UPDATE",
                    card.platformId(),card.inventoryId(),card.inventoryId()).isEmpty())return;
            if(db.queryForList("SELECT id FROM card_inventory WHERE id=? AND card_hash=? FOR UPDATE",card.inventoryId(),card.hash()).isEmpty())return;
            if(!db.queryForList("SELECT id FROM orders WHERE card_hash=? FOR UPDATE",card.hash()).isEmpty()
                    || !db.queryForList("SELECT platform_card_id FROM platform_redemptions WHERE platform_card_id=? FOR UPDATE",card.platformId()).isEmpty())return;
            InventoryIssues.record(db,card.inventoryId(),kind,number,
                    email==null||email.isBlank()||email.length()>254?null:crypto.encrypt(email));
        });
    }

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private cn.lkx.kami.provider.EasySubClient easySub;
    private long easyCursor;
    private volatile long nextEasyScan;

    void scanEasySub(){
        if(easySub==null || !easySub.hasBatchKey())return;
        var cards=db.query("""
            SELECT p.id,i.id,i.card_hash,i.card_enc FROM platform_cards p
            JOIN card_inventory i ON i.id=p.active_inventory_id
            WHERE p.id>? AND i.provider='easysub' AND p.state='ACTIVE'
            AND NOT EXISTS(SELECT 1 FROM orders o WHERE o.card_hash=i.card_hash)
            AND NOT EXISTS(SELECT 1 FROM platform_redemptions x WHERE x.platform_card_id=p.id)
            ORDER BY p.id LIMIT 100
            """,(rs,n)->new Card(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getBytes(4)),easyCursor);
        if(!cards.isEmpty()){
            var states=easySub.stock(cards.stream().map(c->crypto.decrypt(c.encryptedCode())).toList());
            for(int i=0;i<cards.size();i++){
                var card=cards.get(i);
                String state=states.get(i).status();
                String issue=classify(state,false);
                if(issue!=null || "available".equals(state))recordIssue(card,issue,null,null);
                easyCursor=card.platformId();
            }
        }
        if(cards.size()<100){easyCursor=0;nextEasyScan=System.currentTimeMillis()+1800000L;}
    }

    private volatile long nextKamiScan;
    @Scheduled(fixedDelayString="${kami.stock-check.batch-ms:60000}",initialDelayString="${kami.stock-check.initial-ms:35000}")
    public void kamiTick(){
        boolean checkEasy=easySub!=null && System.currentTimeMillis()>=nextEasyScan;
        if(checkEasy || System.currentTimeMillis()>=nextKamiScan)enqueue(()->{
            try { if(System.currentTimeMillis()>=nextKamiScan)scanKami(); }
            finally { if(checkEasy)scanEasySub(); }
        });
    }

    void scanKami(){
        var cards=db.query("""
            SELECT p.id,i.id,i.card_hash,i.card_enc FROM platform_cards p
            JOIN card_inventory i ON i.id=p.active_inventory_id
            WHERE p.id>? AND i.provider='kami' AND p.state IN ('ACTIVE','DISABLED')
            AND NOT EXISTS(SELECT 1 FROM upstream_card_issues u WHERE u.inventory_id=i.id AND u.issue_kind='UPSTREAM_SUCCESS')
            AND NOT EXISTS(SELECT 1 FROM orders o WHERE o.card_hash=i.card_hash)
            AND NOT EXISTS(SELECT 1 FROM platform_redemptions x WHERE x.platform_card_id=p.id)
            ORDER BY p.id LIMIT 10
            """,(rs,n)->new Card(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getBytes(4)),kamiCursor);
        for(Card card:cards){
            if(!limits.tryAcquire(cn.lkx.kami.support.RateLimitRegistry.CARD_QUERY))return;
            kamiCursor=card.platformId();
            try{
                var result=kami.queryCard(crypto.decrypt(card.encryptedCode()));
                if(result==null || result.voucher()==null)continue;
                var order=result.order();
                if(InventoryIssues.hasKamiSuccess(order)){
                    transactions.executeWithoutResult(tx->InventoryIssues.confirmKami(db,crypto,card.inventoryId(),card.hash(),order));
                    continue;
                }
                String state=order==null?result.voucher().status():order.status();
                boolean unused=order==null && "available".equalsIgnoreCase(state);
                String kind=classify(state,unused);
                if(unused || kind!=null)recordIssue(card,kind,order==null?null:order.orderNo(),order==null?null:order.emailMasked());
            }catch(RuntimeException e){InventoryIssues.defer(card.inventoryId());log.warn("Kami inventory check deferred id={} type={}",card.inventoryId(),e.getClass().getSimpleName());}
        }
        if(cards.size()<10){kamiCursor=0;nextKamiScan=System.currentTimeMillis()+1800000L;}
    }

    private static LocalDateTime utc(String value) {
        try {
            return OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }
}
