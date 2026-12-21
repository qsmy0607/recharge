package cn.lkx.kami.web;

import cn.lkx.kami.support.BizException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/console/gateway")
public class GatewayController {
    private final JdbcTemplate db;
    public GatewayController(JdbcTemplate db) { this.db = db; }

    record Edit(int id, String name, String value, String expiresOn) {}
    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai"));
    }
    private static LocalDate expiry(String raw) {
        if (raw.isEmpty()) return null;
        try {
            LocalDate date = LocalDate.parse(raw);
            if (date.getYear() >= 1000 && date.getYear() <= 9999) return date;
        } catch (java.time.format.DateTimeParseException ignored) {}
        throw new BizException(400, "请填写有效的到期日期");
    }
    record Apply(int id, String value, List<Integer> nodes, boolean confirmExpired) {}
    record Snapshot(String param, String running, String configured) {}
    record Report(int id, String job, String result, Snapshot snapshot) {}
    // Transient per-instance telemetry. An offline node never advertises a live value.
    private final Map<Integer, Snapshot> live = new java.util.concurrent.ConcurrentHashMap<>();
    private Snapshot current(int id,String param,long age) {
        Snapshot s=live.get(id);
        return age<30000 && s!=null && param.equals(s.param) ? s : null;
    }
    record Node(int id,String name,String param,String applied,int active,int target,String desired,String state,boolean online,Snapshot snapshot) {}

    private static void check(boolean valid, String message) {
        if (!valid) throw new BizException(400, message);
    }

    private static void auth(HttpServletRequest req, boolean write) {
        var session = req.getSession(false);
        Object csrf = session == null ? null : session.getAttribute("console");
        if (csrf == null) throw new BizException(401,"请先登录");
        if (write && !csrf.equals(req.getHeader("X-CSRF-Token"))) throw new BizException(403,"验证失败");
    }

    @GetMapping
    public ApiResp<?> list(HttpServletRequest req) {
        auth(req,false);
        long now = System.currentTimeMillis();
        var profiles = db.query("select * from gateway_profile order by id",
            (r,i)->new Edit(r.getInt("id"),r.getString("name"),r.getString("val"),r.getString("expires_on")));
        var nodes = db.query("select * from gateway_node order by id",
            (r,i)->new Node(r.getInt("id"),r.getString("name"),r.getString("param"),r.getString("applied"),
                r.getInt("active_id"),r.getInt("target_id"),r.getString("desired"),r.getString("state"),
                now-r.getLong("seen")<30000,current(r.getInt("id"),r.getString("param"),now-r.getLong("seen"))));
        return ApiResp.ok(Map.of("profiles",profiles,"nodes",nodes,"today",today().toString()));
    }

    @Transactional
    @PostMapping("/{kind:profile|node}")
    public ApiResp<?> edit(@PathVariable String kind,@RequestBody Edit e,HttpServletRequest req) {
        auth(req,true);
        check(e.name!=null && !e.name.isBlank() && e.name.length()<=64 && e.value!=null,"请填写名称和值");
        if (kind.equals("profile")) {
            check(e.value.matches("[a-zA-Z0-9_./:%?&=+@~,#!-]{1,512}"),"请输入有效的网关地址或简单参数值");
            // Older clients omit expiresOn. Only an explicit empty string clears a date.
            int changed = e.expiresOn==null
                ? db.update("update gateway_profile set name=?,val=? where id=?",e.name,e.value,e.id)
                : db.update("update gateway_profile set name=?,val=?,expires_on=? where id=?",
                    e.name,e.value,expiry(e.expiresOn),e.id);
            check(changed==1,"网关不存在");
        } else {
            check(e.value.matches("[A-Za-z_][A-Za-z0-9_]{0,95}"),"参数名格式错误");
            check(e.id>=1 && e.id<=3,"服务器不存在");
            String old=db.queryForObject("select param from gateway_node where id=? for update",String.class,e.id);
            String clear=e.value.equals(old) ? "" : "applied=null,active_id=null,state='idle',target_id=null,";
            check(db.update("update gateway_node set "+clear+"name=?,param=? where id=? and state not in ('queued','running')",
                e.name,e.value,e.id)==1,"服务器忙或不存在");
        }
        return ApiResp.ok(true);
    }

    @Transactional
    @PostMapping("/apply")
    public ApiResp<?> apply(@RequestBody Apply a,HttpServletRequest req) {
        auth(req,true);
        check(a.nodes!=null && !a.nodes.isEmpty() && a.nodes.size()<=3 && a.id>=1 && a.id<=3,"请选择服务器和网关");
        String val=db.queryForObject("select val from gateway_profile where id=? for update",String.class,a.id);
        check(val!=null && !val.isBlank() && val.equals(a.value),"网关未配置或已变更，请刷新");
        long now=System.currentTimeMillis();
        LocalDate expires=db.queryForObject("select expires_on from gateway_profile where id=?",LocalDate.class,a.id);
        check(expires==null || !expires.isBefore(today()) || a.confirmExpired,"网关已过期，请刷新后重新确认");
        for (Integer id:new TreeSet<>(a.nodes)) {
            check(db.update("""
                update gateway_node set target_id=?,desired=?,job=?,state='queued',started=?
                where id=? and seen>? and state not in ('queued','running')
                """,a.id,val,UUID.randomUUID().toString(),now,id,now-30000)==1,"所选服务器离线或忙，本批未提交");
        }
        return ApiResp.ok(true);
    }

    String agentKey(int id) { return System.getenv("GATEWAY_AGENT_"+id); }

    @Transactional
    @PostMapping("/agent")
    public ApiResp<?> poll(@RequestBody Report r,@RequestHeader("X-Agent-Key") String key) {
        String expected=agentKey(r.id);
        if (expected==null || expected.length()<32 || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),key.getBytes(StandardCharsets.UTF_8)))
            throw new BizException(403,"Agent 未授权");
        long now=System.currentTimeMillis();
        Snapshot s=r.snapshot;
        if (s!=null && "CHATPROXY".equals(s.param) &&
                (s.running==null || s.running.length()<=512) && (s.configured==null || s.configured.length()<=512))
            live.put(r.id,s);
        else live.remove(r.id);
        db.update("update gateway_node set seen=? where id=?",now,r.id);
        if (r.job!=null) {
            check(Set.of("ok","config","deploy","timeout","error").contains(r.result),"无效结果");
            String success=r.result.equals("ok") ? "applied=desired,active_id=target_id," : "";
            db.update("update gateway_node set "+success+"state=? where id=? and job=? and state='running'",r.result,r.id,r.job);
        }
        db.update("""
            update gateway_node set state='timeout' where id=? and
            ((state='queued' and started<?) or (state='running' and started<?))
            """,r.id,now-60000,now-360000);
        if (db.update("update gateway_node set state='running',started=? where id=? and state='queued'",now,r.id)==0)
            return ApiResp.ok(null);
        return ApiResp.ok(db.queryForObject("select job,param,desired from gateway_node where id=?",
            (rs,i)->Map.of("job",rs.getString(1),"param",rs.getString(2),"value",rs.getString(3)),r.id));
    }
}
