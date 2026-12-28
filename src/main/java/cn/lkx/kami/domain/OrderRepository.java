package cn.lkx.kami.domain;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 订单持久化。
 *
 * <p>时间一律以 UTC 的 LocalDateTime 与 MySQL DATETIME 互通 —— DATETIME 没有时区，
 * 用 LocalDateTime 显式换算比 Timestamp 少一层隐式转换，不受 JVM / 容器时区影响。
 */
@Repository
public class OrderRepository {

    private static final String COLUMNS = "id, order_no, card_hash, channel, card_enc, session_enc, product_name, "
            + "email_masked, status, kami_order_id, upstream_order_id, kami_order_no, upstream_order_no, confirmation, queue_state, "
            + "attempts, last_error, next_poll_at, created_at, updated_at, usd_value, kami_auto_retry_count, "
            + "kami_verified_order_id, kami_verified_by, kami_verified_at, kami_auto_reconcile_at";

    private static final String INSERT_SQL = "INSERT INTO orders (order_no, card_hash, channel, card_enc, session_enc, "
            + "product_name, email_masked, status, kami_order_id, upstream_order_id, kami_order_no, upstream_order_no, "
            + "confirmation, queue_state, attempts, last_error, next_poll_at, created_at, updated_at, usd_value, kami_auto_retry_count) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    private final JdbcTemplate jdbc;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private cn.lkx.kami.service.RechargeHistory rechargeHistory;

    private final RowMapper<Order> mapper = (rs, rowNum) -> {
        Order o = new Order();
        o.setId(rs.getLong("id"));
        o.setOrderNo(rs.getString("order_no"));
        o.setCardHash(rs.getString("card_hash"));
        o.setProvider(rs.getString("channel"));
        o.setUsdValue(rs.getObject("usd_value", Integer.class));
        o.setCardEnc(rs.getBytes("card_enc"));
        o.setSessionEnc(rs.getBytes("session_enc"));
        o.setProductName(rs.getString("product_name"));
        o.setEmailMasked(rs.getString("email_masked"));
        o.setStatus(OrderStatus.valueOf(rs.getString("status")));
        long kamiId = rs.getLong("kami_order_id");
        o.setKamiOrderId(rs.wasNull() ? null : kamiId);
        o.setKamiOrderNo(rs.getString("kami_order_no"));
        o.setUpstreamOrderId(rs.getString("upstream_order_id"));
        o.setUpstreamOrderNo(rs.getString("upstream_order_no"));
        o.setConfirmation(rs.getString("confirmation"));
        o.setQueueState(rs.getString("queue_state"));
        o.setAttempts(rs.getInt("attempts"));
        o.setKamiAutoRetryCount(rs.getInt("kami_auto_retry_count"));
        long verifiedId=rs.getLong("kami_verified_order_id");
        o.setKamiVerifiedOrderId(rs.wasNull()?null:verifiedId);
        o.setKamiVerifiedBy(rs.getString("kami_verified_by"));
        o.setKamiVerifiedAt(toInstant(rs.getObject("kami_verified_at", LocalDateTime.class)));
        o.setKamiAutoReconcileAt(toInstant(rs.getObject("kami_auto_reconcile_at", LocalDateTime.class)));
        o.setLastError(rs.getString("last_error"));
        o.setNextPollAt(toInstant(rs.getObject("next_poll_at", LocalDateTime.class)));
        o.setCreatedAt(toInstant(rs.getObject("created_at", LocalDateTime.class)));
        o.setUpdatedAt(toInstant(rs.getObject("updated_at", LocalDateTime.class)));
        return o;
    };

    public OrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Order> findByCardHash(String cardHash) {
        List<Order> list = jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE card_hash = ?", mapper, cardHash);
        return list.stream().findFirst();
    }

    public Optional<Order> findByOrderNo(String orderNo) {
        List<Order> list = jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE order_no = ?", mapper, orderNo);
        return list.stream().findFirst();
    }

    @org.springframework.transaction.annotation.Transactional
    public void updateCharles(long id, OrderStatus status, String no, String email) {
        updateChannel(id,status,no,email,"charles");
    }

    // After acceptance replace the encrypted precheck payload with the short-lived query token.
    public void acceptEasySub(long id,String no,byte[] encryptedToken){
        jdbc.update("""
            UPDATE orders SET status='PROCESSING',upstream_order_id=?,upstream_order_no=?,session_enc=?,
                next_poll_at=?,updated_at=?,last_error=NULL
            WHERE id=? AND channel='easysub' AND status='SUBMIT_UNKNOWN' AND upstream_order_id IS NULL
            """,no,no,encryptedToken,toUtc(Instant.now().plusSeconds(10)),toUtc(Instant.now()),id);
    }

    // Persist the prepared liuli taskId immediately so confirm/query can resume without re-sending session.
    public void recordLiuliTask(long id, String taskId) {
        jdbc.update("""
            UPDATE orders SET status='RESERVED',upstream_order_id=?,upstream_order_no=?,session_enc=NULL,
                next_poll_at=?,updated_at=?,last_error=NULL
            WHERE id=? AND channel='liuli' AND status='SUBMIT_UNKNOWN' AND upstream_order_id IS NULL
            """, taskId, taskId, toUtc(Instant.now().plusSeconds(10)), toUtc(Instant.now()), id);
    }

    @org.springframework.transaction.annotation.Transactional
    public void updateChannel(long id, OrderStatus status, String no, String email,String channel) {
        int changed=jdbc.update("UPDATE orders SET status=?,upstream_order_id=COALESCE(?,upstream_order_id),upstream_order_no=COALESCE(?,upstream_order_no),email_masked=COALESCE(?,email_masked),last_error=NULL,next_poll_at=?,updated_at=? WHERE id=? AND channel=? AND status NOT IN ('SUCCESS','FAILED','MANUAL_REVIEW','UPDATE_REQUIRED')",
            status.name(),no,no,email,toUtc(Instant.now().plusSeconds(10)),toUtc(Instant.now()),id,channel);
        clearSensitive(id);
        if(changed>0 && status==OrderStatus.SUCCESS && rechargeHistory!=null)rechargeHistory.succeeded(id);
    }

    public boolean rotateOrderNo(long id, String expected, String replacement) {
        return jdbc.update("UPDATE orders SET order_no=?, updated_at=? WHERE id=? AND order_no=?",
                replacement, toUtc(Instant.now()), id, expected) == 1;
    }

    /**
     * 插入订单。card_hash 上有唯一索引，并发重复提交会抛 DuplicateKeyException，
     * 由上层捕获后回读原订单 —— 这是幂等的第一道闸门。
     */
    public void insert(Order o) throws DuplicateKeyException {
        KeyHolder holder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(INSERT_SQL, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, o.getOrderNo());
            ps.setString(2, o.getCardHash());
            ps.setString(3, o.getProvider() == null ? "kami" : o.getProvider());
            ps.setBytes(4, o.getCardEnc());
            ps.setBytes(5, o.getSessionEnc());
            ps.setString(6, o.getProductName());
            ps.setString(7, o.getEmailMasked());
            ps.setString(8, o.getStatus().name());
            if (o.getKamiOrderId() == null) {
                ps.setNull(9, java.sql.Types.BIGINT);
            } else {
                ps.setLong(9, o.getKamiOrderId());
            }
            ps.setString(10, o.getUpstreamOrderId());
            ps.setString(11, o.getKamiOrderNo());
            ps.setString(12, o.getUpstreamOrderNo());
            ps.setString(13, o.getConfirmation());
            ps.setString(14, o.getQueueState());
            ps.setInt(15, o.getAttempts());
            ps.setString(16, o.getLastError());
            ps.setObject(17, toUtc(o.getNextPollAt()));
            ps.setObject(18, toUtc(o.getCreatedAt()));
            ps.setObject(19, toUtc(o.getUpdatedAt()));
            ps.setObject(20, o.getUsdValue(), java.sql.Types.INTEGER);
            ps.setInt(21, o.getKamiAutoRetryCount());
            return ps;
        }, holder);
        Number key = holder.getKey();
        if (key != null) {
            o.setId(key.longValue());
        }
    }

    /** 用上游返回的订单快照覆盖本地状态。 */
    @org.springframework.transaction.annotation.Transactional
    public void updateFromUpstream(long id, OrderStatus status, Long kamiOrderId, String kamiOrderNo,
                                   String emailMasked, String confirmation, String queueState,
                                   String lastError, Instant nextPollAt, int attempts) {
        int changed=jdbc.update("UPDATE orders SET status=?, kami_order_id=COALESCE(?, kami_order_id), "
                        + "upstream_order_id=COALESCE(?, upstream_order_id), "
                        + "kami_order_no=COALESCE(?, kami_order_no), upstream_order_no=COALESCE(?, upstream_order_no), email_masked=COALESCE(?, email_masked), "
                        + "confirmation=?, queue_state=?, last_error=?, next_poll_at=?, attempts=?, updated_at=? "
                        + "WHERE id=? AND status NOT IN ('SUCCESS','FAILED','MANUAL_REVIEW','UPDATE_REQUIRED')",
                status.name(), kamiOrderId, kamiOrderId == null ? null : String.valueOf(kamiOrderId), kamiOrderNo, kamiOrderNo, emailMasked, confirmation, queueState,
                truncate(lastError, 250), toUtc(nextPollAt), attempts, toUtc(Instant.now()), id);
        if(changed>0 && status==OrderStatus.SUCCESS && rechargeHistory!=null)rechargeHistory.succeeded(id);
    }

    /** 独立提交领取结果，外部请求绝不能处于此事务内。 */
    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public boolean claimSubmission(long id, Instant nextPollAt) {
        boolean claimed=jdbc.update("UPDATE orders SET status=?, next_poll_at=?, updated_at=? WHERE id=? AND status=?",
                OrderStatus.SUBMIT_UNKNOWN.name(), toUtc(nextPollAt), toUtc(Instant.now()), id,
                OrderStatus.PENDING_SUBMIT.name()) == 1;
        if(claimed && rechargeHistory!=null)rechargeHistory.submitted(id);
        return claimed;
    }

    // Claim the single retry directly in unknown state. Never release the original card.
    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public boolean claimSameCardRetry(Order original,long failedId,Instant nextPoll) {
        return jdbc.update("""
            UPDATE orders SET status='SUBMIT_UNKNOWN',kami_auto_retry_count=1,
                kami_order_id=NULL,kami_order_no=NULL,upstream_order_id=NULL,upstream_order_no=NULL,
                confirmation=NULL,queue_state=NULL,attempts=0,next_poll_at=?,updated_at=?,last_error=?
            WHERE id=? AND channel='kami' AND card_hash=? AND kami_auto_retry_count=0
              AND session_enc IS NOT NULL AND status=? AND attempts=?
              AND (kami_order_id IS NULL OR kami_order_id=?)
              AND (upstream_order_id IS NULL OR upstream_order_id=?)
            """,toUtc(nextPoll),toUtc(Instant.now()),"同卡重试，原失败订单 "+failedId,
                original.getId(),original.getCardHash(),original.getStatus().name(),original.getAttempts(),
                failedId,String.valueOf(failedId))==1;
    }

    public Instant submissionTime(long id) {
        return rechargeHistory == null ? null : rechargeHistory.submittedAt(id).orElse(null);
    }

    /** 确认和排队也先持久化未知状态，防止并发重发同一操作。 */
    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public boolean claimOperation(long id, OrderStatus expected, Instant nextPollAt) {
        return jdbc.update("UPDATE orders SET status=?, next_poll_at=?, updated_at=? WHERE id=? AND status=?",
                OrderStatus.SUBMIT_UNKNOWN.name(), toUtc(nextPollAt), toUtc(Instant.now()), id, expected.name()) == 1;
    }

    /** 仅推进下次轮询时间与错误信息，不改状态。 */
    public void touch(long id, Instant nextPollAt, String lastError, int attempts) {
        jdbc.update("UPDATE orders SET next_poll_at=?, last_error=?, attempts=?, updated_at=? WHERE id=? AND status NOT IN ('SUCCESS','FAILED','MANUAL_REVIEW','UPDATE_REQUIRED')",
                toUtc(nextPollAt), truncate(lastError, 250), attempts, toUtc(Instant.now()), id);
    }

    @org.springframework.transaction.annotation.Transactional
    public void updateStatus(long id, OrderStatus status, String lastError, Instant nextPollAt) {
        int changed=jdbc.update("UPDATE orders SET status=?, last_error=?, next_poll_at=?, updated_at=? WHERE id=? "
                        + "AND status NOT IN ('SUCCESS','FAILED','MANUAL_REVIEW','UPDATE_REQUIRED')",
                status.name(), truncate(lastError, 250), toUtc(nextPollAt), toUtc(Instant.now()), id);
        if(changed>0 && status==OrderStatus.SUCCESS && rechargeHistory!=null)rechargeHistory.succeeded(id);
    }

    @org.springframework.transaction.annotation.Transactional
    public boolean confirmKamiSuccess(long id, OrderStatus expected, long upstreamId, String upstreamOrderNo,
                                      byte[] accountEnc, String actor, Instant upstreamCompletedAt, Instant verifiedAt) {
        var mapped = jdbc.queryForList("""
                SELECT platform_card_id FROM order_recharge_details
                WHERE order_id=? AND platform_card_id IS NOT NULL
                """, Long.class, id);
        Long platformCardId=mapped.stream().findFirst().orElse(null);
        if(platformCardId==null){
            var inventory=jdbc.queryForList(
                    "SELECT id FROM card_inventory WHERE card_hash=(SELECT card_hash FROM orders WHERE id=?)",
                    Long.class,id);
            if(!inventory.isEmpty()){
                var active=jdbc.queryForList("SELECT id FROM platform_cards WHERE active_inventory_id=?",
                        Long.class,inventory.get(0));
                platformCardId=active.stream().findFirst().orElse(null);
            }
        }
        if(platformCardId==null)throw new cn.lkx.kami.support.BizException(409,"本站订单未关联可更新的平台卡");
        var platformState=jdbc.queryForList("SELECT state FROM platform_cards WHERE id=?",String.class,platformCardId);
        if(platformState.isEmpty()||"REVOKED".equals(platformState.get(0))){
            throw new cn.lkx.kami.support.BizException(409,"关联平台卡已注销或不存在，状态未修改");
        }
        int changed=jdbc.update("""
                UPDATE orders SET status='SUCCESS',kami_order_id=?,upstream_order_id=?,kami_order_no=COALESCE(?,kami_order_no),
                  upstream_order_no=COALESCE(?,upstream_order_no),kami_verified_order_id=?,
                  kami_verified_by=?,kami_verified_at=?,last_error='管理员已核实 Kami 成功订单',
                  next_poll_at=?,updated_at=?
                WHERE id=? AND channel='kami' AND status=?
                """, upstreamId, Long.toString(upstreamId), upstreamOrderNo, upstreamOrderNo,
                upstreamId, actor, toUtc(verifiedAt),
                toUtc(verifiedAt), toUtc(verifiedAt), id, expected.name());
        if (changed == 1) {
            if (rechargeHistory != null) rechargeHistory.succeeded(id, upstreamCompletedAt);
            jdbc.update("UPDATE platform_cards SET state='REDEEMED',updated_at=CURRENT_TIMESTAMP WHERE id=? AND state IN ('ACTIVE','DISABLED')",platformCardId);
            jdbc.update("""
                    INSERT INTO platform_redemptions(platform_card_id,source,account_enc,upstream_order_no,completed_at)
                    VALUES(?,'UPSTREAM',?,?,?)
                    ON DUPLICATE KEY UPDATE source='UPSTREAM',account_enc=VALUES(account_enc),
                      upstream_order_no=VALUES(upstream_order_no),completed_at=VALUES(completed_at)
                    """,platformCardId,accountEnc,upstreamOrderNo,toUtc(upstreamCompletedAt));
            clearSensitive(id);
        }
        return changed == 1;
    }

    public List<Order> findDueKamiReconciliation(Instant now, int limit) {
        return jdbc.query("SELECT " + COLUMNS + " " + """
                FROM orders WHERE channel='kami' AND status IN ('FAILED','MANUAL_REVIEW')
                  AND (kami_auto_reconcile_at IS NULL OR kami_auto_reconcile_at<=?)
                ORDER BY COALESCE(kami_auto_reconcile_at,updated_at),id LIMIT ?
                """, mapper, toUtc(now), limit);
    }

    public boolean claimKamiReconciliation(long id, Instant nextCheck) {
        Instant now=Instant.now();
        return jdbc.update("""
                UPDATE orders SET kami_auto_reconcile_at=?,updated_at=updated_at
                WHERE id=? AND channel='kami' AND status IN ('FAILED','MANUAL_REVIEW')
                  AND (kami_auto_reconcile_at IS NULL OR kami_auto_reconcile_at<=?)
                """,toUtc(nextCheck),id,toUtc(now))==1;
    }

    /** 进入终态后立即抹掉 Session，减少泄露面。 */
    public void clearSensitive(long id) {
        jdbc.update("UPDATE orders SET session_enc=NULL WHERE id=? "
                        + "AND status IN ('SUCCESS','FAILED','MANUAL_REVIEW','UPDATE_REQUIRED')", id);
    }

    public List<Order> findDue(Collection<OrderStatus> statuses, Instant now, int limit) {
        String in = statuses.stream().map(s -> "?").collect(Collectors.joining(","));
        String sql = "SELECT " + COLUMNS + " FROM orders WHERE status IN (" + in
                + ") AND next_poll_at <= ? ORDER BY next_poll_at LIMIT ?";
        List<Object> args = new ArrayList<>();
        statuses.forEach(s -> args.add(s.name()));
        args.add(toUtc(now));
        args.add(limit);
        return jdbc.query(sql, mapper, args.toArray());
    }

    public List<Order> listByStatusPage(OrderStatus status,int limit,int offset){return jdbc.query("SELECT "+COLUMNS+" FROM orders WHERE status=? ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?",mapper,status.name(),limit,offset);}

    public List<Order> listByStatus(OrderStatus status, int limit) {
        return jdbc.query("SELECT " + COLUMNS + " FROM orders WHERE status = ? "
                + "ORDER BY updated_at DESC LIMIT ?", mapper, status.name(), limit);
    }

    public long countByStatus(OrderStatus status) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE status = ?", Long.class, status.name());
        return n == null ? 0L : n;
    }

    private static LocalDateTime toUtc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant toInstant(LocalDateTime time) {
        return time == null ? null : time.toInstant(ZoneOffset.UTC);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
