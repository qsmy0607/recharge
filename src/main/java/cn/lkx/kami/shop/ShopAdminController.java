package cn.lkx.kami.shop;

import cn.lkx.kami.support.BizException;
import cn.lkx.kami.web.ApiResp;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 管理员支付设置 API，复用控制台 session 认证。
 * 路径 /api/console/shop
 */
@RestController
@RequestMapping("/api/console/shop")
public class ShopAdminController {

    private final ShopService shop;

    public ShopAdminController(ShopService shop) {
        this.shop = shop;
    }

    @GetMapping("/settings")
    public ApiResp<Map<String, Object>> settings(HttpServletRequest req) {
        auth(req, false);
        return ApiResp.ok(shop.adminSettings());
    }

    @PostMapping("/settings")
    public ApiResp<Map<String, Object>> updateSettings(@RequestBody ShopService.SettingsUpdate body,
                                                       HttpServletRequest req) {
        auth(req, true);
        return ApiResp.ok(shop.updateSettings(body));
    }

    @PostMapping("/products")
    public ApiResp<Map<String, Object>> saveProducts(@RequestBody List<ShopService.ProductInput> body,
                                                     HttpServletRequest req) {
        auth(req, true);
        return ApiResp.ok(shop.saveProducts(body));
    }

    @DeleteMapping("/products/{id}")
    public ApiResp<Void> deleteProduct(@PathVariable int id, HttpServletRequest req) {
        auth(req, true);
        shop.deleteProduct(id);
        return ApiResp.ok(null);
    }

    @GetMapping("/orders")
    public ApiResp<Map<String, Object>> orders(HttpServletRequest req,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int pageSize) {
        auth(req, false);
        return ApiResp.ok(shop.adminOrders(page, pageSize));
    }

    private static void auth(HttpServletRequest req, boolean write) {
        HttpSession session = req.getSession(false);
        String csrf = session == null ? null : (String) session.getAttribute("console");
        if (csrf == null) throw new BizException(401, "请先登录管理后台");
        if (write && !csrf.equals(req.getHeader("X-CSRF-Token")))
            throw new BizException(403, "CSRF 验证失败");
    }
}
