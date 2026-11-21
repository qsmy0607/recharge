package cn.lkx.kami.web;

import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.service.OrderService;
import cn.lkx.kami.support.BizException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理接口。用固定令牌保护，必须放在 Nginx 白名单或内网后面再暴露。
 *
 * <p>主要看两个东西：待人工核验的订单（必须处理，否则客户永远等不到结果），
 * 以及各状态的数量分布。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final OrderRepository repo;
    private final OrderService service;
    private final String token;

    public AdminController(OrderRepository repo, OrderService service, KamiProperties props) {
        this.repo = repo;
        this.service = service;
        this.token = props.getAdminToken();
    }

    @GetMapping("/orders")
    public ApiResp<List<OrderView>> orders(
            @RequestHeader(value = "X-Admin-Token", required = false) String header,
            @RequestParam(defaultValue = "MANUAL_REVIEW") String status,
            @RequestParam(defaultValue = "50") int limit) {

        checkToken(header);
        OrderStatus target = parseStatus(status);
        int size = Math.max(1, Math.min(limit, 200));

        List<OrderView> views = repo.listByStatus(target, size).stream()
                .map(service::toView)
                .toList();
        return ApiResp.ok(views);
    }

    @GetMapping("/stats")
    public ApiResp<Map<String, Long>> stats(
            @RequestHeader(value = "X-Admin-Token", required = false) String header) {

        checkToken(header);
        Map<String, Long> map = new LinkedHashMap<>();
        for (OrderStatus s : OrderStatus.values()) {
            map.put(s.name(), repo.countByStatus(s));
        }
        return ApiResp.ok(map);
    }

    private void checkToken(String header) {
        if (header == null || !token.equals(header)) {
            throw new BizException(401, "管理令牌无效");
        }
    }

    private OrderStatus parseStatus(String value) {
        try {
            return OrderStatus.valueOf(value.trim().toUpperCase());
        } catch (Exception e) {
            throw new BizException(422, "未知的订单状态：" + value);
        }
    }
}
