package cn.lkx.kami.shop;

import cn.lkx.kami.web.ApiResp;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

/**
 * 面向用户的购买 API（无需登录，以 64 位 hex token 标识会话）。
 */
@RestController
@RequestMapping("/api/shop")
public class ShopController {

    private final ShopService shop;
    private final ShopCheckout checkout;

    public ShopController(ShopService shop, ShopCheckout checkout) {
        this.shop = shop;
        this.checkout = checkout;
    }

    @GetMapping("/catalog")
    public ApiResp<Map<String, Object>> catalog(HttpServletResponse r) {
        r.setHeader("Cache-Control", "no-store");
        return ApiResp.ok(shop.catalog());
    }

    @PostMapping("/orders")
    public ApiResp<Map<String, Object>> create(@RequestBody ShopService.Create req,
                                               HttpServletResponse r) {
        r.setHeader("Cache-Control", "no-store");
        return ApiResp.ok(shop.create(req));
    }

    @PostMapping("/checkout")
    public ApiResp<Map<String, Object>> checkout(@RequestBody TokenBody req,
                                                 HttpServletRequest incoming,
                                                 HttpServletResponse r) {
        r.setHeader("Cache-Control", "no-store");
        return ApiResp.ok(checkout.open(req.token(), incoming.getRemoteAddr()));
    }

    @PostMapping("/status")
    public ApiResp<Map<String, Object>> status(@RequestBody TokenBody req,
                                               HttpServletResponse r) {
        r.setHeader("Cache-Control", "no-store");
        return ApiResp.ok(shop.status(req.token()));
    }

    @RequestMapping(value = "/notify",
            method = {RequestMethod.GET, RequestMethod.POST},
            produces = "text/plain")
    public String notify(HttpServletRequest request) {
        HashMap<String, String> fields = new HashMap<>();
        for (Map.Entry<String, String[]> entry : request.getParameterMap().entrySet()) {
            if (entry.getValue().length != 1
                    || entry.getKey().length() > 80
                    || entry.getValue()[0].length() > 2048) return "fail";
            fields.put(entry.getKey(), entry.getValue()[0]);
        }
        try {
            return shop.notify(fields) ? "success" : "fail";
        } catch (Exception ignored) {
            return "fail";
        }
    }

    public record TokenBody(String token) {}
}
