package cn.lkx.kami.config;

import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
public class RestClientConfig {

    /**
     * 上游客户端。超时必须显式配置，否则默认无限等待，卡住 worker 线程。
     */
    @Bean
    RestClient kamiRestClient(RestClient.Builder builder, KamiProperties props) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(props.getConnectTimeout());
        factory.setReadTimeout(props.getReadTimeout());

        return builder
                .requestFactory(factory)
                .build();
    }
}
