package com.shop.online_shop.agent.checkout;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 阶段三/四 · C 交付集成测试：
 * complete 下单、库存原子扣减、订单回填、重复 complete 幂等、回调日志、订单状态反向同步。
 */
@SpringBootTest(properties = {"app.agent.api-keys=test-agent-key"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AgentCheckoutCompleteApiTest {

    private static final String API_KEY = "test-agent-key";
    private static final String VERSION = "2026-11-19";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AgentCheckoutCallbackService callbackService;

    @Autowired
    private AgentCheckoutOrderSyncService orderSyncService;

    private MvcResult perform(MockHttpServletRequestBuilder builder, String idemKey) throws Exception {
        return mockMvc.perform(builder
                .header("Authorization", "Bearer " + API_KEY)
                .header("API-Version", VERSION)
                .header("Idempotency-Key", idemKey)).andReturn();
    }

    private MvcResult create(String skuCode, int quantity, String callbackUrl) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("buyer", Map.of("id", "buyer-01", "name", "测试买家", "email", "buyer01@example.com"));
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("id", skuCode);
        line.put("quantity", quantity);
        body.put("line_items", new Object[]{line});
        body.put("currency", "CNY");
        if (callbackUrl != null) {
            body.put("callback_url", callbackUrl);
        }
        return perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)), UUID.randomUUID().toString());
    }

    private MvcResult complete(String sessionId) throws Exception {
        return complete(sessionId, new LinkedHashMap<>());
    }

    private MvcResult complete(String sessionId, Map<String, Object> body) throws Exception {
        return perform(post("/checkout_sessions/" + sessionId + "/complete")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)), UUID.randomUUID().toString());
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String createSessionId(String skuCode, int quantity, String callbackUrl) throws Exception {
        MvcResult result = create(skuCode, quantity, callbackUrl);
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        return json(result).path("id").asText();
    }

    private int stock(String skuCode) {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT p.stock FROM product p JOIN product_sku s ON s.product_id = p.id "
                        + "WHERE s.sku_code = ?", Integer.class, skuCode);
        return value == null ? 0 : value;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    @Test
    @DisplayName("complete 成功：扣库存、生成 Web 订单、回填会话 order")
    void completeGeneratesOrderAndDeductsStock() throws Exception {
        int before = stock("P-6-STD");
        int ordersBefore = count("SELECT COUNT(*) FROM orders");
        String sessionId = createSessionId("P-6-STD", 2, null);

        MvcResult result = complete(sessionId);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("status").asText()).isEqualTo("completed");
        assertThat(body.path("order").path("id").asText()).isNotBlank();
        assertThat(body.path("order").path("checkout_session_id").asText()).isEqualTo(sessionId);

        assertThat(stock("P-6-STD")).isEqualTo(before - 2);
        assertThat(count("SELECT COUNT(*) FROM orders")).isEqualTo(ordersBefore + 1);
        assertThat(count("SELECT COUNT(*) FROM order_item WHERE quantity = 2")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM agent_checkout_session "
                + "WHERE id = ? AND status = 'completed' AND order_no IS NOT NULL", sessionId)).isEqualTo(1);
    }

    @Test
    @DisplayName("complete 库存不足：409 STOCK_NOT_ENOUGH，不建订单、不扣库存")
    void completeRejectsWhenStockNotEnough() throws Exception {
        int before = stock("P-2-STD");
        int ordersBefore = count("SELECT COUNT(*) FROM orders");
        String sessionId = createSessionId("P-2-STD", 999, null);

        MvcResult result = complete(sessionId);
        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(result).path("code").asText()).isEqualTo("STOCK_NOT_ENOUGH");
        assertThat(stock("P-2-STD")).isEqualTo(before);
        assertThat(count("SELECT COUNT(*) FROM orders")).isEqualTo(ordersBefore);
        assertThat(count("SELECT COUNT(*) FROM agent_checkout_session "
                + "WHERE id = ? AND status = 'in_progress'", sessionId)).isEqualTo(1);
    }

    @Test
    @DisplayName("不同幂等键重复 complete：返回同一订单，不重复扣库存")
    void repeatedCompleteDoesNotCreateSecondOrder() throws Exception {
        int before = stock("P-6-STD");
        int ordersBefore = count("SELECT COUNT(*) FROM orders");
        String sessionId = createSessionId("P-6-STD", 1, null);

        MvcResult first = complete(sessionId);
        MvcResult second = complete(sessionId);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat(second.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(first).path("order").path("id").asText())
                .isEqualTo(json(second).path("order").path("id").asText());
        assertThat(stock("P-6-STD")).isEqualTo(before - 1);
        assertThat(count("SELECT COUNT(*) FROM orders")).isEqualTo(ordersBefore + 1);
    }

    @Test
    @DisplayName("已取消会话 complete：400 INVALID_PARAMS")
    void completeRejectsCanceledSession() throws Exception {
        String sessionId = createSessionId("P-6-STD", 1, null);
        jdbcTemplate.update("UPDATE agent_checkout_session SET status = 'canceled', canceled_at = LOCALTIMESTAMP "
                + "WHERE id = ?", sessionId);

        MvcResult result = complete(sessionId);
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(result).path("code").asText()).isEqualTo("INVALID_PARAMS");
    }

    @Test
    @DisplayName("回调：callback_url 存在时写日志并更新 callback_status")
    void callbackEnqueueWritesLog() throws Exception {
        String sessionId = createSessionId("P-6-STD", 1, "http://127.0.0.1:1/hook");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("message", "test-webhook");

        callbackService.enqueue(sessionId, "session.completed", data);

        assertThat(count("SELECT COUNT(*) FROM agent_checkout_callback_log "
                + "WHERE session_id = ? AND event_type = 'session.completed'", sessionId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM agent_checkout_session "
                + "WHERE id = ? AND callback_status IN ('PENDING','FAILED')", sessionId)).isEqualTo(1);
    }

    @Test
    @DisplayName("订单状态同步：新增 order_status 消息并触发 order.status_changed 回调")
    void orderStatusSyncWritesMessageAndCallback() throws Exception {
        String sessionId = createSessionId("P-6-STD", 1, "http://127.0.0.1:1/hook");
        MvcResult completed = complete(sessionId);
        String orderNo = json(completed).path("order").path("id").asText();
        jdbcTemplate.update("UPDATE orders SET status = 'PAID' WHERE order_no = ?", orderNo);

        assertThat(orderSyncService.syncSession(sessionId)).isTrue();

        assertThat(count("SELECT COUNT(*) FROM agent_checkout_message "
                + "WHERE session_id = ? AND message_type = 'order_status' AND content = 'PAID'", sessionId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM agent_checkout_callback_log "
                + "WHERE session_id = ? AND event_type = 'order.status_changed'", sessionId)).isEqualTo(1);
        assertThat(orderSyncService.syncSession(sessionId)).isFalse();
    }

    @Test
    @DisplayName("Wiki 补充澄清：buyer.phone 自动建号并写入 shipping_address")
    void completeCreatesBuyerByPhoneAndUsesShippingAddress() throws Exception {
        String sessionId = createSessionId("P-6-STD", 1, null);
        String phone = "13912345678";
        String recipient = "张三";
        String fullAddress = "浙江省杭州市西湖区文三路 1 号";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("buyer", Map.of("phone", phone));
        Map<String, Object> shipping = new LinkedHashMap<>();
        shipping.put("recipient", recipient);
        shipping.put("phone", phone);
        shipping.put("address", fullAddress);
        body.put("shipping_address", shipping);

        MvcResult result = complete(sessionId, body);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);

        Integer accountId = jdbcTemplate.queryForObject(
                "SELECT id FROM buyer_account WHERE username = ?", Integer.class, phone);
        assertThat(accountId).isNotNull();

        String orderNo = json(result).path("order").path("id").asText();
        Integer boundAccountId = jdbcTemplate.queryForObject(
                "SELECT buyer_account_id FROM orders WHERE order_no = ?", Integer.class, orderNo);
        assertThat(boundAccountId).isEqualTo(accountId);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT address_name FROM orders WHERE order_no = ?", String.class, orderNo)).isEqualTo(recipient);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT address_phone FROM orders WHERE order_no = ?", String.class, orderNo)).isEqualTo(phone);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT address_detail FROM orders WHERE order_no = ?", String.class, orderNo)).isEqualTo(fullAddress);
    }

    @Test
    @DisplayName("A2 会话快照 buyer.phone 优先：complete 不传 buyer 也按快照建号")
    void completeUsesSessionBuyerPhoneSnapshot() throws Exception {
        String phone = "13900000002";
        Map<String, Object> createBody = new LinkedHashMap<>();
        createBody.put("buyer", Map.of("id", "buyer-snapshot", "name", "快照买家",
                "email", "snapshot@example.com", "phone", phone));
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("id", "P-6-STD");
        line.put("quantity", 1);
        createBody.put("line_items", new Object[]{line});
        createBody.put("currency", "CNY");

        MvcResult created = perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(createBody)), UUID.randomUUID().toString());
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        String sessionId = json(created).path("id").asText();

        MvcResult result = complete(sessionId);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);

        Integer accountId = jdbcTemplate.queryForObject(
                "SELECT id FROM buyer_account WHERE username = ?", Integer.class, phone);
        assertThat(accountId).isNotNull();
        String orderNo = json(result).path("order").path("id").asText();
        Integer boundAccountId = jdbcTemplate.queryForObject(
                "SELECT buyer_account_id FROM orders WHERE order_no = ?", Integer.class, orderNo);
        assertThat(boundAccountId).isEqualTo(accountId);
    }
}
