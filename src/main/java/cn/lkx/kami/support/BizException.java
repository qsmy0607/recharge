package cn.lkx.kami.support;

/**
 * 本地业务异常，status 直接作为对外 HTTP 状态码。
 * message 是给客户看的中文文案，不含任何技术细节。
 */
public class BizException extends RuntimeException {

    private final int status;

    public BizException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int getStatus() {
        return status;
    }
}
