package cn.lkx.kami.provider;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 仅用于本地验收：不会发起任何网络请求。 */
@Component
@Profile("mock")
public class MockChannelClient implements ChannelClient {
    private final Channel channel;
    public MockChannelClient() { this(Channel.KAMI); }
    protected MockChannelClient(Channel channel) { this.channel = channel; }
    @Override public Channel channel() { return channel; }
    @Override public ChannelCard verifyCard(String cardCode) {
        require(cardCode);
        return new ChannelCard("Mock套餐", "available", "MOCK_****");
    }
    @Override public ChannelSession verifySession(String cardCode, String sessionJson) {
        require(cardCode); require(sessionJson);
        return new ChannelSession("user@example.invalid", "mock-account", "free");
    }
    @Override public ChannelOrder submit(String cardCode, String sessionJson) {
        require(cardCode); require(sessionJson);
        return new ChannelOrder("mock-order-1", "MOCK-ORDER-1", ChannelOrderStatus.SUBMITTED, "u***@example.invalid");
    }
    @Override public ChannelOrder query(String cardCode, String upstreamOrderId) {
        require(cardCode);
        return new ChannelOrder(upstreamOrderId == null ? "mock-order-1" : upstreamOrderId,
                "MOCK-ORDER-1", ChannelOrderStatus.SUCCESS, "u***@example.invalid");
    }
    private static void require(String value) { if (value == null || value.isBlank()) throw new IllegalArgumentException("required"); }
}
