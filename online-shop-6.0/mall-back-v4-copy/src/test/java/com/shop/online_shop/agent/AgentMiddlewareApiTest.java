package com.shop.online_shop.agent;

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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Agent 接入中间件测试（交付标准：中间件稳定可用）。
 *
 * 覆盖：鉴权（缺失/错误）、版本头（缺失/错误）、幂等（缺键、键非法、
 * 首次执行、同键重放返回首次响应 + Idempotent-Replayed 头、不同键相互独立）。
 *
 * 端点使用测试专用的 POST /api/agent/echo —— 阶段一生产代码没有 POST 接口，
 * 但中间件行为必须现在就验证，不能留到阶段二。
 */
@SpringBootTest(properties = {"app.agent.api-keys=test-agent-key"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AgentMiddlewareApiTest {

    private static final String API_KEY = "test-agent-key";
    private static final String VERSION = "2026-11-19";
    private static final String ECHO_URL = "/api/agent/echo";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private MvcResult request(String idemKey, String body, String apiKey, String version) throws Exception {
        MockHttpServletRequestBuilder builder = post(ECHO_URL)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (apiKey != null) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        if (version != null) {
            builder.header("API-Version", version);
        }
        if (idemKey != null) {
            builder.header("Idempotency-Key", idemKey);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private int idemRows() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM agent_idempotency", Integer.class);
        return count == null ? 0 : count;
    }

    // ===================== 鉴权 / 版本头 =====================

    @Test
    @DisplayName("无 Authorization → 401 UNAUTHORIZED")
    void missingToken() throws Exception {
        MvcResult r = request(UUID.randomUUID().toString(), "{}", null, VERSION);
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
        JsonNode body = json(r);
        assertThat(body.path("type").asText()).isEqualTo("invalid_request");
        assertThat(body.path("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(body.path("param").asText()).isEqualTo("@header.Authorization");
    }

    @Test
    @DisplayName("错误 token → 401 UNAUTHORIZED")
    void wrongToken() throws Exception {
        MvcResult r = request(UUID.randomUUID().toString(), "{}", "wrong-key", VERSION);
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(r).path("code").asText()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    @DisplayName("缺 API-Version → 400 INVALID_PARAMS")
    void missingVersion() throws Exception {
        MvcResult r = request(UUID.randomUUID().toString(), "{}", API_KEY, null);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        JsonNode body = json(r);
        assertThat(body.path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(body.path("param").asText()).isEqualTo("$.headers.API-Version");
    }

    // ===================== 幂等校验 =====================

    @Test
    @DisplayName("POST 缺 Idempotency-Key → 400 INVALID_PARAMS")
    void missingIdempotencyKey() throws Exception {
        MvcResult r = request(null, "{}", API_KEY, VERSION);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        JsonNode body = json(r);
        assertThat(body.path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(body.path("param").asText()).isEqualTo("@header.Idempotency-Key");
        assertThat(idemRows()).isZero();
    }

    @Test
    @DisplayName("Idempotency-Key 非 UUID → 400 INVALID_PARAMS")
    void invalidIdempotencyKey() throws Exception {
        MvcResult r = request("not-a-uuid", "{}", API_KEY, VERSION);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(idemRows()).isZero();
    }

    @Test
    @DisplayName("首次 POST → 200，响应落库且无 Replayed 头")
    void firstRequestCachesResponse() throws Exception {
        String key = UUID.randomUUID().toString();
        MvcResult r = request(key, "{\"sku\":\"P-1-256G-BK\",\"quantity\":1}", API_KEY, VERSION);

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(r.getResponse().getHeader("Idempotent-Replayed")).isNull();
        assertThat(json(r).path("echo").path("sku").asText()).isEqualTo("P-1-256G-BK");
        assertThat(idemRows()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT response_code FROM agent_idempotency WHERE idem_key = ?", Integer.class, key))
                .isEqualTo(200);
    }

    @Test
    @DisplayName("同 Key 重放 → 返回首次响应 + Idempotent-Replayed: true，不产生新记录")
    void replayReturnsCachedResponse() throws Exception {
        String key = UUID.randomUUID().toString();
        MvcResult first = request(key, "{\"sku\":\"P-1-256G-BK\",\"quantity\":1}", API_KEY, VERSION);
        String firstBody = first.getResponse().getContentAsString(StandardCharsets.UTF_8);

        MvcResult replay = request(key, "{\"sku\":\"P-1-256G-BK\",\"quantity\":1}", API_KEY, VERSION);
        String replayBody = replay.getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        // 响应体与首次完全一致（servedAt 是每次真实执行都会变的值，一致即证明未重新执行）
        assertThat(replayBody).isEqualTo(firstBody);
        assertThat(idemRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("不同 Key → 各自独立执行")
    void differentKeysAreIndependent() throws Exception {
        MvcResult a = request(UUID.randomUUID().toString(), "{\"n\":1}", API_KEY, VERSION);
        MvcResult b = request(UUID.randomUUID().toString(), "{\"n\":2}", API_KEY, VERSION);

        assertThat(a.getResponse().getStatus()).isEqualTo(200);
        assertThat(b.getResponse().getStatus()).isEqualTo(200);
        assertThat(b.getResponse().getHeader("Idempotent-Replayed")).isNull();
        assertThat(idemRows()).isEqualTo(2);
    }

    @Test
    @DisplayName("鉴权失败时不写缓存（缓存只记录通过中间件的请求）")
    void unauthorizedRequestNotCached() throws Exception {
        request(UUID.randomUUID().toString(), "{}", "wrong-key", VERSION);
        assertThat(idemRows()).isZero();
    }
}
