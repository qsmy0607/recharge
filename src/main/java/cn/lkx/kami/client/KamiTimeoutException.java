package cn.lkx.kami.client;

/**
 * 连接超时 / 读超时 / 连接中断 —— 上游是否已受理未知。
 *
 * <p>这是整个对接里最危险的一种失败：绝不能直接重试，
 * 必须先调用 card/query 或 order/query 确认原订单是否存在，
 * 否则客户会被重复扣卡。
 */
public class KamiTimeoutException extends KamiException {

    public KamiTimeoutException(String route, String message) {
        super(0, route, message == null ? "上游请求超时" : message);
    }
}
