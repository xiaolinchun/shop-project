package com.shop.online_shop.agent.checkout;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.online_shop.agent.entity.AgentCheckoutSession;
import com.shop.online_shop.agent.task.AgentIdempotencyCleanupTask;
import com.shop.online_shop.mapper.AgentCheckoutSessionMapper;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * B · 阶段三更新 / 取消 + 补充澄清口径集成测试。
 *
 * 覆盖：全量更新、按当前价重算（整数分）、创建幂等字段不被覆盖、终态/过期拦截、
 * 取消不扣库存并追加 system 消息、405 SESSION_NOT_CANCELABLE、
 * API-Version param=$.headers.API-Version、complete 幂等冲突返回原订单对象、
 * 幂等缓存保留至会话终态。
 */
@SpringBootTest(properties = {"app.agent.api-keys=test-agent-key"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AgentCheckoutUpdateCancelApiTest {

    private static final String API_KEY = "test-agent-key";
    private static final String VERSION = "2026-11-19";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private AgentCheckoutSessionMapper checkoutSessionMapper;

    @Autowired
    private AgentIdempotencyCleanupTask idempotencyCleanupTask;

    private MvcResult perform(MockHttpServletRequestBuilder builder, String idemKey) throws Exception {
        MockHttpServletRequestBuilder b = builder
                .header("Authorization", "Bearer " + API_KEY)
                .header("API-Version", VERSION);
        if (idemKey != null) {
            b.header("Idempotency-Key", idemKey);
        }
        return mockMvc.perform(b).andReturn();
    }

    private MvcResult create(String lineItemsJson) throws Exception {
        String body = "{\"buyer\":{\"id\":\"buyer-01\",\"name\":\"测试买家\",\"email\":\"buyer01@example.com\"},"
                + "\"line_items\":" + lineItemsJson + ",\"currency\":\"CNY\"}";
        return perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body), UUID.randomUUID().toString());
    }

    private String createSessionId() throws Exception {
        MvcResult result = create("[{\"id\":\"P-6-STD\",\"quantity\":1}]");
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        return json(result).path("id").asText();
    }

    private MvcResult update(String sessionId, String lineItemsJson) throws Exception {
        return update(sessionId, lineItemsJson, UUID.randomUUID().toString());
    }

    private MvcResult update(String sessionId, String lineItemsJson, String idemKey) throws Exception {
        String body = lineItemsJson == null ? "" : "{\"line_items\":" + lineItemsJson + "}";
        return perform(post("/checkout_sessions/" + sessionId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body), idemKey);
    }

    private MvcResult cancel(String sessionId) throws Exception {
        return cancel(sessionId, UUID.randomUUID().toString());
    }

    private MvcResult cancel(String sessionId, String idemKey) throws Exception {
        return perform(post("/checkout_sessions/" + sessionId + "/cancel"), idemKey);
    }

    private MvcResult getSession(String sessionId) throws Exception {
        return perform(get("/checkout_sessions/" + sessionId), null);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private void flushMybatisCache(String sessionId) {
        checkoutSessionMapper.update(null, new LambdaUpdateWrapper<AgentCheckoutSession>()
                .eq(AgentCheckoutSession::getId, sessionId)
                .setSql("updated_at = updated_at"));
    }

    private void expire(String sessionId) {
        jdbcTemplate.update("UPDATE agent_checkout_session SET expires_at = DATEADD('MINUTE', -1, LOCALTIMESTAMP) "
                + "WHERE id = ?", sessionId);
        flushMybatisCache(sessionId);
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

    // ===================== 更新 =====================

    @Test
    @DisplayName("更新 200：全量替换行、按当前价重算整数分、不覆盖创建幂等字段")
    void updateReplacesLinesAndRecalculates() throws Exception {
        String createKey = UUID.randomUUID().toString();
        MvcResult created = perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"buyer\":{\"name\":\"测试买家\"},\"line_items\":[{\"id\":\"P-6-STD\",\"quantity\":1}]}"),
                createKey);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        String sessionId = json(created).path("id").asText();
        Map<String, Object> before = jdbcTemplate.queryForMap(
                "SELECT idempotency_key, request_hash, expires_at FROM agent_checkout_session WHERE id = ?", sessionId);

        MvcResult result = update(sessionId,
                "[{\"id\":\"P-6-SALE\",\"quantity\":2},{\"id\":\"P-5-STD\"}]");
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("status").asText()).isEqualTo("in_progress");
        assertThat(body.path("line_items")).hasSize(2);
        JsonNode first = body.path("line_items").get(0);
        assertThat(first.path("id").asText()).isEqualTo("P-6-SALE");
        assertThat(first.path("quantity").asInt()).isEqualTo(2);
        assertThat(first.path("unit_price").asLong()).isEqualTo(129900L);
        assertThat(first.path("line_total").asLong()).isEqualTo(259800L);
        JsonNode second = body.path("line_items").get(1);
        assertThat(second.path("id").asText()).isEqualTo("P-5-STD");
        assertThat(second.path("quantity").asInt()).isEqualTo(1);
        assertThat(second.path("unit_price").asLong()).isEqualTo(19900L);
        assertThat(body.path("totals").get(0).path("label").asText()).isEqualTo("subtotal");
        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(279700L);
        assertThat(body.path("links").get(0).path("rel").asText()).isEqualTo("self");

        Map<String, Object> session = jdbcTemplate.queryForMap(
                "SELECT subtotal_cents, total_cents, idempotency_key, request_hash, expires_at "
                        + "FROM agent_checkout_session WHERE id = ?", sessionId);
        assertThat(((Number) session.get("subtotal_cents")).longValue()).isEqualTo(279700L);
        assertThat(((Number) session.get("total_cents")).longValue()).isEqualTo(279700L);
        assertThat(session.get("idempotency_key")).isEqualTo(createKey);
        assertThat(session.get("request_hash")).isEqualTo(before.get("request_hash"));
        assertThat(String.valueOf(session.get("expires_at"))).isEqualTo(String.valueOf(before.get("expires_at")));
        assertThat(count("SELECT COUNT(*) FROM agent_checkout_session_item WHERE session_id = ?", sessionId))
                .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM agent_checkout_session_item "
                + "WHERE session_id = ? AND sku_code = 'P-6-STD'", Integer.class, sessionId)).isZero();

        // GET 读取更新后快照
        JsonNode got = json(getSession(sessionId));
        assertThat(got.path("line_items")).hasSize(2);
        assertThat(got.path("totals").get(0).path("amount").asLong()).isEqualTo(279700L);
    }

    @Test
    @DisplayName("更新支持增删商品与改数量：只保留新明细")
    void updateAddRemoveAndQuantity() throws Exception {
        String sessionId = createSessionId();
        MvcResult result = update(sessionId, "[{\"id\":\"P-1-256G-BK\",\"quantity\":3}]");
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("line_items")).hasSize(1);
        assertThat(body.path("line_items").get(0).path("id").asText()).isEqualTo("P-1-256G-BK");
        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(599900L * 3);
    }

    @Test
    @DisplayName("更新参数校验：空行/空体/非法 JSON/重复 SKU/缺 id/数量越界/下架 SKU")
    void updateValidation() throws Exception {
        String sessionId = createSessionId();

        MvcResult emptyLines = update(sessionId, "[]");
        assertThat(emptyLines.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(emptyLines).path("param").asText()).isEqualTo("$.line_items");

        MvcResult emptyBody = update(sessionId, null);
        assertThat(emptyBody.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(emptyBody).path("param").asText()).isEqualTo("$.body");

        MvcResult badJson = perform(post("/checkout_sessions/" + sessionId)
                .contentType(MediaType.APPLICATION_JSON).content("{bad"), UUID.randomUUID().toString());
        assertThat(badJson.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(badJson).path("param").asText()).isEqualTo("$.body");

        MvcResult duplicate = update(sessionId,
                "[{\"id\":\"P-6-STD\",\"quantity\":1},{\"id\":\"P-6-STD\",\"quantity\":2}]");
        assertThat(duplicate.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(duplicate).path("param").asText()).isEqualTo("$.line_items[1].id");

        MvcResult missingId = update(sessionId, "[{\"quantity\":1}]");
        assertThat(missingId.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(missingId).path("param").asText()).isEqualTo("$.line_items[0].id");

        MvcResult zero = update(sessionId, "[{\"id\":\"P-6-STD\",\"quantity\":0}]");
        assertThat(zero.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(zero).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(json(zero).path("param").asText()).isEqualTo("$.line_items[0].quantity");

        MvcResult tooMany = update(sessionId, "[{\"id\":\"P-6-STD\",\"quantity\":1000}]");
        assertThat(tooMany.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(tooMany).path("param").asText()).isEqualTo("$.line_items[0].quantity");

        MvcResult decimal = update(sessionId, "[{\"id\":\"P-6-STD\",\"quantity\":1.5}]");
        assertThat(decimal.getResponse().getStatus()).isEqualTo(400);

        MvcResult offline = update(sessionId, "[{\"id\":\"P-4-STD\",\"quantity\":1}]");
        assertThat(offline.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(offline).path("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
        assertThat(json(offline).path("param").asText()).isEqualTo("$.line_items[0].id");

        // 校验失败无副作用
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM agent_checkout_session_item "
                + "WHERE session_id = ? AND sku_code = 'P-6-STD'", Integer.class, sessionId)).isEqualTo(1);
    }

    @Test
    @DisplayName("更新状态拦截：不存在/过期 404；已取消/已完成 400 且明细不变")
    void updateRejectsTerminalOrExpired() throws Exception {
        MvcResult notFound = update("cs_not_exists", "[{\"id\":\"P-6-STD\",\"quantity\":1}]");
        assertThat(notFound.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(notFound).path("code").asText()).isEqualTo("SESSION_NOT_FOUND");

        String expiredId = createSessionId();
        expire(expiredId);
        MvcResult expired = update(expiredId, "[{\"id\":\"P-6-STD\",\"quantity\":2}]");
        assertThat(expired.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(expired).path("code").asText()).isEqualTo("SESSION_NOT_FOUND");

        String canceledId = createSessionId();
        assertThat(cancel(canceledId).getResponse().getStatus()).isEqualTo(200);
        MvcResult canceled = update(canceledId, "[{\"id\":\"P-6-STD\",\"quantity\":5}]");
        assertThat(canceled.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(canceled).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(json(canceled).path("param").asText()).isEqualTo("$.id");
        assertThat(jdbcTemplate.queryForObject("SELECT quantity FROM agent_checkout_session_item "
                + "WHERE session_id = ? AND sku_code = 'P-6-STD'", Integer.class, canceledId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT total_cents FROM agent_checkout_session WHERE id = ?",
                Long.class, canceledId)).isEqualTo(159900L);

        String completedId = createSessionId();
        jdbcTemplate.update("UPDATE agent_checkout_session SET status = 'completed', completed_at = LOCALTIMESTAMP "
                + "WHERE id = ?", completedId);
        flushMybatisCache(completedId);
        MvcResult completed = update(completedId, "[{\"id\":\"P-6-STD\",\"quantity\":5}]");
        assertThat(completed.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(completed).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(jdbcTemplate.queryForObject("SELECT quantity FROM agent_checkout_session_item "
                + "WHERE session_id = ? AND sku_code = 'P-6-STD'", Integer.class, completedId)).isEqualTo(1);
    }

    @Test
    @DisplayName("更新复用中间件：无鉴权 401、缺版本 400($.headers.API-Version)、缺幂等键 400")
    void updateMiddlewareValidation() throws Exception {
        String sessionId = createSessionId();
        String body = "{\"line_items\":[{\"id\":\"P-6-STD\",\"quantity\":2}]}";

        MvcResult noAuth = mockMvc.perform(post("/checkout_sessions/" + sessionId)
                .header("API-Version", VERSION).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(noAuth.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(noAuth).path("code").asText()).isEqualTo("UNAUTHORIZED");

        MvcResult noVersion = mockMvc.perform(post("/checkout_sessions/" + sessionId)
                .header("Authorization", "Bearer " + API_KEY)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(noVersion.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noVersion).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(json(noVersion).path("param").asText()).isEqualTo("$.headers.API-Version");

        MvcResult noIdem = mockMvc.perform(post("/checkout_sessions/" + sessionId)
                .header("Authorization", "Bearer " + API_KEY).header("API-Version", VERSION)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(noIdem.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noIdem).path("param").asText()).isEqualTo("@header.Idempotency-Key");
    }

    @Test
    @DisplayName("更新幂等：同键同体重放 + Idempotent-Replayed；同键异体 409")
    void updateIdempotency() throws Exception {
        String sessionId = createSessionId();
        String key = UUID.randomUUID().toString();
        String lines = "[{\"id\":\"P-6-STD\",\"quantity\":2}]";

        MvcResult first = update(sessionId, lines, key);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat(first.getResponse().getHeader("Idempotent-Replayed")).isNull();
        MvcResult replay = update(sessionId, lines, key);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(json(replay).path("line_items").get(0).path("quantity").asInt()).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM agent_checkout_session_item WHERE session_id = ?", sessionId))
                .isEqualTo(1);

        MvcResult conflict = update(sessionId, "[{\"id\":\"P-6-STD\",\"quantity\":3}]", key);
        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        JsonNode conflictBody = json(conflict);
        assertThat(conflictBody.path("type").asText()).isEqualTo("request_not_idempotent");
        assertThat(conflictBody.path("code").asText()).isEqualTo("ORDER_ALREADY_EXISTS");
        assertThat(conflictBody.path("param").asText()).isEqualTo("@header.Idempotency-Key");
    }

    // ===================== 取消 =====================

    @Test
    @DisplayName("取消 200：status=canceled、canceled_at、links 仅 self、不扣库存、追加 system 消息")
    void cancelSucceedsWithoutTouchingStock() throws Exception {
        String sessionId = createSessionId();
        int stockBefore = stock("P-6-STD");
        int ordersBefore = count("SELECT COUNT(*) FROM orders");

        MvcResult result = cancel(sessionId);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("status").asText()).isEqualTo("canceled");
        assertThat(body.path("links")).hasSize(1);
        assertThat(body.path("links").get(0).path("rel").asText()).isEqualTo("self");
        assertThat(body.path("line_items")).hasSize(1);
        assertThat(body.path("messages")).hasSize(1);
        JsonNode message = body.path("messages").get(0);
        assertThat(message.path("seq").asInt()).isEqualTo(1);
        assertThat(message.path("role").asText()).isEqualTo("system");
        assertThat(message.path("type").asText()).isEqualTo("info");
        assertThat(message.path("content").asText()).isEqualTo("结算会话已取消");
        assertThat(message.path("created_at").asText()).endsWith("Z");

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, canceled_at, total_cents FROM agent_checkout_session WHERE id = ?", sessionId);
        assertThat(row.get("status")).isEqualTo("canceled");
        assertThat(row.get("canceled_at")).isNotNull();
        assertThat(((Number) row.get("total_cents")).longValue()).isEqualTo(159900L);
        assertThat(stock("P-6-STD")).isEqualTo(stockBefore);
        assertThat(count("SELECT COUNT(*) FROM orders")).isEqualTo(ordersBefore);

        // 取消后 GET 仍返回 200（终态权威状态可读）
        JsonNode got = json(getSession(sessionId));
        assertThat(got.path("status").asText()).isEqualTo("canceled");
        assertThat(got.path("messages")).hasSize(1);
    }

    @Test
    @DisplayName("取消状态拦截：不存在/过期 404；已取消/已完成 405 SESSION_NOT_CANCELABLE")
    void cancelRejectsTerminalOrExpired() throws Exception {
        MvcResult notFound = cancel("cs_not_exists");
        assertThat(notFound.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(notFound).path("code").asText()).isEqualTo("SESSION_NOT_FOUND");

        String expiredId = createSessionId();
        expire(expiredId);
        MvcResult expired = cancel(expiredId);
        assertThat(expired.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(expired).path("code").asText()).isEqualTo("SESSION_NOT_FOUND");

        String canceledId = createSessionId();
        assertThat(cancel(canceledId).getResponse().getStatus()).isEqualTo(200);
        MvcResult twice = cancel(canceledId);
        assertThat(twice.getResponse().getStatus()).isEqualTo(405);
        JsonNode twiceBody = json(twice);
        assertThat(twiceBody.path("type").asText()).isEqualTo("invalid_request");
        assertThat(twiceBody.path("code").asText()).isEqualTo("SESSION_NOT_CANCELABLE");
        assertThat(twiceBody.path("param").asText()).isEqualTo("$.id");

        String completedId = createSessionId();
        jdbcTemplate.update("UPDATE agent_checkout_session SET status = 'completed', completed_at = LOCALTIMESTAMP "
                + "WHERE id = ?", completedId);
        flushMybatisCache(completedId);
        MvcResult completed = cancel(completedId);
        assertThat(completed.getResponse().getStatus()).isEqualTo(405);
        assertThat(json(completed).path("code").asText()).isEqualTo("SESSION_NOT_CANCELABLE");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM agent_checkout_session WHERE id = ?",
                String.class, completedId)).isEqualTo("completed");
    }

    @Test
    @DisplayName("取消幂等：同键重放 + Idempotent-Replayed，不重复追加取消消息")
    void cancelIdempotency() throws Exception {
        String sessionId = createSessionId();
        String key = UUID.randomUUID().toString();
        MvcResult first = cancel(sessionId, key);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat(first.getResponse().getHeader("Idempotent-Replayed")).isNull();
        MvcResult replay = cancel(sessionId, key);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(count("SELECT COUNT(*) FROM agent_checkout_message WHERE session_id = ?", sessionId))
                .isEqualTo(1);
    }

    // ===================== 补充澄清 / 中间件 =====================

    @Test
    @DisplayName("补充澄清 §五.5：complete 同键异体冲突 409 返回原订单对象 + Idempotent-Replayed")
    void completeConflictReturnsOriginalOrder() throws Exception {
        String sessionId = createSessionId();
        String key = UUID.randomUUID().toString();
        int stockBefore = stock("P-6-STD");
        MvcResult first = perform(post("/checkout_sessions/" + sessionId + "/complete")
                .contentType(MediaType.APPLICATION_JSON).content("{}"), key);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        String orderNo = json(first).path("order").path("id").asText();
        assertThat(orderNo).isNotBlank();

        MvcResult conflict = perform(post("/checkout_sessions/" + sessionId + "/complete")
                .contentType(MediaType.APPLICATION_JSON).content("{\"buyer\":{\"phone\":\"13900001111\"}}"), key);
        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        assertThat(conflict.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        JsonNode body = json(conflict);
        assertThat(body.path("status").asText()).isEqualTo("completed");
        assertThat(body.path("order").path("id").asText()).isEqualTo(orderNo);
        assertThat(stock("P-6-STD")).isEqualTo(stockBefore - 1);
    }

    @Test
    @DisplayName("补充澄清 §五.5：幂等缓存保留至结算会话终态后才清理")
    void idempotencyCacheKeptUntilSessionTerminal() throws Exception {
        String key = UUID.randomUUID().toString();
        MvcResult created = perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"line_items\":[{\"id\":\"P-6-STD\",\"quantity\":1}]}"), key);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        String sessionId = json(created).path("id").asText();
        jdbcTemplate.update("UPDATE agent_idempotency SET created_at = DATEADD('HOUR', -25, LOCALTIMESTAMP) "
                + "WHERE idem_key = ?", key);

        idempotencyCleanupTask.cleanup();
        assertThat(count("SELECT COUNT(*) FROM agent_idempotency WHERE idem_key = ?", key)).isEqualTo(1);

        jdbcTemplate.update("UPDATE agent_checkout_session SET status = 'canceled', canceled_at = LOCALTIMESTAMP "
                + "WHERE id = ?", sessionId);
        flushMybatisCache(sessionId);
        idempotencyCleanupTask.cleanup();
        assertThat(count("SELECT COUNT(*) FROM agent_idempotency WHERE idem_key = ?", key)).isEqualTo(0);
    }
}
