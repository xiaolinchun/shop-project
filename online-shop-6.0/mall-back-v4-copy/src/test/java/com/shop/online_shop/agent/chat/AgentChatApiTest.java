package com.shop.online_shop.agent.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.online_shop.agent.AgentApiException;
import com.shop.online_shop.agent.AgentErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * B · 阶段四商家智能体接口集成测试（POST /api/agent/chat）。
 *
 * 大模型通过 @MockBean 替换为可控桩，验证：协议契约、国产大模型接入点、
 * 商品语料注入、多轮历史持久化与续聊、参数校验、失败回滚、幂等重放。
 */
@SpringBootTest(properties = {"app.agent.api-keys=test-agent-key"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AgentChatApiTest {

    private static final String API_KEY = "test-agent-key";
    private static final String VERSION = "2026-11-19";
    private static final String URL = "/api/agent/chat";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private AgentChatModelClient chatModelClient;

    @BeforeEach
    void setUp() {
        reset(chatModelClient);
        when(chatModelClient.complete(anyList()))
                .thenReturn("AirPods Pro 2 支持主动降噪，在保期内可联系售后处理。");
    }

    private MvcResult perform(MockHttpServletRequestBuilder builder, String idemKey) throws Exception {
        MockHttpServletRequestBuilder b = builder
                .header("Authorization", "Bearer " + API_KEY)
                .header("API-Version", VERSION);
        if (idemKey != null) {
            b.header("Idempotency-Key", idemKey);
        }
        return mockMvc.perform(b).andReturn();
    }

    private MvcResult chat(String body) throws Exception {
        return chat(body, UUID.randomUUID().toString());
    }

    private MvcResult chat(String body, String idemKey) throws Exception {
        return perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body), idemKey);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    @SuppressWarnings("unchecked")
    private List<AgentChatModelMessage> captureMessages(int times) {
        ArgumentCaptor<List<AgentChatModelMessage>> captor = ArgumentCaptor.forClass(List.class);
        verify(chatModelClient, times(times)).complete(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("chat 200：返回 answer/products，商品语料注入提示词，用户与助手消息持久化")
    void chatReturnsAnswerAndPersistsMessages() throws Exception {
        String body = "{\"session_id\":\"s-b2-001\",\"question\":\"AirPods Pro 2 有降噪吗？\","
                + "\"context\":{\"product_id\":\"P-6-STD\"}}";
        MvcResult result = chat(body);
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode response = json(result);
        assertThat(response.path("answer").asText()).contains("主动降噪");
        assertThat(response.path("products").isArray()).isTrue();
        assertThat(response.path("products").toString()).contains("P-6-STD");

        List<AgentChatModelMessage> sent = captureMessages(1);
        assertThat(sent).hasSize(2);
        assertThat(sent.get(0).role()).isEqualTo("system");
        assertThat(sent.get(0).content()).contains("id=P-6-STD").contains("AirPods Pro 2").contains("159900");
        assertThat(sent.get(1).role()).isEqualTo("user");
        assertThat(sent.get(1).content()).isEqualTo("AirPods Pro 2 有降噪吗？");

        assertThat(count("SELECT COUNT(*) FROM agent_chat_message WHERE chat_session_id = 's-b2-001'"))
                .isEqualTo(2);
        String userContent = jdbcTemplate.queryForObject(
                "SELECT content FROM agent_chat_message WHERE chat_session_id = 's-b2-001' AND seq = 1",
                String.class);
        assertThat(userContent).isEqualTo("AirPods Pro 2 有降噪吗？");
        String assistantRole = jdbcTemplate.queryForObject(
                "SELECT message_role FROM agent_chat_message WHERE chat_session_id = 's-b2-001' AND seq = 2",
                String.class);
        assertThat(assistantRole).isEqualTo("assistant");
        String productIds = jdbcTemplate.queryForObject(
                "SELECT product_ids FROM agent_chat_message WHERE chat_session_id = 's-b2-001' AND seq = 2",
                String.class);
        assertThat(productIds).contains("P-6-STD");
    }

    @Test
    @DisplayName("多轮对话：同一 session_id 续聊带上前轮历史，seq 持续递增")
    void multiTurnUsesPersistedHistory() throws Exception {
        String first = "{\"session_id\":\"s-b2-002\",\"question\":\"AirPods Pro 2 有降噪吗？\","
                + "\"context\":{\"product_id\":\"P-6-STD\"}}";
        when(chatModelClient.complete(anyList()))
                .thenReturn("AirPods Pro 2 支持主动降噪。")
                .thenReturn("在保期内可联系售后。");
        assertThat(chat(first).getResponse().getStatus()).isEqualTo(200);

        String second = "{\"session_id\":\"s-b2-002\",\"question\":\"保修多久？\"}";
        MvcResult secondResult = chat(second);
        assertThat(secondResult.getResponse().getStatus()).isEqualTo(200);
        // 第二轮未传 context.product_id，应从上一轮 assistant.product_ids 延续商品上下文
        assertThat(json(secondResult).path("products").toString()).contains("P-6-STD");

        ArgumentCaptor<List<AgentChatModelMessage>> captor = ArgumentCaptor.forClass(List.class);
        verify(chatModelClient, times(2)).complete(captor.capture());
        List<AgentChatModelMessage> secondTurn = captor.getAllValues().get(1);
        assertThat(secondTurn).hasSize(4);
        assertThat(secondTurn.get(0).role()).isEqualTo("system");
        assertThat(secondTurn.get(0).content()).contains("id=P-6-STD");
        assertThat(secondTurn.get(1).role()).isEqualTo("user");
        assertThat(secondTurn.get(1).content()).isEqualTo("AirPods Pro 2 有降噪吗？");
        assertThat(secondTurn.get(2).role()).isEqualTo("assistant");
        assertThat(secondTurn.get(2).content()).contains("主动降噪");
        assertThat(secondTurn.get(3).role()).isEqualTo("user");
        assertThat(secondTurn.get(3).content()).isEqualTo("保修多久？");

        assertThat(count("SELECT COUNT(*) FROM agent_chat_message WHERE chat_session_id = 's-b2-002'"))
                .isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM agent_chat_message WHERE chat_session_id = 's-b2-002' AND seq = 4"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("context.history 回退：无持久化历史时使用平台传入历史")
    void fallsBackToSuppliedHistory() throws Exception {
        String body = "{\"session_id\":\"s-b2-003\",\"question\":\"可以刻字吗？\","
                + "\"context\":{\"product_id\":\"P-6-STD\",\"history\":["
                + "{\"role\":\"user\",\"content\":\"你好\"},{\"role\":\"assistant\",\"content\":\"您好，请问想了解什么？\"}]}}";
        assertThat(chat(body).getResponse().getStatus()).isEqualTo(200);
        List<AgentChatModelMessage> sent = captureMessages(1);
        assertThat(sent).hasSize(4);
        assertThat(sent.get(1).content()).isEqualTo("你好");
        assertThat(sent.get(2).role()).isEqualTo("assistant");
        assertThat(sent.get(3).content()).isEqualTo("可以刻字吗？");
        // 平台传入的历史不重复落库，只落当前一问一答
        assertThat(count("SELECT COUNT(*) FROM agent_chat_message WHERE chat_session_id = 's-b2-003'"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("参数容错：空体仍 400；缺 session_id/question、非法 history、字段别名都降级为 200")
    void chatValidation() throws Exception {
        MvcResult emptyBody = chat("");
        assertThat(emptyBody.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(emptyBody).path("param").asText()).isEqualTo("$.body");

        // 平台"测试连接"可能只带 question：自动生成 session_id
        MvcResult noSession = chat("{\"question\":\"你好\"}");
        assertThat(noSession.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(noSession).path("answer").asText()).isNotBlank();

        // 只带 session_id：用默认问候语兜底
        MvcResult noQuestion = chat("{\"session_id\":\"s-b2-004\"}");
        assertThat(noQuestion.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(noQuestion).path("answer").asText()).isNotBlank();

        // 历史条目非法只跳过，不影响本次回答
        MvcResult badHistoryRole = chat("{\"session_id\":\"s-b2-004\",\"question\":\"你好\","
                + "\"context\":{\"history\":[{\"role\":\"tool\",\"content\":\"x\"}]}}");
        assertThat(badHistoryRole.getResponse().getStatus()).isEqualTo(200);

        MvcResult emptyHistoryContent = chat("{\"session_id\":\"s-b2-004\",\"question\":\"你好\","
                + "\"context\":{\"history\":[{\"role\":\"user\",\"content\":\" \"}]}}");
        assertThat(emptyHistoryContent.getResponse().getStatus()).isEqualTo(200);

        // 字段别名兼容：sessionId + message
        MvcResult alias = chat("{\"sessionId\":\"s-b2-005\",\"message\":\"有现货吗？\"}");
        assertThat(alias.getResponse().getStatus()).isEqualTo(200);
        assertThat(count("SELECT COUNT(*) FROM agent_chat_message WHERE chat_session_id = 's-b2-005'"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("大模型调用失败：500 INTERNAL_ERROR，不留下半截对话")
    void modelFailureRollsBackMessages() throws Exception {
        when(chatModelClient.complete(anyList()))
                .thenThrow(new AgentApiException(AgentErrorCode.INTERNAL_ERROR, "模型不可用", null));
        MvcResult result = chat("{\"session_id\":\"s-b2-005\",\"question\":\"你好\"}");
        assertThat(result.getResponse().getStatus()).isEqualTo(500);
        JsonNode body = json(result);
        assertThat(body.path("type").asText()).isEqualTo("processing_error");
        assertThat(body.path("code").asText()).isEqualTo("INTERNAL_ERROR");
        assertThat(count("SELECT COUNT(*) FROM agent_chat_message WHERE chat_session_id = 's-b2-005'"))
                .isZero();
    }

    @Test
    @DisplayName("中间件：无鉴权 401、缺版本 400、缺幂等键 400")
    void chatMiddleware() throws Exception {
        String body = "{\"session_id\":\"s-b2-006\",\"question\":\"你好\"}";
        MvcResult noAuth = mockMvc.perform(post(URL).header("API-Version", VERSION)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(noAuth.getResponse().getStatus()).isEqualTo(401);

        MvcResult noVersion = mockMvc.perform(post(URL).header("Authorization", "Bearer " + API_KEY)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(noVersion.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noVersion).path("param").asText()).isEqualTo("$.headers.API-Version");

        MvcResult noIdem = mockMvc.perform(post(URL).header("Authorization", "Bearer " + API_KEY)
                .header("API-Version", VERSION)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(noIdem.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noIdem).path("param").asText()).isEqualTo("@header.Idempotency-Key");
    }

    @Test
    @DisplayName("幂等重放：同键同体返回首次响应 + Idempotent-Replayed，不重复落库/调模型")
    void chatIdempotentReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = "{\"session_id\":\"s-b2-007\",\"question\":\"有货吗？\"}";
        MvcResult first = chat(body, key);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        MvcResult replay = chat(body, key);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        verify(chatModelClient, times(1)).complete(anyList());
        assertThat(count("SELECT COUNT(*) FROM agent_chat_message WHERE chat_session_id = 's-b2-007'"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("context.product_id 不存在/下架仍可回答，products 为空数组")
    void chatWithUnknownProduct() throws Exception {
        MvcResult result = chat("{\"session_id\":\"s-b2-008\",\"question\":\"这个怎么样？\","
                + "\"context\":{\"product_id\":\"P-4-STD\"}}");
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(result).path("answer").asText()).isNotBlank();
        assertThat(json(result).path("products").isArray()).isTrue();
        assertThat(json(result).path("products")).isEmpty();
    }
}
