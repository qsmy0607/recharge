package cn.lkx.kami.provider;

import cn.lkx.kami.support.BizException;

/** 默认实现：未配置正式渠道时安全失败，避免误发真实请求。 */
public final class DisabledChannelClient implements ChannelClient {
    private final Channel channel;
    public DisabledChannelClient(Channel channel) { this.channel = channel; }
    @Override public Channel channel() { return channel; }
    private <T> T disabled() { throw new BizException(503, "该渠道尚未配置或未启用"); }
    @Override public ChannelCard verifyCard(String cardCode) { return disabled(); }
    @Override public ChannelSession verifySession(String cardCode, String sessionJson) { return disabled(); }
    @Override public ChannelOrder submit(String cardCode, String sessionJson) { return disabled(); }
    @Override public ChannelOrder query(String cardCode, String upstreamOrderId) { return disabled(); }
}
