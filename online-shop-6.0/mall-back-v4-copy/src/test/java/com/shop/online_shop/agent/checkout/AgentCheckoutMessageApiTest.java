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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * B · 阶段四消息流模块集成测试：会话 messages 追加、更新、查询与结构统一。
 */
@SpringBootTest(properties = {"app.agent.api-keys=test-agent-key"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AgentCheckoutMessageApiTest {

    private static final String API_KEY = "test-agent-key";
    private static final String VERSION = "2026-11-19";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private MvcResult perform(MockHttpServletRequestBuilder builder, String idemKey) throws Exception {
        MockHttpServletRequestBuilder b = builder
                .header("Authorization", "Bearer " + API_KEY)
                .header("API-Version", VERSION);
        if (idemKey != null) {
            b.header("Idempotency-Key", idemKey);
        }
        return mockMvc.perform(b).andReturn();
    }

    private String createSessionId() throws Exception {
        String body = "{\"line_items\":[{\"id\":\"P-5-STD\",\"quantity\":1}],\"currency\":\"CNY\"}";
        MvcResult created = perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON).content(body), UUID.randomUUID().toString());
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        return json(created).path("id").asText();
    }

    private MvcResult append(String sessionId, String body) throws Exception {
        return append(sessionId, body, UUID.randomUUID().toString());
    }

    private MvcResult append(String sessionId, String body, String idemKey) throws Exception {
        return perform(post("/checkout_sessions/" + sessionId + "/messages")
                .contentType(MediaType.APPLICATION_JSON).content(body), idemKey);
    }

    private MvcResult update(String sessionId, String messageId, String body) throws Exception {
        return perform(patch("/checkout_sessions/" + sessionId + "/messages/" + messageId)
                .contentType(MediaType.APPLICATION_JSON).content(body), null);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    @Test
    @DisplayName("追加消息 201：seq 从 1 递增、默认 type=info、GET 会话与消息接口按 seq 返回")
    void appendAndListMessages() throws Exception {
        String sessionId = createSessionId();
        MvcResult first = append(sessionId, "{\"role\":\"assistant\",\"type\":\"warning\","
                + "\"content\":\"库存紧张\",\"param\":\"$.line_items[0]\"}");
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        JsonNode m1 = json(first);
        assertThat(m1.path("id").asText()).startsWith("msg_");
        assertThat(m1.path("seq").asInt()).isEqualTo(1);
        assertThat(m1.path("role").asText()).isEqualTo("assistant");
        assertThat(m1.path("type").asText()).isEqualTo("warning");
        assertThat(m1.path("content").asText()).isEqualTo("库存紧张");
        assertThat(m1.path("param").asText()).isEqualTo("$.line_items[0]");
        assertThat(m1.path("created_at").asText()).endsWith("Z");

        MvcResult second = append(sessionId, "{\"role\":\"user\",\"content\":\"那什么时候补货？\"}");
        assertThat(second.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(second).path("seq").asInt()).isEqualTo(2);
        assertThat(json(second).path("type").asText()).isEqualTo("info");
        assertThat(json(second).has("param")).isFalse();

        MvcResult listed = perform(get("/checkout_sessions/" + sessionId + "/messages"), null);
        assertThat(listed.getResponse().getStatus()).isEqualTo(200);
        JsonNode list = json(listed);
        assertThat(list).hasSize(2);
        assertThat(list.get(0).path("seq").asInt()).isEqualTo(1);
        assertThat(list.get(1).path("seq").asInt()).isEqualTo(2);

        JsonNode session = json(perform(get("/checkout_sessions/" + sessionId), null));
        assertThat(session.path("messages")).hasSize(2);
        assertThat(session.path("messages").get(0).path("content").asText()).isEqualTo("库存紧张");
        assertThat(count("SELECT COUNT(*) FROM agent_checkout_message WHERE session_id = ?", sessionId))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("取消会话自动追加 system/info 消息，seq 接续已有消息")
    void cancelAppendsSystemMessageAfterExistingMessages() throws Exception {
        String sessionId = createSessionId();
        assertThat(append(sessionId, "{\"role\":\"user\",\"content\":\"帮我看看库存\"}")
                .getResponse().getStatus()).isEqualTo(201);
        MvcResult canceled = perform(post("/checkout_sessions/" + sessionId + "/cancel"), UUID.randomUUID().toString());
        assertThat(canceled.getResponse().getStatus()).isEqualTo(200);
        JsonNode messages = json(canceled).path("messages");
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).path("seq").asInt()).isEqualTo(1);
        assertThat(messages.get(1).path("seq").asInt()).isEqualTo(2);
        assertThat(messages.get(1).path("role").asText()).isEqualTo("system");
        assertThat(messages.get(1).path("type").asText()).isEqualTo("info");
        assertThat(messages.get(1).path("content").asText()).isEqualTo("结算会话已取消");
    }

    @Test
    @DisplayName("PATCH 更新消息 content/type/param；GET 可见；空更新 400、消息不存在 404")
    void updateMessage() throws Exception {
        String sessionId = createSessionId();
        String messageId = json(append(sessionId, "{\"role\":\"assistant\",\"content\":\"旧内容\"}"))
                .path("id").asText();

        MvcResult updated = update(sessionId, messageId,
                "{\"content\":\"请确认收货地址\",\"type\":\"info\",\"param\":\"$.buyer\"}");
        assertThat(updated.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(updated);
        assertThat(body.path("id").asText()).isEqualTo(messageId);
        assertThat(body.path("content").asText()).isEqualTo("请确认收货地址");
        assertThat(body.path("type").asText()).isEqualTo("info");
        assertThat(body.path("param").asText()).isEqualTo("$.buyer");

        // 清空 param（显式传空串 → 落库 NULL，响应省略）
        MvcResult cleared = update(sessionId, messageId, "{\"param\":\"\"}");
        assertThat(cleared.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(cleared).has("param")).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT content FROM agent_checkout_message WHERE id = ?",
                String.class, messageId)).isEqualTo("请确认收货地址");

        JsonNode got = json(perform(get("/checkout_sessions/" + sessionId), null));
        assertThat(got.path("messages").get(0).path("content").asText()).isEqualTo("请确认收货地址");

        MvcResult empty = update(sessionId, messageId, "{}");
        assertThat(empty.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(empty).path("param").asText()).isEqualTo("$.body");

        MvcResult notFound = update(sessionId, "msg_not_exists", "{\"content\":\"x\"}");
        assertThat(notFound.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(notFound).path("code").asText()).isEqualTo("MESSAGE_NOT_FOUND");

        MvcResult badType = update(sessionId, messageId, "{\"type\":\"bogus\"}");
        assertThat(badType.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(badType).path("param").asText()).isEqualTo("$.type");

        MvcResult blankContent = update(sessionId, messageId, "{\"content\":\"  \"}");
        assertThat(blankContent.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(blankContent).path("param").asText()).isEqualTo("$.content");
    }

    @Test
    @DisplayName("追加消息参数校验：role/type/content 非法或缺失")
    void appendValidation() throws Exception {
        String sessionId = createSessionId();

        assertThat(json(append(sessionId, "{\"content\":\"hi\"}")).path("param").asText()).isEqualTo("$.role");
        MvcResult badRole = append(sessionId, "{\"role\":\"bot\",\"content\":\"hi\"}");
        assertThat(badRole.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(badRole).path("param").asText()).isEqualTo("$.role");

        MvcResult badType = append(sessionId, "{\"role\":\"user\",\"type\":\"fatal\",\"content\":\"hi\"}");
        assertThat(badType.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(badType).path("param").asText()).isEqualTo("$.type");

        MvcResult noContent = append(sessionId, "{\"role\":\"user\"}");
        assertThat(noContent.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noContent).path("param").asText()).isEqualTo("$.content");

        MvcResult emptyBody = append(sessionId, "");
        assertThat(emptyBody.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(emptyBody).path("param").asText()).isEqualTo("$.body");

        StringBuilder longContent = new StringBuilder("{\"role\":\"user\",\"content\":\"");
        longContent.append("a".repeat(8001)).append("\"}");
        MvcResult tooLong = append(sessionId, longContent.toString());
        assertThat(tooLong.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(tooLong).path("param").asText()).isEqualTo("$.content");

        assertThat(count("SELECT COUNT(*) FROM agent_checkout_message WHERE session_id = ?", sessionId)).isZero();
    }

    @Test
    @DisplayName("消息接口中间件与状态：401、缺幂等键 400、会话不存在/过期 404、已知幂等重放")
    void messageMiddlewareAndState() throws Exception {
        String sessionId = createSessionId();
        String body = "{\"role\":\"user\",\"content\":\"你好\"}";

        MvcResult noAuth = mockMvc.perform(post("/checkout_sessions/" + sessionId + "/messages")
                .header("API-Version", VERSION).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(noAuth.getResponse().getStatus()).isEqualTo(401);

        MvcResult noIdem = mockMvc.perform(post("/checkout_sessions/" + sessionId + "/messages")
                .header("Authorization", "Bearer " + API_KEY).header("API-Version", VERSION)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(noIdem.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noIdem).path("param").asText()).isEqualTo("@header.Idempotency-Key");

        MvcResult missingSession = append("cs_not_exists", body);
        assertThat(missingSession.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(missingSession).path("code").asText()).isEqualTo("SESSION_NOT_FOUND");

        MvcResult missingList = perform(get("/checkout_sessions/cs_not_exists/messages"), null);
        assertThat(missingList.getResponse().getStatus()).isEqualTo(404);

        String key = UUID.randomUUID().toString();
        MvcResult first = append(sessionId, body, key);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        MvcResult replay = append(sessionId, body, key);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(count("SELECT COUNT(*) FROM agent_checkout_message WHERE session_id = ?", sessionId))
                .isEqualTo(1);

        jdbcTemplate.update("UPDATE agent_checkout_session SET expires_at = DATEADD('MINUTE', -1, LOCALTIMESTAMP) "
                + "WHERE id = ?", sessionId);
        MvcResult expired = append(sessionId, body);
        assertThat(expired.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(expired).path("code").asText()).isEqualTo("SESSION_NOT_FOUND");
    }
}
