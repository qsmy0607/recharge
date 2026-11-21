package cn.lkx.kami.web;

import cn.lkx.kami.client.KamiException;
import cn.lkx.kami.client.KamiTimeoutException;
import cn.lkx.kami.support.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 统一错误出口。
 *
 * <p>原则：返回给客户的是可直接展示的中文文案，堆栈只进服务端日志。
 * 上游的错误文案本身是给终端用户看的，原样透传即可。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResp<Void>> onBiz(BizException e) {
        return ResponseEntity.status(e.getStatus()).body(ApiResp.fail(e.getMessage()));
    }

    @ExceptionHandler(KamiTimeoutException.class)
    public ResponseEntity<ApiResp<Void>> onTimeout(KamiTimeoutException e) {
        log.warn("上游超时 route={} msg={}", e.getRoute(), e.getMessage());
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(ApiResp.fail("上游接口超时，结果稍后可在订单页查看，请勿重复提交"));
    }

    @ExceptionHandler(KamiException.class)
    public ResponseEntity<ApiResp<Void>> onKami(KamiException e) {
        log.warn("上游错误 route={} status={}", e.getRoute(), e.getStatus());
        HttpStatus status = switch (e.getStatus()) {
            case 403 -> HttpStatus.FORBIDDEN;
            case 409 -> HttpStatus.CONFLICT;
            case 413 -> HttpStatus.PAYLOAD_TOO_LARGE;
            case 422 -> HttpStatus.UNPROCESSABLE_ENTITY;
            case 429 -> HttpStatus.TOO_MANY_REQUESTS;
            case 503 -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.BAD_GATEWAY;
        };
        return ResponseEntity.status(status).body(ApiResp.fail(e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResp<Void>> onInvalid(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(err -> err.getDefaultMessage() == null ? "参数不合法" : err.getDefaultMessage())
                .orElse("参数不合法");
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(ApiResp.fail(message));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResp<Void>> onUnreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResp.fail("请求体格式错误"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResp<Void>> onOther(Exception e) {
        // 这里可能是解密失败（KAMI_DATA_KEY 被换过）或数据库异常，细节只进日志
        log.error("未处理异常 类型={}", e.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResp.fail("服务暂时不可用，请稍后重试"));
    }
}
