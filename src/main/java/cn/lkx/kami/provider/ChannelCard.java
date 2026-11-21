package cn.lkx.kami.provider;

public record ChannelCard(String productName, String status, String masked, String emailMasked, String rechargeStatus) {
    public ChannelCard(String productName, String status, String masked) {
        this(productName,status,masked,null,null);
    }
}
