package cn.lkx.kami.provider;

public enum ChannelOrderStatus {
    SUBMIT_UNKNOWN, RESERVED, SUBMITTED, PROCESSING, AWAITING_CONFIRMATION,
    SUCCESS, FAILED, MANUAL_REVIEW, UPDATE_REQUIRED;

    public static ChannelOrderStatus fromKami(String value) {
        if (value == null) return SUBMIT_UNKNOWN;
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

    public static ChannelOrderStatus fromXiaoxin(String value) {
        if (value == null) return SUBMIT_UNKNOWN;
        return switch (value) {
            case "PENDING" -> SUBMITTED;
            case "PROCESSING", "RETRYING" -> PROCESSING;
            case "COMPLETED" -> SUCCESS;
            case "EXCEPTION" -> MANUAL_REVIEW;
            case "CARD_RETURNED", "CANCELED" -> FAILED;
            default -> SUBMIT_UNKNOWN;
        };
    }

    public static ChannelOrderStatus fromCharles(String value) {
        if (value == null) return SUBMIT_UNKNOWN;
        return switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "pending" -> SUBMITTED;
            case "paying" -> PROCESSING;
            case "success" -> SUCCESS;
            case "failed", "ineligible" -> FAILED;
            default -> SUBMIT_UNKNOWN;
        };
    }
}
