package cn.lkx.kami.web;

import cn.lkx.kami.service.SmsBridge;
import cn.lkx.kami.support.BizException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/sms")
public class SmsController {
    private final SmsBridge bridge;

    public SmsController(SmsBridge bridge) {
        this.bridge = bridge;
    }

    public record Verification(String email) {}
    public record Purchase(String service, int country, BigDecimal maxPrice) {}
    private record Verified(String hash, long expiresAt) implements java.io.Serializable {}

    @PostMapping("/verify")
    public ApiResp<?> verify(@RequestBody Verification body, HttpServletRequest request) {
        String hash = bridge.verifyEligibility(body.email());
        var session = request.getSession(true);
        session.setAttribute("smsVerified", new Verified(hash, System.currentTimeMillis() + 3_600_000));
        return ApiResp.ok(bridge.options());
    }

    @GetMapping("/options")
    public ApiResp<?> options(HttpServletRequest request) {
        verified(request);
        return ApiResp.ok(bridge.options());
    }

    @GetMapping("/quote")
    public ApiResp<?> quote(@RequestParam String service, @RequestParam int country, HttpServletRequest request) {
        verified(request);
        return ApiResp.ok(bridge.quote(service, country));
    }

    @GetMapping("/catalog")
    public ApiResp<?> catalog(HttpServletRequest request) {
        verified(request);
        return ApiResp.ok(bridge.catalog());
    }

    @PostMapping("/order")
    public ApiResp<?> buy(@RequestBody Purchase body, HttpServletRequest request) {
        String hash = verified(request);
        return ApiResp.ok(bridge.buy(hash, sessionOrderId(request, hash), body.service(), body.country(), body.maxPrice()));
    }

    @GetMapping("/order")
    public ApiResp<?> order(HttpServletRequest request) {
        String hash = verified(request);
        return ApiResp.ok(bridge.status(hash, sessionOrderId(request, hash), false));
    }

    @PostMapping("/cancel")
    public ApiResp<?> cancel(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        String hash = verified(request);
        return ApiResp.ok(bridge.status(hash, sessionOrderId(request, hash), true));
    }

    @PostMapping("/finish")
    public ApiResp<?> finish(HttpServletRequest request) {
        String hash = verified(request);
        return ApiResp.ok(bridge.finish(hash, sessionOrderId(request, hash)));
    }

    public record Reactivation(String orderId, int duration, BigDecimal price) {}

    @GetMapping("/reactivate/options")
    public ApiResp<?> reactivationOptions(@RequestParam String orderId, HttpServletRequest request) {
        String hash = verified(request);
        return ApiResp.ok(bridge.reactivationOptions(hash, sessionOrderId(request, hash), orderId));
    }

    @PostMapping("/reactivate")
    public ApiResp<?> reactivate(@RequestBody Reactivation body, HttpServletRequest request) {
        String hash = verified(request);
        if (body.price() == null) throw new BizException(422, "请先确认原号报价");
        return ApiResp.ok(bridge.reactivate(hash, sessionOrderId(request, hash), body.orderId(), body.duration(), body.price()));
    }

    private String sessionOrderId(HttpServletRequest request, String hash) {
        String key = "smsOrder:" + hash;
        var session = request.getSession(false);
        if (session.getAttribute(key) instanceof String id) return id;
        String id = UUID.randomUUID().toString();
        session.setAttribute(key, id);
        return id;
    }

    private String verified(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null && session.getAttribute("smsVerified") instanceof Verified verified
                && verified.expiresAt() > System.currentTimeMillis()) return verified.hash();
        throw new BizException(401, "请先验证充值邮箱");
    }
}
