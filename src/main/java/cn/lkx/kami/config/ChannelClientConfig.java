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

    @Bean
    @ConditionalOnProperty(prefix="channels.easysub",name="enabled",havingValue="true")
    cn.lkx.kami.provider.EasySubClient easySubClient(RestClient.Builder builder, ObjectMapper mapper,
            org.springframework.core.env.Environment env) {
        var factory=new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(4000);
        factory.setReadTimeout(15000);
        String site=env.getProperty("channels.easysub.site-key","");
        if(!site.isBlank())builder.defaultHeader("X-Autosub-Site-Key",site);
        return new cn.lkx.kami.provider.EasySubClient(builder.requestFactory(factory).build(),
                env.getProperty("channels.easysub.batch-key",""),mapper,required(env,"kami.data-key"));
    }

    @Bean
    @ConditionalOnProperty(prefix="channels.liuli",name="enabled",havingValue="true")
    cn.lkx.kami.provider.LiuliClient liuliClient(RestClient.Builder builder,ObjectMapper mapper,
            org.springframework.core.env.Environment env){
        var factory=new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(45000);
        String baseUrl=env.getProperty("channels.liuli.base-url",cn.lkx.kami.provider.LiuliClient.DEFAULT_BASE_URL);
        return new cn.lkx.kami.provider.LiuliClient(builder.requestFactory(factory).build(),mapper,
            baseUrl,required(env,"channels.liuli.key-id"),required(env,"channels.liuli.secret"));
    }

    private static String required(org.springframework.core.env.Environment env, String key) {
        String value = env.getProperty(key);
        if (value == null || value.isBlank() || value.contains("example.invalid")) {
            throw new IllegalStateException(key + " must be a real authorized endpoint when enabled");
        }
        return value;
    }
}
