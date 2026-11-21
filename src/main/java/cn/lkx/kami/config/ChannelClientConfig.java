package cn.lkx.kami.config;

import cn.lkx.kami.provider.CharlesClient;
import cn.lkx.kami.provider.ChannelClient;
import cn.lkx.kami.provider.XiaoxinClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
public class ChannelClientConfig {
    @Bean
    @ConditionalOnProperty(prefix = "channels.xiaoxin", name = "enabled", havingValue = "true")
    XiaoxinClient xiaoxinClient(RestClient.Builder builder, ObjectMapper mapper,
                                org.springframework.core.env.Environment env) {
        return new XiaoxinClient(builder.build(), mapper, required(env, "channels.xiaoxin.base-url"));
    }

    @Bean
    @ConditionalOnProperty(prefix = "channels.charles", name = "enabled", havingValue = "true")
    CharlesClient charlesClient(RestClient.Builder builder, ObjectMapper mapper,
                                org.springframework.core.env.Environment env) {
        return new CharlesClient(builder.build(), mapper, required(env, "channels.charles.base-url"));
    }

    private static String required(org.springframework.core.env.Environment env, String key) {
        String value = env.getProperty(key);
        if (value == null || value.isBlank() || value.contains("example.invalid")) {
            throw new IllegalStateException(key + " must be a real authorized endpoint when enabled");
        }
        return value;
    }
}
