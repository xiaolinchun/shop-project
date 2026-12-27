package com.shop.online_shop.agent.checkout;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.online_shop.agent.entity.AgentCheckoutSession;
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
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 阶段三 · 结算会话基础接口集成测试（A 交付：POST /checkout_sessions + GET /checkout_sessions/{id}）。
 *
 * 覆盖：中间件复用（鉴权/版本头/幂等）、line_items 创建与金额整数分、活动价取价、
 * 快照冻结（改价后 GET 不变）、cart_id 关联购物车（继承邮箱/互斥/异常）、参数校验、
 * 幂等重放与同键异体 409、DB 层幂等兜底、GET 权威状态/过期/完成/取消/消息流。
 */
@SpringBootTest(properties = {"app.agent.api-keys=test-agent-key"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AgentCheckoutSessionApiTest {

    private static final String API_KEY = "test-agent-key";
    private static final String VERSION = "2026-11-19";
    private static final String BASE_URL = "http://localhost:8080";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 同一测试事务内改库后清 MyBatis 一级缓存，模拟真实请求的独立会话 */
    @Autowired
    private AgentCheckoutSessionMapper checkoutSessionMapper;

    private void flushMybatisCache(String sessionId) {
        checkoutSessionMapper.update(null, new LambdaUpdateWrapper<AgentCheckoutSession>()
                .eq(AgentCheckoutSession::getId, sessionId)
                .setSql("updated_at = updated_at"));
    }

    // ===================== 辅助方法 =====================

    private MvcResult perform(MockHttpServletRequestBuilder builder) throws Exception {
        return mockMvc.perform(builder
                .header("Authorization", "Bearer " + API_KEY)
                .header("API-Version", VERSION)).andReturn();
    }

    private MvcResult create(String body) throws Exception {
        return create(UUID.randomUUID().toString(), body);
    }

    private MvcResult create(String idemKey, String body) throws Exception {
        return perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", idemKey)
                .content(body));
    }

    private MvcResult getSession(String id) throws Exception {
        return perform(get("/checkout_sessions/" + id));
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String createSessionId(String body) throws Exception {
        MvcResult result = create(body);
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        return json(result).path("id").asText();
    }

    private int sessionRows() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM agent_checkout_session", Integer.class);
        return count == null ? 0 : count;
    }

    private int sessionItemRows() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM agent_checkout_session_item", Integer.class);
        return count == null ? 0 : count;
    }

    private void insertCart(String cartId, String email, String status, int expireHours) {
        jdbcTemplate.update("""
                        INSERT INTO agent_cart (id, buyer_email, currency, status, expires_at, created_at, updated_at)
                        VALUES (?, ?, 'CNY', ?, DATEADD('HOUR', ?, LOCALTIMESTAMP), LOCALTIMESTAMP, LOCALTIMESTAMP)
                        """,
                cartId, email, status, expireHours);
    }

    private void insertCartItem(String itemId, String cartId, String skuCode, String skuName,
                                long unitPriceCents, int quantity, int sortNo) {
        jdbcTemplate.update("""
                        INSERT INTO agent_cart_item
                            (id, cart_id, sku_code, sku_name, unit_price_cents, quantity, sort_no, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, LOCALTIMESTAMP, LOCALTIMESTAMP)
                        """,
                itemId, cartId, skuCode, skuName, unitPriceCents, quantity, sortNo);
    }

    // ===================== 中间件复用 =====================

    @Test
    @DisplayName("POST /checkout_sessions 无 Authorization → 401 UNAUTHORIZED，不建会话")
    void create_withoutAuth() throws Exception {
        MvcResult r = mockMvc.perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .header("API-Version", VERSION)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .content("{}")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
        JsonNode body = json(r);
        assertThat(body.path("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("POST /checkout_sessions 缺 Idempotency-Key → 400 INVALID_PARAMS，不建会话")
    void create_withoutIdempotencyKey() throws Exception {
        MvcResult r = perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"));
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        JsonNode body = json(r);
        assertThat(body.path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(body.path("param").asText()).isEqualTo("@header.Idempotency-Key");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("API-Version 不符 → 400 INVALID_PARAMS，定位 @header.API-Version")
    void create_wrongApiVersion() throws Exception {
        MvcResult r = mockMvc.perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + API_KEY)
                .header("API-Version", "2020-01-01")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .content("{}")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("$.headers.API-Version");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("GET /checkout_sessions/{id} 无 Authorization → 401 UNAUTHORIZED")
    void get_withoutAuth() throws Exception {
        MvcResult r = mockMvc.perform(get("/checkout_sessions/cs_any")
                .header("API-Version", VERSION)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(r).path("code").asText()).isEqualTo("UNAUTHORIZED");
    }

    // ===================== 创建 · line_items 模式 =====================

    @Test
    @DisplayName("创建两行会话 → 201，行快照/整数分/活动价/合计/links 全部正确")
    void create_withLineItems() throws Exception {
        MvcResult r = create("""
                {"buyer":{"id":"buyer-01","name":"顾客","email":"buyer@example.com","phone":"13800138000"},
                 "line_items":[
                   {"id":"P-1-256G-BK","quantity":2},
                   {"id":"P-6-SALE","quantity":1}
                 ],
                 "currency":"CNY"}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = json(r);

        String id = body.path("id").asText();
        assertThat(id).startsWith("cs_");
        assertThat(body.path("status").asText()).isEqualTo("in_progress");
        assertThat(body.path("currency").asText()).isEqualTo("CNY");
        assertThat(body.path("messages").isArray()).isTrue();
        assertThat(body.path("messages")).isEmpty();
        assertThat(body.has("order")).isFalse();

        assertThat(body.path("line_items")).hasSize(2);
        JsonNode first = body.path("line_items").get(0);
        assertThat(first.path("id").asText()).isEqualTo("P-1-256G-BK");
        assertThat(first.path("name").asText()).contains("iPhone 15");
        assertThat(first.path("quantity").asInt()).isEqualTo(2);
        assertThat(first.path("unit_price").asLong()).isEqualTo(599900L);
        assertThat(first.path("unit_price").isIntegralNumber()).isTrue();
        assertThat(first.path("line_total").asLong()).isEqualTo(1199800L);

        // 活动期内取活动价 129900（分）
        JsonNode second = body.path("line_items").get(1);
        assertThat(second.path("id").asText()).isEqualTo("P-6-SALE");
        assertThat(second.path("unit_price").asLong()).isEqualTo(129900L);
        assertThat(second.path("line_total").asLong()).isEqualTo(129900L);

        // 结算会话 totals 使用 label（区别于购物车的 type），金额为整数分
        assertThat(body.path("totals")).hasSize(1);
        assertThat(body.path("totals").get(0).path("label").asText()).isEqualTo("subtotal");
        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(1329700L);
        assertThat(body.path("totals").get(0).path("amount").isIntegralNumber()).isTrue();

        // links：self 始终存在；in_progress 追加 complete
        assertThat(body.path("links")).hasSize(2);
        assertThat(body.path("links").get(0).path("rel").asText()).isEqualTo("self");
        assertThat(body.path("links").get(0).path("href").asText())
                .isEqualTo(BASE_URL + "/checkout_sessions/" + id);
        assertThat(body.path("links").get(1).path("rel").asText()).isEqualTo("complete");
        assertThat(body.path("links").get(1).path("href").asText())
                .isEqualTo(BASE_URL + "/checkout_sessions/" + id + "/complete");

        assertThat(body.path("buyer").path("id").asText()).isEqualTo("buyer-01");
        assertThat(body.path("buyer").path("name").asText()).isEqualTo("顾客");
        assertThat(body.path("buyer").path("email").asText()).isEqualTo("buyer@example.com");
        assertThat(body.path("buyer").path("phone").asText()).isEqualTo("13800138000");
        assertThat(body.path("expires_at").asText()).endsWith("Z");

        // 落库校验：金额快照 + 行快照 + 状态
        assertThat(jdbcTemplate.queryForObject(
                "SELECT subtotal_cents FROM agent_checkout_session WHERE id = ?", Long.class, id))
                .isEqualTo(1329700L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT total_cents FROM agent_checkout_session WHERE id = ?", Long.class, id))
                .isEqualTo(1329700L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT buyer_phone FROM agent_checkout_session WHERE id = ?", String.class, id))
                .isEqualTo("13800138000");
        assertThat(sessionItemRows()).isEqualTo(2);
    }

    @Test
    @DisplayName("quantity 缺省按 1 处理；未传 buyer 时响应不输出 buyer 字段")
    void create_quantityDefaultsToOne_withoutBuyer() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-5-STD"}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = json(r);
        assertThat(body.path("line_items").get(0).path("quantity").asInt()).isEqualTo(1);
        assertThat(body.path("line_items").get(0).path("unit_price").asLong()).isEqualTo(19900L);
        assertThat(body.path("line_items").get(0).path("line_total").asLong()).isEqualTo(19900L);
        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(19900L);
        assertThat(body.has("buyer")).isFalse();
        assertThat(body.has("order")).isFalse();
    }

    @Test
    @DisplayName("多行按请求顺序落库（sort_no 递增）")
    void create_multiLineKeepsOrder() throws Exception {
        String sessionId = createSessionId("""
                {"line_items":[
                  {"id":"P-6-SALE","quantity":1},
                  {"id":"P-5-STD","quantity":3},
                  {"id":"P-1-512G-TI","quantity":1}
                ]}
                """);
        JsonNode body = json(getSession(sessionId));
        assertThat(body.path("line_items")).hasSize(3);
        assertThat(body.path("line_items").get(0).path("id").asText()).isEqualTo("P-6-SALE");
        assertThat(body.path("line_items").get(1).path("id").asText()).isEqualTo("P-5-STD");
        assertThat(body.path("line_items").get(2).path("id").asText()).isEqualTo("P-1-512G-TI");
        // 129900 + 19900*3 + 729900 = 919500
        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(919500L);
    }

    @Test
    @DisplayName("quantity 为小数 1.5 → 400 INVALID_PARAMS，不建会话")
    void create_fractionQuantityRejected() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-1-256G-BK","quantity":1.5}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("quantity=0 / 1000 → 400 INVALID_PARAMS，定位 $.line_items[0].quantity")
    void create_invalidQuantity() throws Exception {
        MvcResult zero = create("""
                {"line_items":[{"id":"P-1-256G-BK","quantity":0}]}
                """);
        assertThat(zero.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(zero).path("param").asText()).isEqualTo("$.line_items[0].quantity");

        MvcResult tooMany = create("""
                {"line_items":[{"id":"P-1-256G-BK","quantity":1000}]}
                """);
        assertThat(tooMany.getResponse().getStatus()).isEqualTo(400);
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("{} 或 line_items=[] → 400 INVALID_PARAMS，定位 $.line_items")
    void create_emptyLineItems() throws Exception {
        MvcResult emptyBody = create("{}");
        assertThat(emptyBody.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(emptyBody).path("param").asText()).isEqualTo("$.line_items");

        MvcResult emptyList = create("""
                {"line_items":[]}
                """);
        assertThat(emptyList.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(emptyList).path("param").asText()).isEqualTo("$.line_items");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("缺行 id → 400 INVALID_PARAMS，定位 $.line_items[0].id")
    void create_missingLineId() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"quantity":1}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("$.line_items[0].id");
    }

    @Test
    @DisplayName("line_items 重复 SKU → 400 INVALID_PARAMS，定位第二行")
    void create_duplicateSku() throws Exception {
        MvcResult r = create("""
                {"line_items":[
                  {"id":"P-1-256G-BK","quantity":1},
                  {"id":"P-1-256G-BK","quantity":2}
                ]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(json(r).path("param").asText()).isEqualTo("$.line_items[1].id");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("SKU 不存在 → 404 PRODUCT_NOT_FOUND，不建会话")
    void create_unknownSku() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-999-NO","quantity":1}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(404);
        JsonNode body = json(r);
        assertThat(body.path("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
        assertThat(body.path("param").asText()).isEqualTo("$.line_items[0].id");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("已下架 SKU（不在 v_agent_sku_sellable）→ 404 PRODUCT_NOT_FOUND")
    void create_offlineSku() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-4-STD","quantity":1}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(r).path("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
    }

    @Test
    @DisplayName("currency 非 CNY → 400 INVALID_PARAMS")
    void create_currencyNotSupported() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-5-STD","quantity":1}],"currency":"USD"}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("$.currency");
    }

    @Test
    @DisplayName("buyer.email 非法 / buyer.id 超长 / buyer.phone 超长 → 400 INVALID_PARAMS")
    void create_invalidBuyer() throws Exception {
        MvcResult badEmail = create("""
                {"line_items":[{"id":"P-5-STD","quantity":1}],"buyer":{"email":"not-an-email"}}
                """);
        assertThat(badEmail.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(badEmail).path("param").asText()).isEqualTo("$.buyer.email");

        String longId = "a".repeat(129);
        MvcResult longBuyerId = create("{\"line_items\":[{\"id\":\"P-5-STD\",\"quantity\":1}],"
                + "\"buyer\":{\"id\":\"" + longId + "\"}}");
        assertThat(longBuyerId.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(longBuyerId).path("param").asText()).isEqualTo("$.buyer.id");

        String longPhone = "1".repeat(65);
        MvcResult longBuyerPhone = create("{\"line_items\":[{\"id\":\"P-5-STD\",\"quantity\":1}],"
                + "\"buyer\":{\"phone\":\"" + longPhone + "\"}}");
        assertThat(longBuyerPhone.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(longBuyerPhone).path("param").asText()).isEqualTo("$.buyer.phone");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("callback_url 非 http(s) → 400 INVALID_PARAMS")
    void create_invalidCallbackUrl() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-5-STD","quantity":1}],"callback_url":"ftp://example.com/hook"}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("$.callback_url");
    }

    @Test
    @DisplayName("空请求体 / 非法 JSON → 400 INVALID_PARAMS，定位 $.body")
    void create_emptyOrMalformedBody() throws Exception {
        MvcResult empty = perform(post("/checkout_sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", UUID.randomUUID().toString()));
        assertThat(empty.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(empty).path("param").asText()).isEqualTo("$.body");

        MvcResult malformed = create("{not-json");
        assertThat(malformed.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(malformed).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("callback_url 落库；expires_at = created_at + 60 分钟；回调状态初始 NONE")
    void create_callbackPersistedAndTtl() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-5-STD","quantity":1}],
                 "callback_url":"https://agent.example.com/hooks/checkout"}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        String id = json(r).path("id").asText();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT callback_url FROM agent_checkout_session WHERE id = ?", String.class, id))
                .isEqualTo("https://agent.example.com/hooks/checkout");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT callback_status FROM agent_checkout_session WHERE id = ?", String.class, id))
                .isEqualTo("NONE");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT callback_attempts FROM agent_checkout_session WHERE id = ?", Integer.class, id))
                .isZero();

        LocalDateTime createdAt = jdbcTemplate.queryForObject(
                "SELECT created_at FROM agent_checkout_session WHERE id = ?", LocalDateTime.class, id);
        LocalDateTime expiresAt = jdbcTemplate.queryForObject(
                "SELECT expires_at FROM agent_checkout_session WHERE id = ?", LocalDateTime.class, id);
        assertThat(Duration.between(createdAt, expiresAt).toMinutes()).isEqualTo(60L);
    }

    // ===================== 创建 · cart_id 关联购物车 =====================

    @Test
    @DisplayName("cart_id 创建 → 行取自购物车，单价按 SKU 当前适用价（非购物车旧价），继承购物车邮箱")
    void create_fromCart() throws Exception {
        String cartId = "cart_checkout_01";
        insertCart(cartId, "cart-owner@example.com", "ACTIVE", 24);
        // 故意写入旧价 159900，验证结算以 v_agent_sku_sellable 当前适用价为准
        insertCartItem("ci_1", cartId, "P-6-SALE", "AirPods Pro 2 活动款", 159900L, 2, 0);
        insertCartItem("ci_2", cartId, "P-5-STD", "二手山地自行车 标准版", 19900L, 1, 1);

        MvcResult r = create("""
                {"cart_id":"cart_checkout_01","buyer":{"name":"小王"}}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = json(r);
        String id = body.path("id").asText();
        assertThat(id).startsWith("cs_");
        assertThat(body.path("line_items")).hasSize(2);

        JsonNode first = body.path("line_items").get(0);
        assertThat(first.path("id").asText()).isEqualTo("P-6-SALE");
        assertThat(first.path("name").asText()).contains("AirPods Pro 2");
        assertThat(first.path("unit_price").asLong()).isEqualTo(129900L);
        assertThat(first.path("quantity").asInt()).isEqualTo(2);
        assertThat(first.path("line_total").asLong()).isEqualTo(259800L);

        JsonNode second = body.path("line_items").get(1);
        assertThat(second.path("id").asText()).isEqualTo("P-5-STD");
        assertThat(second.path("unit_price").asLong()).isEqualTo(19900L);
        assertThat(second.path("line_total").asLong()).isEqualTo(19900L);

        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(279700L);
        // buyer.email 未传时继承购物车归属邮箱；buyer.id 未传不输出
        assertThat(body.path("buyer").path("name").asText()).isEqualTo("小王");
        assertThat(body.path("buyer").path("email").asText()).isEqualTo("cart-owner@example.com");
        assertThat(body.path("buyer").has("id")).isFalse();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT cart_id FROM agent_checkout_session WHERE id = ?", String.class, id))
                .isEqualTo(cartId);
    }

    @Test
    @DisplayName("cart_id 与 line_items 同时提供 → 400 INVALID_PARAMS，定位 $.line_items")
    void create_cartAndLineItemsConflict() throws Exception {
        MvcResult r = create("""
                {"cart_id":"cart_whatever","line_items":[{"id":"P-5-STD","quantity":1}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("$.line_items");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("cart_id 不存在 / 已过期 / 已取消 → 404 CART_NOT_FOUND，定位 $.cart_id")
    void create_cartNotFoundOrInactive() throws Exception {
        MvcResult missing = create("""
                {"cart_id":"cart_missing"}
                """);
        assertThat(missing.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(missing).path("code").asText()).isEqualTo("CART_NOT_FOUND");
        assertThat(json(missing).path("param").asText()).isEqualTo("$.cart_id");

        insertCart("cart_expired", "e@example.com", "ACTIVE", -1);
        insertCartItem("ci_e", "cart_expired", "P-5-STD", "二手山地自行车 标准版", 19900L, 1, 0);
        MvcResult expired = create("""
                {"cart_id":"cart_expired"}
                """);
        assertThat(expired.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(expired).path("code").asText()).isEqualTo("CART_NOT_FOUND");

        insertCart("cart_canceled", "c@example.com", "CANCELED", 24);
        insertCartItem("ci_c", "cart_canceled", "P-5-STD", "二手山地自行车 标准版", 19900L, 1, 0);
        MvcResult canceled = create("""
                {"cart_id":"cart_canceled"}
                """);
        assertThat(canceled.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(canceled).path("code").asText()).isEqualTo("CART_NOT_FOUND");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("购物车为空 → 400 INVALID_PARAMS，定位 $.cart_id")
    void create_emptyCart() throws Exception {
        insertCart("cart_empty", "empty@example.com", "ACTIVE", 24);
        MvcResult r = create("""
                {"cart_id":"cart_empty"}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(json(r).path("param").asText()).isEqualTo("$.cart_id");
    }

    @Test
    @DisplayName("购物车含不可售 SKU → 404 PRODUCT_NOT_FOUND，定位 $.cart_id")
    void create_cartWithOfflineSku() throws Exception {
        insertCart("cart_offline", "o@example.com", "ACTIVE", 24);
        insertCartItem("ci_o", "cart_offline", "P-4-STD", "iPad Air 5 标准版", 389900L, 1, 0);
        MvcResult r = create("""
                {"cart_id":"cart_offline"}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(r).path("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
        assertThat(json(r).path("param").asText()).isEqualTo("$.cart_id");
        assertThat(sessionRows()).isZero();
    }

    // ===================== 幂等 =====================

    @Test
    @DisplayName("同幂等键同体重放 → 201 + Idempotent-Replayed: true，响应一致且仅建 1 个会话")
    void create_idempotentReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = """
                {"line_items":[{"id":"P-1-256G-BK","quantity":1}]}
                """;
        MvcResult first = create(key, body);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        String firstBody = first.getResponse().getContentAsString(StandardCharsets.UTF_8);

        MvcResult replay = create(key, body);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(firstBody);
        assertThat(sessionRows()).isEqualTo(1);
        assertThat(sessionItemRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("同幂等键异体 → 409 ORDER_ALREADY_EXISTS / request_not_idempotent")
    void create_idempotentConflict() throws Exception {
        String key = UUID.randomUUID().toString();
        assertThat(create(key, """
                {"line_items":[{"id":"P-1-256G-BK","quantity":1}]}
                """).getResponse().getStatus()).isEqualTo(201);

        MvcResult conflict = create(key, """
                {"line_items":[{"id":"P-1-256G-BK","quantity":2}]}
                """);
        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        JsonNode body = json(conflict);
        assertThat(body.path("code").asText()).isEqualTo("ORDER_ALREADY_EXISTS");
        assertThat(body.path("type").asText()).isEqualTo("request_not_idempotent");
        assertThat(body.path("param").asText()).isEqualTo("@header.Idempotency-Key");
        assertThat(sessionRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("失败响应也按幂等键缓存重放（404 PRODUCT_NOT_FOUND + Replayed 头）")
    void create_errorResponseReplayed() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = """
                {"line_items":[{"id":"P-999-NO","quantity":1}]}
                """;
        MvcResult first = create(key, body);
        assertThat(first.getResponse().getStatus()).isEqualTo(404);

        MvcResult replay = create(key, body);
        assertThat(replay.getResponse().getStatus()).isEqualTo(404);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(json(replay).path("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
        assertThat(sessionRows()).isZero();
    }

    @Test
    @DisplayName("缓存被清理后 DB 幂等兜底：同键同体返回原会话、不重复建会话")
    void create_dbFallback_sameBody() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = """
                {"line_items":[{"id":"P-5-STD","quantity":1}]}
                """;
        MvcResult first = create(key, body);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        String firstId = json(first).path("id").asText();

        // 模拟中间件缓存超过 24h 被清理
        jdbcTemplate.update("DELETE FROM agent_idempotency WHERE idem_key = ?", key);

        MvcResult second = create(key, body);
        assertThat(second.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(second).path("id").asText()).isEqualTo(firstId);
        assertThat(sessionRows()).isEqualTo(1);
        assertThat(sessionItemRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("缓存被清理后 DB 幂等兜底：同键异体仍返回 409 ORDER_ALREADY_EXISTS")
    void create_dbFallback_differentBody() throws Exception {
        String key = UUID.randomUUID().toString();
        MvcResult first = create(key, """
                {"line_items":[{"id":"P-5-STD","quantity":1}]}
                """);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);

        jdbcTemplate.update("DELETE FROM agent_idempotency WHERE idem_key = ?", key);

        MvcResult conflict = create(key, """
                {"line_items":[{"id":"P-5-STD","quantity":2}]}
                """);
        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        JsonNode body = json(conflict);
        assertThat(body.path("code").asText()).isEqualTo("ORDER_ALREADY_EXISTS");
        assertThat(body.path("type").asText()).isEqualTo("request_not_idempotent");
        assertThat(body.path("param").asText()).isEqualTo("@header.Idempotency-Key");
        assertThat(sessionRows()).isEqualTo(1);
    }

    // ===================== 查询 =====================

    @Test
    @DisplayName("GET 已创建会话（不带 Idempotency-Key）→ 200，返回完整权威状态")
    void get_existingSession() throws Exception {
        String sessionId = createSessionId("""
                {"line_items":[{"id":"P-1-512G-TI","quantity":1}]}
                """);
        MvcResult r = getSession(sessionId);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(r.getResponse().getHeader("Idempotent-Replayed")).isNull();
        JsonNode body = json(r);
        assertThat(body.path("id").asText()).isEqualTo(sessionId);
        assertThat(body.path("status").asText()).isEqualTo("in_progress");
        assertThat(body.path("currency").asText()).isEqualTo("CNY");
        assertThat(body.path("line_items").get(0).path("id").asText()).isEqualTo("P-1-512G-TI");
        assertThat(body.path("line_items").get(0).path("unit_price").asLong()).isEqualTo(729900L);
        assertThat(body.path("line_items").get(0).path("line_total").asLong()).isEqualTo(729900L);
        assertThat(body.path("totals").get(0).path("label").asText()).isEqualTo("subtotal");
        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(729900L);
        assertThat(body.path("messages")).isEmpty();
        assertThat(body.path("links")).hasSize(2);
        assertThat(body.path("expires_at").asText()).endsWith("Z");
    }

    @Test
    @DisplayName("GET 不存在会话 → 404 SESSION_NOT_FOUND，定位 $.id")
    void get_notFound() throws Exception {
        MvcResult r = getSession("cs_does_not_exist");
        assertThat(r.getResponse().getStatus()).isEqualTo(404);
        JsonNode body = json(r);
        assertThat(body.path("code").asText()).isEqualTo("SESSION_NOT_FOUND");
        assertThat(body.path("param").asText()).isEqualTo("$.id");
    }

    @Test
    @DisplayName("GET 已过期会话 → 404 SESSION_NOT_FOUND")
    void get_expired() throws Exception {
        String sessionId = createSessionId("""
                {"line_items":[{"id":"P-5-STD","quantity":1}]}
                """);
        jdbcTemplate.update(
                "UPDATE agent_checkout_session SET expires_at = DATEADD('MINUTE', -1, LOCALTIMESTAMP) WHERE id = ?",
                sessionId);
        flushMybatisCache(sessionId);

        MvcResult r = getSession(sessionId);
        assertThat(r.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(r).path("code").asText()).isEqualTo("SESSION_NOT_FOUND");
        assertThat(json(r).path("param").asText()).isEqualTo("$.id");
    }

    @Test
    @DisplayName("快照冻结：创建后商品改价，GET 仍返回创建时点单价与金额")
    void get_snapshotPriceFrozen() throws Exception {
        String sessionId = createSessionId("""
                {"line_items":[{"id":"P-5-STD","quantity":2}]}
                """);
        jdbcTemplate.update("UPDATE product_sku SET price_cents = 99900 WHERE sku_code = 'P-5-STD'");
        flushMybatisCache(sessionId);

        JsonNode body = json(getSession(sessionId));
        assertThat(body.path("line_items").get(0).path("unit_price").asLong()).isEqualTo(19900L);
        assertThat(body.path("line_items").get(0).path("line_total").asLong()).isEqualTo(39800L);
        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(39800L);
    }

    @Test
    @DisplayName("completed 会话 GET → 200，输出 order（默认/自定义 permalink），links 仅 self")
    void get_completedSessionWithOrder() throws Exception {
        String sessionId = createSessionId("""
                {"line_items":[{"id":"P-5-STD","quantity":1}]}
                """);
        jdbcTemplate.update("""
                UPDATE agent_checkout_session
                SET status = 'completed', order_id = 100, order_no = '20261218-0001', completed_at = LOCALTIMESTAMP
                WHERE id = ?
                """, sessionId);
        flushMybatisCache(sessionId);

        JsonNode body = json(getSession(sessionId));
        assertThat(body.path("status").asText()).isEqualTo("completed");
        assertThat(body.path("order").path("id").asText()).isEqualTo("20261218-0001");
        assertThat(body.path("order").path("checkout_session_id").asText()).isEqualTo(sessionId);
        assertThat(body.path("order").path("permalink_url").asText()).isEqualTo(BASE_URL + "/buyer/orders");
        assertThat(body.path("links")).hasSize(1);
        assertThat(body.path("links").get(0).path("rel").asText()).isEqualTo("self");

        jdbcTemplate.update(
                "UPDATE agent_checkout_session SET order_permalink_url = ? WHERE id = ?",
                "https://shop.example.com/buyer/orders", sessionId);
        flushMybatisCache(sessionId);
        JsonNode custom = json(getSession(sessionId));
        assertThat(custom.path("order").path("permalink_url").asText())
                .isEqualTo("https://shop.example.com/buyer/orders");
    }

    @Test
    @DisplayName("canceled 会话 GET → 200 返回 canceled 状态，links 仅 self")
    void get_canceledSession() throws Exception {
        String sessionId = createSessionId("""
                {"line_items":[{"id":"P-5-STD","quantity":1}]}
                """);
        jdbcTemplate.update("""
                UPDATE agent_checkout_session SET status = 'canceled', canceled_at = LOCALTIMESTAMP WHERE id = ?
                """, sessionId);
        flushMybatisCache(sessionId);

        MvcResult r = getSession(sessionId);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(r);
        assertThat(body.path("status").asText()).isEqualTo("canceled");
        assertThat(body.path("links")).hasSize(1);
        assertThat(body.path("links").get(0).path("rel").asText()).isEqualTo("self");
        assertThat(body.has("order")).isFalse();
    }

    @Test
    @DisplayName("GET 返回 messages：按 seq 升序，字段结构与 UTC 时间正确")
    void get_withMessages() throws Exception {
        String sessionId = createSessionId("""
                {"line_items":[{"id":"P-5-STD","quantity":1}]}
                """);
        insertMessage("msg_b", sessionId, 2, "assistant", "info", "请确认收货地址", null);
        insertMessage("msg_a", sessionId, 1, "assistant", "warning", "库存紧张", "$.line_items[0]");

        JsonNode body = json(getSession(sessionId));
        assertThat(body.path("messages")).hasSize(2);

        JsonNode first = body.path("messages").get(0);
        assertThat(first.path("seq").asInt()).isEqualTo(1);
        assertThat(first.path("id").asText()).isEqualTo("msg_a");
        assertThat(first.path("role").asText()).isEqualTo("assistant");
        assertThat(first.path("type").asText()).isEqualTo("warning");
        assertThat(first.path("content").asText()).isEqualTo("库存紧张");
        assertThat(first.path("param").asText()).isEqualTo("$.line_items[0]");
        assertThat(first.path("created_at").asText()).endsWith("Z");

        JsonNode second = body.path("messages").get(1);
        assertThat(second.path("seq").asInt()).isEqualTo(2);
        assertThat(second.path("id").asText()).isEqualTo("msg_b");
        assertThat(second.has("param")).isFalse();
    }

    private void insertMessage(String id, String sessionId, int seq, String role, String type,
                               String content, String param) {
        jdbcTemplate.update("""
                        INSERT INTO agent_checkout_message
                            (id, session_id, seq, message_role, message_type, content, param_path, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, LOCALTIMESTAMP, LOCALTIMESTAMP)
                        """,
                id, sessionId, seq, role, type, content, param);
    }
}
