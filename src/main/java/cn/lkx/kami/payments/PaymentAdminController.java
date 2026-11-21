package cn.lkx.kami.payments;

import cn.lkx.kami.support.BizException;
import cn.lkx.kami.web.ApiResp;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/admin/payments")
public class PaymentAdminController {
    private final PaymentService payments;
    private final PaymentSettings settings;

    public PaymentAdminController(PaymentService payments, PaymentSettings settings) {
        this.payments = payments;
        this.settings = settings;
    }

    @GetMapping("/settings")
    public ApiResp<PaymentSettings.View> getSettings(
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        checkToken(token);
        return ApiResp.ok(settings.view());
    }

    @PostMapping("/settings")
    public ApiResp<PaymentSettings.View> updateSettings(
            @RequestHeader(value = "X-Admin-Token", required = false) String token,
            @RequestBody PaymentSettings.Update request) {
        checkToken(token);
        return ApiResp.ok(settings.update(request));
    }

    @GetMapping("/orders")
    public ApiResp<Map<String, Object>> orders(
            @RequestHeader(value = "X-Admin-Token", required = false) String token) {
        checkToken(token);
        return ApiResp.ok(payments.adminOrders());
    }

    private void checkToken(String header) {
        String adminToken = System.getenv("KAMI_ADMIN_TOKEN");
        if (adminToken == null || adminToken.isBlank() || !adminToken.equals(header)) {
            throw new BizException(401, "管理令牌无效");
        }
    }
}
