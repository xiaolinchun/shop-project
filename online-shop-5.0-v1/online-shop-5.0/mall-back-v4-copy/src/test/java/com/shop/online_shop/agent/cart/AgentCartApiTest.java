package com.shop.online_shop.agent.cart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.shop.online_shop.agent.entity.AgentCart;
import com.shop.online_shop.mapper.AgentCartMapper;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * 阶段二 · 购物车 4 个接口集成测试（C 交付标准：cart 全套接口、单元自测结果）。
 *
 * 覆盖：鉴权/幂等中间件复用、创建(201)、查询、全量替换、取消、404 边界、
 * 数量/邮箱/重复行校验、不可售商品整单失败、价格估算（活动价/实时重算）、
 * 下架后行保留并标记 available=false、幂等重放、过期。
 */
@SpringBootTest(properties = {"app.agent.api-keys=test-agent-key"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AgentCartApiTest {

    private static final String API_KEY = "test-agent-key";
    private static final String VERSION = "2026-11-19";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 同一测试事务内改库后清 MyBatis 一级缓存，模拟真实请求的独立会话 */
    @Autowired
    private AgentCartMapper agentCartMapper;

    /** 执行一次 MyBatis UPDATE，触发其一级缓存失效 */
    private void flushMybatisCache(String cartId) {
        agentCartMapper.update(null, new LambdaUpdateWrapper<AgentCart>()
                .eq(AgentCart::getId, cartId)
                .setSql("updated_at = updated_at"));
    }

    // ===================== 辅助方法 =====================

    private MvcResult perform(MockHttpServletRequestBuilder builder) throws Exception {
        return mockMvc.perform(builder
                .header("Authorization", "Bearer " + API_KEY)
                .header("API-Version", VERSION)).andReturn();
    }

    private MvcResult create(String body) throws Exception {
        return perform(post("/carts")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .content(body));
    }

    private MvcResult create(String idemKey, String body) throws Exception {
        return perform(post("/carts")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", idemKey)
                .content(body));
    }

    private MvcResult getCart(String id) throws Exception {
        return perform(get("/carts/" + id));
    }

    private MvcResult putCart(String id, String body) throws Exception {
        return perform(put("/carts/" + id)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private MvcResult cancel(String id, String idemKey) throws Exception {
        return perform(post("/carts/" + id + "/cancel")
                .header("Idempotency-Key", idemKey));
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String createCartId(String body) throws Exception {
        MvcResult result = create(body);
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        return json(result).path("id").asText();
    }

    private int cartRows() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM agent_cart", Integer.class);
        return count == null ? 0 : count;
    }

    // ===================== 中间件复用 =====================

    @Test
    @DisplayName("POST /carts 无 Authorization → 401 UNAUTHORIZED")
    void create_withoutAuth() throws Exception {
        MvcResult r = mockMvc.perform(post("/carts")
                .contentType(MediaType.APPLICATION_JSON)
                .header("API-Version", VERSION)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .content("{}")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(r).path("code").asText()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    @DisplayName("POST /carts 缺 Idempotency-Key → 400 INVALID_PARAMS")
    void create_withoutIdempotencyKey() throws Exception {
        MvcResult r = perform(post("/carts")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"));
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        JsonNode body = json(r);
        assertThat(body.path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(body.path("param").asText()).isEqualTo("@header.Idempotency-Key");
        assertThat(cartRows()).isZero();
    }

    // ===================== 创建 =====================

    @Test
    @DisplayName("创建空购物车 → 201，line_items 为空、合计 0、CNY、含 continue_url/expires_at")
    void create_emptyCart() throws Exception {
        MvcResult r = create("{}");
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = json(r);
        assertThat(body.path("id").asText()).startsWith("cart_");
        assertThat(body.path("line_items").isArray()).isTrue();
        assertThat(body.path("line_items")).isEmpty();
        assertThat(body.path("currency").asText()).isEqualTo("CNY");
        assertThat(body.path("totals").get(0).path("type").asText()).isEqualTo("subtotal");
        assertThat(body.path("totals").get(0).path("amount").asLong()).isZero();
        assertThat(body.path("totals").get(1).path("type").asText()).isEqualTo("total");
        assertThat(body.path("totals").get(1).path("amount").asLong()).isZero();
        assertThat(body.path("continue_url").asText())
                .isEqualTo("http://localhost:8080/cart/" + body.path("id").asText());
        assertThat(body.path("expires_at").asText()).endsWith("Z");
    }

    @Test
    @DisplayName("创建两行购物车 → 行结构/单价/行小计/总计均正确（整数分）")
    void create_withLines() throws Exception {
        MvcResult r = create("""
                {"line_items":[
                  {"id":"P-1-256G-BK","quantity":2},
                  {"id":"P-6-SALE","quantity":1}
                ],"buyer":{"email":"buyer@example.com"}}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = json(r);
        assertThat(body.path("line_items")).hasSize(2);

        JsonNode first = body.path("line_items").get(0);
        assertThat(first.path("id").asText()).startsWith("li_");
        assertThat(first.path("item").path("id").asText()).isEqualTo("P-1-256G-BK");
        assertThat(first.path("item").path("name").asText()).contains("iPhone 15");
        assertThat(first.path("item").path("unit_amount").asLong()).isEqualTo(599900L);
        assertThat(first.path("quantity").asInt()).isEqualTo(2);
        assertThat(first.path("totals").get(0).path("type").asText()).isEqualTo("subtotal");
        assertThat(first.path("totals").get(0).path("amount").asLong()).isEqualTo(1199800L);
        assertThat(first.path("available").asBoolean()).isTrue();

        assertThat(body.path("buyer").path("email").asText()).isEqualTo("buyer@example.com");
        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(1329700L);
        assertThat(body.path("totals").get(1).path("amount").asLong()).isEqualTo(1329700L);
    }

    @Test
    @DisplayName("活动期内取活动价 → P-6-SALE unit_amount=129900（分）")
    void create_usesSalePrice() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-6-SALE","quantity":1}]}
                """);
        JsonNode item = json(r).path("line_items").get(0);
        assertThat(item.path("item").path("unit_amount").asLong()).isEqualTo(129900L);
    }

    @Test
    @DisplayName("quantity 缺省按 1 处理")
    void create_quantityDefaultsToOne() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-5-STD"}]}
                """);
        assertThat(json(r).path("line_items").get(0).path("quantity").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("quantity=0 / 1000 → 400 INVALID_PARAMS，定位 $.line_items[i].quantity")
    void create_invalidQuantity() throws Exception {
        MvcResult zero = create("""
                {"line_items":[{"id":"P-1-256G-BK","quantity":0}]}
                """);
        assertThat(zero.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(zero).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(json(zero).path("param").asText()).isEqualTo("$.line_items[0].quantity");

        MvcResult tooMany = create("""
                {"line_items":[{"id":"P-1-256G-BK","quantity":1000}]}
                """);
        assertThat(tooMany.getResponse().getStatus()).isEqualTo(400);
        assertThat(cartRows()).isZero();
    }

    @Test
    @DisplayName("SKU 不存在 → 404 PRODUCT_NOT_FOUND，不创建购物车")
    void create_unknownSku() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-999-NO","quantity":1}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(404);
        JsonNode body = json(r);
        assertThat(body.path("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
        assertThat(body.path("param").asText()).isEqualTo("$.line_items[0].id");
        assertThat(cartRows()).isZero();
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
    @DisplayName("line_items 重复 SKU → 400 INVALID_PARAMS")
    void create_duplicateSku() throws Exception {
        MvcResult r = create("""
                {"line_items":[
                  {"id":"P-1-256G-BK","quantity":1},
                  {"id":"P-1-256G-BK","quantity":2}
                ]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("code").asText()).isEqualTo("INVALID_PARAMS");
    }

    @Test
    @DisplayName("缺行 id → 400 INVALID_PARAMS")
    void create_missingLineId() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"quantity":1}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("$.line_items[0].id");
    }

    @Test
    @DisplayName("buyer.email 非法 → 400 INVALID_PARAMS")
    void create_invalidEmail() throws Exception {
        MvcResult r = create("""
                {"line_items":[],"buyer":{"email":"not-an-email"}}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("$.buyer.email");
    }

    // ===================== 查询 =====================

    @Test
    @DisplayName("GET 已创建购物车 → 200 且 id 一致")
    void get_existingCart() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-1-512G-TI","quantity":1}]}
                """);
        MvcResult r = getCart(cartId);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(r).path("id").asText()).isEqualTo(cartId);
        assertThat(json(r).path("line_items").get(0).path("item").path("unit_amount").asLong())
                .isEqualTo(729900L);
    }

    @Test
    @DisplayName("GET 不存在 / 已过期购物车 → 404 CART_NOT_FOUND")
    void get_notFoundOrExpired() throws Exception {
        MvcResult missing = getCart("cart_does_not_exist");
        assertThat(missing.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(missing).path("code").asText()).isEqualTo("CART_NOT_FOUND");
        assertThat(json(missing).path("param").asText()).isEqualTo("$.id");

        String cartId = createCartId("{}");
        jdbcTemplate.update("UPDATE agent_cart SET expires_at = DATEADD('DAY', -1, LOCALTIMESTAMP) WHERE id = ?", cartId);
        MvcResult expired = getCart(cartId);
        assertThat(expired.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(expired).path("code").asText()).isEqualTo("CART_NOT_FOUND");
    }

    // ===================== 更新（全量替换） =====================

    @Test
    @DisplayName("PUT 全量替换 line_items → 200，旧行清除、合计重算、buyer 保留")
    void put_replacesAllLineItems() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-1-256G-BK","quantity":2}],"buyer":{"email":"b@example.com"}}
                """);
        MvcResult r = putCart(cartId, """
                {"line_items":[{"id":"P-5-STD","quantity":3}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(r);
        assertThat(body.path("line_items")).hasSize(1);
        assertThat(body.path("line_items").get(0).path("item").path("id").asText()).isEqualTo("P-5-STD");
        assertThat(body.path("line_items").get(0).path("item").path("unit_amount").asLong()).isEqualTo(19900L);
        assertThat(body.path("totals").get(1).path("amount").asLong()).isEqualTo(59700L);
        assertThat(body.path("buyer").path("email").asText()).isEqualTo("b@example.com");

        // 再次 GET 确认持久化结果
        JsonNode again = json(getCart(cartId));
        assertThat(again.path("line_items")).hasSize(1);
        assertThat(again.path("line_items").get(0).path("item").path("id").asText()).isEqualTo("P-5-STD");
    }

    @Test
    @DisplayName("PUT 不存在购物车 → 404 CART_NOT_FOUND")
    void put_cartNotFound() throws Exception {
        MvcResult r = putCart("cart_missing", """
                {"line_items":[{"id":"P-5-STD","quantity":1}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(r).path("code").asText()).isEqualTo("CART_NOT_FOUND");
    }

    @Test
    @DisplayName("PUT 含不可售 SKU → 404 且原购物车保持不变（整单失败）")
    void put_invalidSkuKeepsOriginal() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-1-256G-BK","quantity":1}]}
                """);
        MvcResult r = putCart(cartId, """
                {"line_items":[{"id":"P-999-NO","quantity":1}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(404);

        JsonNode original = json(getCart(cartId));
        assertThat(original.path("line_items")).hasSize(1);
        assertThat(original.path("line_items").get(0).path("item").path("id").asText())
                .isEqualTo("P-1-256G-BK");
    }

    // ===================== 取消 =====================

    @Test
    @DisplayName("POST cancel → 200 返回取消前最终状态；之后 GET → 404")
    void cancel_thenNotFound() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-1-256G-BK","quantity":2}]}
                """);
        MvcResult r = cancel(cartId, UUID.randomUUID().toString());
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(r);
        assertThat(body.path("id").asText()).isEqualTo(cartId);
        assertThat(body.path("line_items")).hasSize(1);
        assertThat(body.path("totals").get(1).path("amount").asLong()).isEqualTo(1199800L);

        MvcResult after = getCart(cartId);
        assertThat(after.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(after).path("code").asText()).isEqualTo("CART_NOT_FOUND");
    }

    @Test
    @DisplayName("重复取消（不同幂等键）→ 404 CART_NOT_FOUND")
    void cancel_alreadyCanceled() throws Exception {
        String cartId = createCartId("{}");
        assertThat(cancel(cartId, UUID.randomUUID().toString()).getResponse().getStatus()).isEqualTo(200);
        MvcResult second = cancel(cartId, UUID.randomUUID().toString());
        assertThat(second.getResponse().getStatus()).isEqualTo(404);
    }

    // ===================== 幂等重放 =====================

    @Test
    @DisplayName("POST /carts 同幂等键重放 → 返回首次响应 + Idempotent-Replayed，不重复建车")
    void create_idempotentReplay() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = """
                {"line_items":[{"id":"P-1-256G-BK","quantity":1}]}
                """;
        MvcResult first = create(key, body);
        String firstBody = first.getResponse().getContentAsString(StandardCharsets.UTF_8);

        MvcResult replay = create(key, body);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(firstBody);
        assertThat(cartRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("cancel 同幂等键重放 → 返回首次响应 + Replayed 头")
    void cancel_idempotentReplay() throws Exception {
        String cartId = createCartId("{}");
        String key = UUID.randomUUID().toString();
        MvcResult first = cancel(cartId, key);
        String firstBody = first.getResponse().getContentAsString(StandardCharsets.UTF_8);

        MvcResult replay = cancel(cartId, key);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(firstBody);
    }

    // ===================== 价格估算与可用性 =====================

    @Test
    @DisplayName("GET 时按当前适用价重新估算（改价后 unit_amount 随之变化）")
    void get_reestimatesPrice() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-5-STD","quantity":2}]}
                """);
        assertThat(json(getCart(cartId)).path("line_items").get(0)
                .path("item").path("unit_amount").asLong()).isEqualTo(19900L);

        jdbcTemplate.update("UPDATE product_sku SET price_cents = 29900 WHERE sku_code = 'P-5-STD'");
        flushMybatisCache(cartId);
        JsonNode body = json(getCart(cartId));
        assertThat(body.path("line_items").get(0).path("item").path("unit_amount").asLong())
                .isEqualTo(29900L);
        assertThat(body.path("totals").get(1).path("amount").asLong()).isEqualTo(59800L);
    }

    @Test
    @DisplayName("加购后商品下架 → 行不静默删除，available=false 并保留快照")
    void get_unavailableLineKept() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-1-256G-BK","quantity":1}]}
                """);
        jdbcTemplate.update("UPDATE product_sku SET status = 'OFFLINE' WHERE sku_code = 'P-1-256G-BK'");
        flushMybatisCache(cartId);

        JsonNode body = json(getCart(cartId));
        assertThat(body.path("line_items")).hasSize(1);
        JsonNode line = body.path("line_items").get(0);
        assertThat(line.path("available").asBoolean()).isFalse();
        assertThat(line.path("item").path("id").asText()).isEqualTo("P-1-256G-BK");
        assertThat(line.path("item").path("unit_amount").asLong()).isEqualTo(599900L);
    }
}
