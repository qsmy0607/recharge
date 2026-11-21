package cn.lkx.kami.payments;

import cn.lkx.kami.web.ApiResp;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {
    private final PaymentService payments;
    private final PaymentSettings settings;
    private final PaymentCheckout checkout;

    public PaymentController(PaymentService payments, PaymentSettings settings, PaymentCheckout checkout) {
        this.payments = payments;
        this.settings = settings;
        this.checkout = checkout;
    }

    @GetMapping("/catalog")
    public ApiResp<Map<String, Object>> catalog(HttpServletResponse r) {
        r.setHeader("Cache-Control", "no-store");
        return ApiResp.ok(settings.catalog());
    }

    @PostMapping("/orders")
    public ApiResp<Map<String, Object>> create(@RequestBody PaymentService.Create request, HttpServletResponse r) {
        r.setHeader("Cache-Control", "no-store");
        return ApiResp.ok(payments.create(request));
    }

    @PostMapping("/checkout")
    public ApiResp<PaymentCheckout.Qr> checkout(@RequestBody Credential request,
                                                 HttpServletRequest incoming,
                                                 HttpServletResponse r) {
        r.setHeader("Cache-Control", "no-store");
        return ApiResp.ok(checkout.open(request.token(), incoming.getRemoteAddr()));
    }

    @PostMapping("/status")
    public ApiResp<Map<String, Object>> status(@RequestBody Credential request, HttpServletResponse r) {
        r.setHeader("Cache-Control", "no-store");
        return ApiResp.ok(payments.status(request.token()));
    }

    @PostMapping("/receipt")
    public ApiResp<Map<String, Boolean>> receipt(@RequestBody Receipt request) {
        return ApiResp.ok(payments.acknowledge(request.token(), request.event()));
    }

    @RequestMapping(value = "/notify", method = {RequestMethod.GET, RequestMethod.POST},
            produces = "text/plain")
    public String notify(HttpServletRequest request) {
        HashMap<String, String> fields = new HashMap<>();
        for (Map.Entry<String, String[]> item : request.getParameterMap().entrySet()) {
            if (item.getValue().length != 1
                    || item.getKey().length() > 80
                    || item.getValue()[0].length() > 2048) {
                return "fail";
            }
            fields.put(item.getKey(), item.getValue()[0]);
        }
        try {
            return payments.notify(fields) ? "success" : "fail";
        } catch (Exception ignored) {
            return "fail";
        }
    }

    public record Credential(String token) {}
    public record Receipt(String token, String event) {}
}
