package cn.lkx.kami.domain;

/**
 * 本地订单状态，未知结果只允许回查或转人工。
 * 只有明确尚未发起提交的 PENDING_SUBMIT 才允许提交。
 */
public enum OrderStatus {

    /** 本地已建单，等待 worker 提交（受 submit 每分钟限额约束） */
    PENDING_SUBMIT("待提交", false),
    /** 已领取提交或操作结果不确定，只能回查，绝不自动重提 */
    SUBMIT_UNKNOWN("结果待核验", false),
    /** 提交前核验中，资源已锁定 */
    RESERVED("核验中", false),
    /** 已提交，等待结果 */
    SUBMITTED("已提交", false),
    /** 处理中 */
    PROCESSING("处理中", false),
    /** 等待客户确认风险 */
    AWAITING_CONFIRMATION("待确认", false),
    /** 充值成功 */
    SUCCESS("充值成功", true),
    /** 本次未完成，可按卡密查询结果重新开始 */
    FAILED("未完成", true),
    /** 结果无法自动确认，禁止重复提交 */
    MANUAL_REVIEW("待人工核验", true),
    /** 卡密需要联系管理员处理 */
    UPDATE_REQUIRED("卡密需更换", true);

    private final String text;
    private final boolean terminal;

    OrderStatus(String text, boolean terminal) {
        this.text = text;
        this.terminal = terminal;
    }

    public String getText() {
        return text;
    }

    public boolean isTerminal() {
        return terminal;
    }

    public static OrderStatus fromUpstream(String value) {
        if (value == null) {
            return SUBMIT_UNKNOWN;
        }
        return switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "reserved" -> RESERVED;
            case "submitted" -> SUBMITTED;
            case "processing" -> PROCESSING;
            case "awaiting_confirmation" -> AWAITING_CONFIRMATION;
            case "success" -> SUCCESS;
            case "failed" -> FAILED;
            case "manual_review" -> MANUAL_REVIEW;
            case "update_required" -> UPDATE_REQUIRED;
            default -> SUBMIT_UNKNOWN;
        };
    }
}
