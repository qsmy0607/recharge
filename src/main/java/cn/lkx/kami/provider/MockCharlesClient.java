package cn.lkx.kami.provider;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
@Component
@Profile("mock")
public final class MockCharlesClient extends MockChannelClient {
    public MockCharlesClient() { super(Channel.CHARLES); }
}
