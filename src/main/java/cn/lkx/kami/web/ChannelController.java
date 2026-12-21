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
    public ApiResp<?> card(@PathVariable String channel, @RequestBody @Valid CardReq req) {
        var result=service.verifyCard(channel, req.cardCode());
        var response=new java.util.LinkedHashMap<String,Object>();
        response.put("productName",result.productName());
        response.put("status",result.status());
        response.put("masked",result.masked());
        response.put("emailMasked",result.emailMasked());
        response.put("rechargeStatus",result.rechargeStatus());
        response.put("usdValue",result.usdValue());
        response.put("completedAt",result.completedAt());
        if(result.allowExistingPlus()) response.put("allowExistingPlus",true);
        if(result.easySub()) response.put("easySub",true);
        return ApiResp.ok(response);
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

    public record CardReq(@NotBlank String cardCode) implements RedemptionRequestGuard.CardInput { }
    public record SessionReq(@NotBlank String cardCode, @NotBlank String sessionJson) implements RedemptionRequestGuard.CardInput { }
    public record QueryReq(@NotBlank String cardCode, String upstreamOrderId) implements RedemptionRequestGuard.CardInput { }
}
