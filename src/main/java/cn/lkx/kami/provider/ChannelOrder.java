package cn.lkx.kami.provider;

public record ChannelOrder(String upstreamId, String upstreamOrderNo,
                           ChannelOrderStatus status, String emailMasked) {
}
