package cn.lkx.kami.client;

/**
 * 上游明确返回了错误（非 2xx，或 2xx 但带 error 字段）。
 * status 保留上游 HTTP 状态码，便于上层做差异化处理：
 * 403 配置问题 / 409 需换卡 / 413 数据过大 / 422 业务不满足 / 429 限流 / 503 维护。
 */
public class KamiException extends RuntimeException {

    private final int status;
    private final String route;

    public KamiException(int status, String route, String message) {
        super(message);
        this.status = status;
        this.route = route;
    }

    public int getStatus() {
        return status;
    }

    public String getRoute() {
        return route;
    }
}
