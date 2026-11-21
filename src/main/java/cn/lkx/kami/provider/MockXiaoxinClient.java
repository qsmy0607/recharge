package cn.lkx.kami.provider;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
@Component
@Profile("mock")
public final class MockXiaoxinClient extends MockChannelClient {
    public MockXiaoxinClient() { super(Channel.XIAOXIN); }
}
