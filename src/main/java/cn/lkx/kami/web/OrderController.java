package cn.lkx.kami.web;

import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 前台接口。所有调用都在服务端完成，浏览器只跟本服务通信。
 */
@RestController
@RequestMapping("/api")
public class OrderController {

    private final OrderService service;

    public OrderController(OrderService service) {
        this.service = service;
    }

    /** 查卡密：确认有效、拿到商品名、看是否已有订单。 */
    @PostMapping("/cards/query")
    public ApiResp<KamiDtos.Voucher> queryCard(@RequestBody @Valid CardReq req) {
        return ApiResp.ok(service.queryCard(req.cardCode()));
    }

    /** 校验 Session 并返回账号预览，不产生任何上游订单。 */
    @PostMapping("/session/verify")
    public ApiResp<KamiDtos.Preview> verifySession(@RequestBody @Valid VerifyReq req) {
        return ApiResp.ok(service.verifySession(req.cardCode(), req.sessionJson()));
    }

    /** 建单。立即返回，实际提交由后台 worker 按限额排队执行。 */
    @PostMapping("/orders")
    public ApiResp<OrderView> create(@RequestBody @Valid CreateReq req) {
        return ApiResp.ok(service.create(req.cardCode(), req.sessionJson()));
    }

    /** 查状态。前端按 5 秒间隔轮询这个接口，不要轮询上游。 */
    @GetMapping("/orders/{orderNo}")
    public ApiResp<OrderView> get(@PathVariable String orderNo) {
        return ApiResp.ok(service.find(orderNo));
    }

    /** 风险确认。nonce 由后端从库里取，前端拿不到。 */
    @PostMapping("/orders/{orderNo}/confirm")
    public ApiResp<OrderView> confirm(@PathVariable String orderNo, @RequestBody ConfirmReq req) {
        return ApiResp.ok(service.confirm(orderNo, req.accepted(), req.ackText()));
    }

    /** 开启 / 停止排队。 */
    @PostMapping("/orders/{orderNo}/queue")
    public ApiResp<OrderView> queue(@PathVariable String orderNo, @RequestBody QueueReq req) {
        return ApiResp.ok(service.queue(orderNo, req.enabled(), req.ackPaid()));
    }

    public record CardReq(@NotBlank(message = "请填写卡密") String cardCode) implements RedemptionRequestGuard.CardInput {
    }

    public record VerifyReq(@NotBlank(message = "请填写卡密") String cardCode,
                            @NotBlank(message = "请粘贴 Session") String sessionJson) implements RedemptionRequestGuard.CardInput {
    }

    public record CreateReq(@NotBlank(message = "请填写卡密") String cardCode,
                            @NotBlank(message = "请粘贴 Session") String sessionJson) implements RedemptionRequestGuard.CardInput {
    }

    public record ConfirmReq(boolean accepted, String ackText) {
    }

    public record QueueReq(boolean enabled, boolean ackPaid) {
    }
}
