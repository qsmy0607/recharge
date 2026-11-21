package cn.lkx.kami.service;

import cn.lkx.kami.support.Ids;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BackendConfigurationSafetyTest {
    @Test
    void hikariMaximumPoolSizeIsFive() throws Exception {
        var sources = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        Object size = sources.stream()
                .map(source -> source.getProperty("spring.datasource.hikari.maximum-pool-size"))
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        assertNotNull(size);
        assertEquals("5", size.toString());
    }

    @Test
    void capabilityOrderNumberHasSpaceForAtLeast128RandomBitsAndNoSampleCollisions() {
        Set<String> numbers = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String number = Ids.newOrderNo();
            // 仅作为长度与碰撞回归闸门；安全随机源仍需代码审查，抽样不能证明熵。
            assertTrue(number.length() >= 32, "订单号作为访问凭据，不得仅使用时间加六位随机数");
            assertTrue(numbers.add(number), "抽样订单号发生碰撞");
        }
    }
}
