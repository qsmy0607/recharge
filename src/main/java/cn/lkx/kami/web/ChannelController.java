package cn.lkx.kami.web;

import cn.lkx.kami.provider.ChannelCard;
import cn.lkx.kami.provider.ChannelOrder;
import cn.lkx.kami.provider.ChannelSession;
import cn.lkx.kami.service.ChannelOrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.*;

/** 三渠道调试/联调入口；生产环境应放在受保护的业务 API 后面。 */
@RestController
@RequestMapping("/api/channels/{channel}")
public class ChannelController {
    private final ChannelOrderService service;
    public ChannelController(ChannelOrderService service) { this.service = service; }

    @PostMapping("/cards/query")
    public ApiResp<ChannelCard> card(@PathVariable String channel, @RequestBody @Valid CardReq req) {
        return ApiResp.ok(service.verifyCard(channel, req.cardCode()));
    }

    @PostMapping("/session/verify")
    public ApiResp<ChannelSession> session(@PathVariable String channel, @RequestBody @Valid SessionReq req) {
        return ApiResp.ok(service.verifySession(channel, req.cardCode(), req.sessionJson()));
    }

    @PostMapping("/orders")
    public ApiResp<ChannelOrder> submit(@PathVariable String channel, @RequestBody @Valid SessionReq req) {
        return ApiResp.ok(service.submit(channel, req.cardCode(), req.sessionJson()));
    }

    @PostMapping("/orders/query")
    public ApiResp<ChannelOrder> query(@PathVariable String channel, @RequestBody @Valid QueryReq req) {
        return ApiResp.ok(service.query(channel, req.cardCode(), req.upstreamOrderId()));
    }

    public record CardReq(@NotBlank String cardCode) { }
    public record SessionReq(@NotBlank String cardCode, @NotBlank String sessionJson) { }
    public record QueryReq(@NotBlank String cardCode, String upstreamOrderId) { }
}
