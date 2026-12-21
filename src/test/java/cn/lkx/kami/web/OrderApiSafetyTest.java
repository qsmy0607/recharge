package cn.lkx.kami.web;

import cn.lkx.kami.service.OrderService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.containsString;

@WebMvcTest(OrderController.class)
class OrderApiSafetyTest {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @MockBean private OrderService service;
    @MockBean private cn.lkx.kami.service.RedemptionThrottle redemptionThrottle;
    @MockBean private cn.lkx.kami.service.PlatformCards platformCards;
    @MockBean private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void orderResponseMustNotBeCached() throws Exception {
        mvc.perform(get("/api/orders/test-capability"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")));
    }

    @Test
    void malformedRequestMustNotBeCachedEither() throws Exception {
        mvc.perform(post("/api/orders").contentType("application/json").content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", containsString("no-store")));
    }

    @Test
    void queueRequestRequiresExplicitConsentFieldAndDefaultsToFalse() throws Exception {
        RecordComponent field = Arrays.stream(OrderController.QueueReq.class.getRecordComponents())
                .filter(component -> component.getName().equals("ackPaid"))
                .findFirst().orElse(null);
        assertNotNull(field, "QueueReq必须提供ackPaid显式用户字段，不能根据上游支持情况自动同意");
        Object omitted = mapper.readValue("{\"enabled\":true}", OrderController.QueueReq.class);
        assertFalse(Boolean.TRUE.equals(field.getAccessor().invoke(omitted)));
        Object accepted = mapper.readValue("{\"enabled\":true,\"ackPaid\":true}", OrderController.QueueReq.class);
        assertEquals(Boolean.TRUE, field.getAccessor().invoke(accepted));
    }
}
