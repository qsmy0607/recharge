package cn.lkx.kami.web;

/**
 * 对外展示时屏蔽渠道内部名称，避免向用户暴露上游供应商信息。
 */
public final class PublicMessages {
    private PublicMessages() {}

    public static String clean(String value) {
        if (value == null) return null;
        if (value.contains("渠道") || value.contains("转发") || value.contains("后台入库")) {
            return "充值服务暂不可用，请稍后重试或联系管理员。";
        }
        return value
                .replaceAll("(?i)Charles|Kami|plus-88|EasySub|liuli", "充值服务")
                .replace("北辰(十二点醒)", "充值服务")
                .replace("小新", "充值服务");
    }
}
