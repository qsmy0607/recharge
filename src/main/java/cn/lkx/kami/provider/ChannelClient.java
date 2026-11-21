package cn.lkx.kami.provider;

/** 独立渠道适配器边界；真实网络实现必须由授权配置显式启用。 */
public interface ChannelClient {
    Channel channel();
    ChannelCard verifyCard(String cardCode);
    ChannelSession verifySession(String cardCode, String sessionJson);
    ChannelOrder submit(String cardCode, String sessionJson);
    ChannelOrder query(String cardCode, String upstreamOrderId);
}
