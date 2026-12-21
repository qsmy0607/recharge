package cn.lkx.kami.web;

import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.provider.ChannelCard;
import cn.lkx.kami.service.PlatformCards;
import cn.lkx.kami.service.RedemptionThrottle;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.lang.reflect.Type;
import java.util.Locale;
import java.util.Set;

@RestControllerAdvice(assignableTypes = {OrderController.class, ChannelController.class})
@Order(0)
class RedemptionRequestGuard extends RequestBodyAdviceAdapter implements ResponseBodyAdvice<Object> {
    static final String COOKIE = "recharge_visitor";
    private static final Set<String> UNAVAILABLE = Set.of("not_found");
    private final RedemptionThrottle throttle;
    private final PlatformCards cards;
    private final HttpServletRequest request;

    RedemptionRequestGuard(RedemptionThrottle throttle, PlatformCards cards, HttpServletRequest request) {
        this.throttle = throttle;
        this.cards = cards;
        this.request = request;
    }

    interface CardInput {
        String cardCode();
    }

    static String token(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (COOKIE.equals(cookie.getName())) return cookie.getValue();
            }
        }
        return null;
    }

    @Override
    public boolean supports(MethodParameter parameter, Type target,
                            Class<? extends HttpMessageConverter<?>> converter) {
        return CardInput.class.isAssignableFrom(parameter.getParameterType());
    }

    @Override
    public Object afterBodyRead(Object body, HttpInputMessage input, MethodParameter parameter, Type target,
                                Class<? extends HttpMessageConverter<?>> converter) {
        CardInput card = (CardInput) body;
        // Known platform cards return their real order state and should not enter
        // the invalid-card cooldown, including when the browser already has a cooldown.
        if (!cards.isKnownPlatformCard(card.cardCode())) {
            throttle.check(token(request), () -> true);
        }
        return body;
    }

    @Override
    public boolean supports(MethodParameter parameter, Class<? extends HttpMessageConverter<?>> converter) {
        return parameter.getMethod() != null &&
                Set.of("card", "queryCard").contains(parameter.getMethod().getName());
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter parameter, MediaType type,
                                  Class<? extends HttpMessageConverter<?>> converter,
                                  ServerHttpRequest incoming, ServerHttpResponse response) {
        if (!(body instanceof ApiResp<?> api)) return body;
        String status = cardStatus(api.data());
        if (status == null || !UNAVAILABLE.contains(status.toLowerCase(Locale.ROOT))) return body;
        throttle.check(token(request), () -> true);
        return body;
    }

    private static String cardStatus(Object data) {
        if (data instanceof ChannelCard card) return card.status();
        if (data instanceof KamiDtos.Voucher voucher) return voucher.status();
        return null;
    }

    @ExceptionHandler(RedemptionThrottle.Cooldown.class)
    ResponseEntity<ApiResp<Void>> cooldown(RedemptionThrottle.Cooldown error) {
        return ResponseEntity.status(429).header(HttpHeaders.RETRY_AFTER, Long.toString(error.retryAfter()))
                .body(ApiResp.fail(error.getMessage()));
    }

    @ExceptionHandler(RedemptionThrottle.VisitorRequired.class)
    ResponseEntity<ApiResp<Void>> visitorRequired(RedemptionThrottle.VisitorRequired error) {
        return ResponseEntity.status(401).header("X-Redemption-Visitor-Required", "1")
                .body(ApiResp.fail(error.getMessage()));
    }
}
