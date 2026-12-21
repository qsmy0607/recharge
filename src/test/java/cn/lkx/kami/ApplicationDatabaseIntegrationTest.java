package cn.lkx.kami;

import cn.lkx.kami.client.KamiClient;
import cn.lkx.kami.client.KamiDtos;
import cn.lkx.kami.domain.Order;
import cn.lkx.kami.domain.OrderRepository;
import cn.lkx.kami.domain.OrderStatus;
import cn.lkx.kami.service.OrderUpdater;
import cn.lkx.kami.support.CryptoService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = KamiProxyApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(ApplicationDatabaseIntegrationTest.NoScheduling.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApplicationDatabaseIntegrationTest {
    private static final String SCHEDULING_PROCESSOR =
            "org.springframework.context.annotation.internalScheduledAnnotationProcessor";

    @Autowired MockMvc mvc;
    @Autowired OrderRepository repo;
    @Autowired OrderUpdater updater;
    @Autowired CryptoService crypto;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired ApplicationContext context;
    @MockBean KamiClient client;

    @Test
    void anonymousRedemptionSharesFailuresAndEscalatesAcrossRoutes() throws Exception {
        var migration = new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.FileSystemResource("migrations/019-redemption-attempts.sql"));
        migration.execute(dataSource);

        String json = "{\"cardCode\":\"invalid card\",\"sessionJson\":\"{}\"}";
        mvc.perform(redemptionPost("/api/cards/query", json))
                .andExpect(status().isUnauthorized());
        var issued = mvc.perform(redemptionPost("/api/redemption/visitor", "{}"))
                .andExpect(status().isNoContent()).andReturn().getResponse().getHeader("Set-Cookie");
        assertThat(issued).contains("HttpOnly").contains("SameSite=Strict");
        var token = new jakarta.servlet.http.Cookie("recharge_visitor",
                issued.substring(issued.indexOf('=') + 1, issued.indexOf(';')));
        var endpoints = new String[]{"/api/cards/query", "/api/session/verify", "/api/orders",
                "/api/channels/auto/cards/query", "/api/channels/auto/orders/query"};

        for (int i = 0; i < endpoints.length; i++) {
            mvc.perform(redemptionPost(endpoints[i], json).cookie(token))
                    .andExpect(status().is(i < 4 ? 422 : 429));
        }
        mvc.perform(redemptionPost("/api/redemption/visitor", "{}").cookie(token))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Set-Cookie", containsString(token.getValue())));
        mvc.perform(redemptionPost("/api/cards/query", json).cookie(token))
                .andExpect(status().isTooManyRequests())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .exists("Retry-After"));

        new org.springframework.jdbc.core.JdbcTemplate(dataSource).update(
                "UPDATE redemption_visitors SET blocked_until=0 WHERE token_hash=?",
                crypto.fingerprint(token.getValue()));
        for (int i = 0; i < 4; i++) {
            mvc.perform(redemptionPost(endpoints[i], json).cookie(token)).andExpect(status().is(422));
        }
        mvc.perform(redemptionPost(endpoints[4], json).cookie(token))
                .andExpect(status().isTooManyRequests())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Retry-After", "1800"));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder redemptionPost(
            String path, String json) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .contentType("application/json").content(json);
    }

    @Test
    void homeAndCommittedSubmissionLifecycleUseOnlyTestDatabase() throws Exception {
        assertThat(context.containsBean(SCHEDULING_PROCESSOR)).isFalse();
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL()).startsWith("jdbc:h2:mem:kami-context-test");
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT SETTING_VALUE FROM INFORMATION_SCHEMA.SETTINGS WHERE SETTING_NAME = 'MODE'");
                 ResultSet result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString(1)).isEqualTo("MySQL");
            }
        }
        mvc.perform(get("/")).andExpect(status().isOk())
                .andExpect(forwardedUrl("index.html"));
        mvc.perform(get("/index.html")).andExpect(status().isOk())
                .andExpect(content().string(containsString("<html")));

        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Order order = new Order();
        order.setOrderNo("0123456789abcdef0123456789abcdef");
        order.setCardHash(crypto.fingerprint("integration-test-card"));
        order.setCardEnc(crypto.encrypt("integration-test-card"));
        order.setSessionEnc(crypto.encrypt("integration-test-session"));
        order.setStatus(OrderStatus.PENDING_SUBMIT);
        order.setNextPollAt(now);
        order.setCreatedAt(now);
        order.setUpdatedAt(now);
        repo.insert(order);
        assertThat(order.getId()).isPositive();

        // 外层事务回滚后仍应保留领取结果，证明 REQUIRES_NEW 真正经过了 Spring 代理。
        new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
            assertThat(repo.claimSubmission(order.getId(), now.plusSeconds(60))).isTrue();
            assertThat(repo.claimSubmission(order.getId(), now.plusSeconds(120))).isFalse();
            transaction.setRollbackOnly();
        });
        // 直接借出另一条连接读取，避免仅验证事务内可见或内存实体。
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT status, session_enc FROM orders WHERE id = ?")) {
            statement.setLong(1, order.getId());
            try (ResultSet result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString("status")).isEqualTo("SUBMIT_UNKNOWN");
                assertThat(result.getBytes("session_enc")).isEqualTo(order.getSessionEnc());
            }
        }
        Order unknown = repo.findByOrderNo(order.getOrderNo()).orElseThrow();
        assertThat(unknown.getStatus()).isEqualTo(OrderStatus.SUBMIT_UNKNOWN);
        assertThat(unknown.getNextPollAt()).isEqualTo(now.plusSeconds(60));
        assertThat(repo.claimSubmission(order.getId(), now.plusSeconds(180))).isFalse();
        repo.clearSensitive(order.getId());
        assertThat(repo.findByOrderNo(order.getOrderNo()).orElseThrow().getSessionEnc())
                .isEqualTo(order.getSessionEnc());

        updater.apply(unknown, new KamiDtos.Order(123L, "test-upstream-order", "success",
                "t***@example.test", null, null, null, null, null, null));
        Order completed = repo.findByOrderNo(order.getOrderNo()).orElseThrow();
        assertThat(completed.getStatus()).isEqualTo(OrderStatus.SUCCESS);
        assertThat(completed.getKamiOrderId()).isEqualTo(123L);
        assertThat(completed.getSessionEnc()).isNull();
        assertThat(completed.getCardEnc()).isEqualTo(order.getCardEnc());
        verifyNoInteractions(client);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class NoScheduling {
        @Bean
        static BeanFactoryPostProcessor disableScheduling() {
            // @EnableScheduling 不受普通 scheduling.enabled 属性控制，注册前移除处理器。
            return beanFactory -> ((BeanDefinitionRegistry) beanFactory)
                    .removeBeanDefinition(SCHEDULING_PROCESSOR);
        }
    }
}
