package cn.lkx.kami.provider;

import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** 渠道注册表。默认只注册安全禁用实现，正式客户端由配置装配替换。 */
@Component
public final class ChannelRegistry {
    private final Map<Channel, ChannelClient> clients = new EnumMap<>(Channel.class);

    public ChannelRegistry(List<ChannelClient> configured) {
        for (Channel channel : Channel.values()) {
            clients.put(channel, new DisabledChannelClient(channel));
        }
        if (configured != null) {
            configured.forEach(client -> clients.put(client.channel(), client));
        }
    }

    public ChannelClient get(Channel channel) {
        if (channel == null) throw new IllegalArgumentException("channel is required");
        return clients.get(channel);
    }
}
