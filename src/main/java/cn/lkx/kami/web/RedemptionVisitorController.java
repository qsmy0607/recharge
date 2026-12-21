package cn.lkx.kami.web;

import cn.lkx.kami.service.RedemptionThrottle;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RedemptionVisitorController {
    private final RedemptionThrottle throttle;
    private final RedemptionThrottle.Settings settings;

    RedemptionVisitorController(RedemptionThrottle throttle, RedemptionThrottle.Settings settings) {
        this.throttle = throttle;
        this.settings = settings;
    }

    @PostMapping("/api/redemption/visitor")
    ResponseEntity<Void> visitor(HttpServletRequest request) {
        String existing = RedemptionRequestGuard.token(request);
        String issued = throttle.issue(existing);
        String cookie = ResponseCookie.from(RedemptionRequestGuard.COOKIE, issued == null ? existing : issued)
                .httpOnly(true).secure(settings.secureCookie()).sameSite("Strict")
                .path("/api").maxAge(settings.visitorTtl()).build().toString();
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie).build();
    }
}
