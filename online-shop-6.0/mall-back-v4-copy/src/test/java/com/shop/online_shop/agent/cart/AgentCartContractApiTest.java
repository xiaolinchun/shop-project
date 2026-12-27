package com.shop.online_shop.agent.cart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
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
 * 成员 D · 整体测试：购物车接口协议验收（阶段二）。
 *
 * 在 C 的 23 项集成测试之外，补充「D 视角」的契约与边界断言：
 * 鉴权/版本/幂等键、加购与改量、清空行与清空邮箱、PUT 原子性、
 * 同键异请求冲突、失败响应重放、UUID 版本、数量类型、金额整数与合计一致性。
 */
@SpringBootTest(properties = {"app.agent.api-keys=test-agent-key"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AgentCartContractApiTest {

    private static final String API_KEY = "test-agent-key";
    private static final String VERSION = "2026-11-19";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SqlSessionTemplate sqlSessionTemplate;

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
        return perform(put("/carts/" + id).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private MvcResult cancel(String id, String idemKey) throws Exception {
        return perform(post("/carts/" + id + "/cancel").header("Idempotency-Key", idemKey));
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String createCartId(String body) throws Exception {
        MvcResult r = create(body);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        return json(r).path("id").asText();
    }

    private int cartRows() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM agent_cart", Integer.class);
        return count == null ? 0 : count;
    }

    private void clearMybatisCache() {
        sqlSessionTemplate.clearCache();
    }

    // ===================== 中间件复用 =====================

    @Test
    @DisplayName("C01 GET /carts/{id} 无 Authorization → 401 UNAUTHORIZED")
    void c01_getWithoutAuth() throws Exception {
        MvcResult r = mockMvc.perform(get("/carts/cart_x")
                .header("API-Version", VERSION)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(r).path("code").asText()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    @DisplayName("C02 GET /carts/{id} 缺 API-Version → 400 INVALID_PARAMS")
    void c02_getWithoutVersion() throws Exception {
        MvcResult r = mockMvc.perform(get("/carts/cart_x")
                .header("Authorization", "Bearer " + API_KEY)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("$.headers.API-Version");
    }

    @Test
    @DisplayName("C03 POST /carts 错误 API-Version → 400 INVALID_PARAMS")
    void c03_createWrongVersion() throws Exception {
        MvcResult r = mockMvc.perform(post("/carts")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + API_KEY)
                .header("API-Version", "2025-01-01")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .content("{}")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("code").asText()).isEqualTo("INVALID_PARAMS");
    }

    @Test
    @DisplayName("C04 POST /carts/{id}/cancel 缺 Idempotency-Key → 400，且购物车不被取消")
    void c04_cancelWithoutIdemKey() throws Exception {
        String cartId = createCartId("{}");
        MvcResult r = perform(post("/carts/" + cartId + "/cancel"));
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("@header.Idempotency-Key");

        assertThat(getCart(cartId).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("C05 创建响应契约：201 + 行结构 + 整数分 + CNY + continue_url/expires_at")
    void c05_createContract() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-5-STD","quantity":2}],"buyer":{"email":"d@example.com"}}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        assertThat(r.getResponse().getContentType()).contains(MediaType.APPLICATION_JSON_VALUE);

        JsonNode body = json(r);
        String cartId = body.path("id").asText();
        assertThat(cartId).startsWith("cart_");
        assertThat(body.path("currency").asText()).isEqualTo("CNY");
        assertThat(body.path("buyer").path("email").asText()).isEqualTo("d@example.com");
        String continueUrl = body.path("continue_url").asText();
        assertThat(continueUrl).startsWith("http");          // 必须是可直接跳转的绝对地址
        assertThat(continueUrl).endsWith("/cart/" + cartId);
        assertThat(continueUrl).doesNotContain("//cart");      // 基地址带尾斜杠也不得拼出双斜杠
        assertThat(body.path("expires_at").asText()).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z");

        JsonNode line = body.path("line_items").get(0);
        assertThat(line.path("id").asText()).startsWith("li_");
        assertThat(line.path("item").path("id").asText()).isEqualTo("P-5-STD");
        assertThat(line.path("item").path("price").isMissingNode()).isTrue();
        assertThat(line.path("item").path("unit_amount").isIntegralNumber()).isTrue();
        assertThat(line.path("item").path("unit_amount").asLong()).isEqualTo(19900L);
        assertThat(line.path("totals").get(0).path("type").asText()).isEqualTo("subtotal");
        assertThat(line.path("totals").get(0).path("amount").isIntegralNumber()).isTrue();
        assertThat(line.path("totals").get(0).path("amount").asLong()).isEqualTo(39800L);
        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(39800L);
        assertThat(body.path("totals").get(1).path("amount").asLong()).isEqualTo(39800L);
    }

    @Test
    @DisplayName("C06 加购后改量：PUT 同 SKU quantity 2→5，行小计与总价同步，GET 持久化")
    void c06_changeQuantity() throws Exception {
        MvcResult created = create("""
                {"line_items":[{"id":"P-5-STD","quantity":2}]}
                """);
        String cartId = json(created).path("id").asText();
        String oldLineId = json(created).path("line_items").get(0).path("id").asText();

        MvcResult r = putCart(cartId, """
                {"line_items":[{"id":"P-5-STD","quantity":5}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(r);
        JsonNode line = body.path("line_items").get(0);
        assertThat(line.path("quantity").asInt()).isEqualTo(5);
        assertThat(line.path("id").asText()).isNotEqualTo(oldLineId); // 全量替换后行 id 重新生成
        assertThat(line.path("totals").get(0).path("amount").asLong()).isEqualTo(99500L);
        assertThat(body.path("totals").get(1).path("amount").asLong()).isEqualTo(99500L);

        JsonNode again = json(getCart(cartId));
        assertThat(again.path("line_items").get(0).path("quantity").asInt()).isEqualTo(5);
        assertThat(again.path("totals").get(1).path("amount").asLong()).isEqualTo(99500L);
    }

    @Test
    @DisplayName("C07 同一 SPU 的不同变体可同时加购（按 SKU 行区分，不合并）")
    void c07_variantsAsSeparateLines() throws Exception {
        MvcResult r = create("""
                {"line_items":[
                  {"id":"P-1-STD","quantity":1},
                  {"id":"P-1-256G-BK","quantity":1}
                ]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = json(r);
        assertThat(body.path("line_items")).hasSize(2);
        assertThat(body.path("line_items").get(0).path("item").path("id").asText())
                .isNotEqualTo(body.path("line_items").get(1).path("item").path("id").asText());
        assertThat(body.path("totals").get(1).path("amount").asLong()).isEqualTo(599900L + 599900L);
    }

    @Test
    @DisplayName("C08 stock=0 的 SKU 仍可加购（Cart 不校验、不扣减库存）")
    void c08_zeroStockCanBeAdded() throws Exception {
        jdbcTemplate.update("UPDATE product_sku SET stock = 0 WHERE sku_code = 'P-2-STD'");
        clearMybatisCache();

        MvcResult r = create("""
                {"line_items":[{"id":"P-2-STD","quantity":1}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(r).path("line_items").get(0).path("available").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("C09 数量可超过库存（加购不做库存校验），999 为上限")
    void c09_quantityBeyondStockAllowed() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-5-STD","quantity":999}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = json(r);
        assertThat(body.path("line_items").get(0).path("quantity").asInt()).isEqualTo(999);
        assertThat(body.path("totals").get(1).path("amount").asLong()).isEqualTo(19900L * 999);
    }

    @Test
    @DisplayName("C10 PUT 空 line_items → 清空购物车但保留 buyer 与 expires_at 不延长")
    void c10_clearLinesKeepsBuyer() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-5-STD","quantity":1}],"buyer":{"email":"keep@example.com"}}
                """);
        String before = json(getCart(cartId)).path("expires_at").asText();

        MvcResult r = putCart(cartId, """
                {"line_items":[]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = json(r);
        assertThat(body.path("line_items")).isEmpty();
        assertThat(body.path("totals").get(1).path("amount").asLong()).isZero();
        assertThat(body.path("buyer").path("email").asText()).isEqualTo("keep@example.com");
        assertThat(body.path("expires_at").asText()).isEqualTo(before);

        JsonNode again = json(getCart(cartId));
        assertThat(again.path("line_items")).isEmpty();
        assertThat(again.path("buyer").path("email").asText()).isEqualTo("keep@example.com");
    }

    @Test
    @DisplayName("C11 PUT buyer.email=\"\" → 清空买家邮箱，响应与后续 GET 均不再返回 buyer")
    void c11_clearBuyerEmail() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-5-STD","quantity":1}],"buyer":{"email":"old@example.com"}}
                """);

        MvcResult r = putCart(cartId, """
                {"line_items":[{"id":"P-5-STD","quantity":1}],"buyer":{"email":""}}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(r).path("buyer").isMissingNode()).isTrue();

        JsonNode again = json(getCart(cartId));
        assertThat(again.path("buyer").isMissingNode()).isTrue();
    }

    @Test
    @DisplayName("C12 PUT 含非法邮箱 → 400，且行与 buyer 全部回滚（整单原子）")
    void c12_invalidEmailRollsBack() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-5-STD","quantity":1}],"buyer":{"email":"old@example.com"}}
                """);

        MvcResult r = putCart(cartId, """
                {"line_items":[{"id":"P-6-STD","quantity":2}],"buyer":{"email":"bad-email"}}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("$.buyer.email");

        JsonNode again = json(getCart(cartId));
        assertThat(again.path("line_items")).hasSize(1);
        assertThat(again.path("line_items").get(0).path("item").path("id").asText()).isEqualTo("P-5-STD");
        assertThat(again.path("buyer").path("email").asText()).isEqualTo("old@example.com");
    }

    @Test
    @DisplayName("C13 PUT 不带 Idempotency-Key 允许（协议仅要求 POST 必带）")
    void c13_putWithoutIdemKeyAllowed() throws Exception {
        String cartId = createCartId("{}");
        MvcResult r = putCart(cartId, """
                {"line_items":[{"id":"P-5-STD","quantity":1}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("C14 PUT 请求体缺失 → 400 INVALID_PARAMS，param=$.body")
    void c14_putWithoutBody() throws Exception {
        String cartId = createCartId("{}");
        MvcResult r = perform(put("/carts/" + cartId));
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(json(r).path("param").asText()).isEqualTo("$.body");
    }

    // ===================== 幂等 =====================

    @Test
    @DisplayName("C15 同键同体重放：201 + 相同响应 + Idempotent-Replayed，且只创建一辆车")
    void c15_replaySameRequest() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = """
                {"line_items":[{"id":"P-5-STD","quantity":1}]}
                """;
        MvcResult first = create(key, body);
        String firstBody = first.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(first.getResponse().getHeader("Idempotent-Replayed")).isNull();

        MvcResult replay = create(key, body);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getResponse().getContentAsString(StandardCharsets.UTF_8)).isEqualTo(firstBody);
        assertThat(cartRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("C16 同键异体：409 request_not_idempotent / ORDER_ALREADY_EXISTS，不重复建车")
    void c16_conflictSameKeyDifferentBody() throws Exception {
        String key = UUID.randomUUID().toString();
        MvcResult first = create(key, """
                {"line_items":[{"id":"P-5-STD","quantity":1}]}
                """);
        assertThat(first.getResponse().getStatus()).isEqualTo(201);

        MvcResult conflict = create(key, """
                {"line_items":[{"id":"P-5-STD","quantity":2}]}
                """);
        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);
        JsonNode body = json(conflict);
        assertThat(body.path("type").asText()).isEqualTo("request_not_idempotent");
        assertThat(body.path("code").asText()).isEqualTo("ORDER_ALREADY_EXISTS");
        assertThat(body.path("param").asText()).isEqualTo("@header.Idempotency-Key");
        assertThat(cartRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("C17 失败响应也按幂等键缓存：重放 404 + Idempotent-Replayed")
    void c17_replayCachesFailure() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = """
                {"line_items":[{"id":"P-999-NO","quantity":1}]}
                """;
        MvcResult first = create(key, body);
        assertThat(first.getResponse().getStatus()).isEqualTo(404);

        MvcResult replay = create(key, body);
        assertThat(replay.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(replay).path("code").asText()).isEqualTo("PRODUCT_NOT_FOUND");
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
        assertThat(cartRows()).isZero();
    }

    @Test
    @DisplayName("C18 Idempotency-Key 非 UUID v4（v1）→ 400 INVALID_PARAMS")
    void c18_uuidV1Rejected() throws Exception {
        MvcResult r = create("6ba7b810-9dad-11d1-80b4-00c04fd430c8", "{}");
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(json(r).path("param").asText()).isEqualTo("@header.Idempotency-Key");
    }

    @Test
    @DisplayName("C19 quantity=1.5（非整数）→ 400 INVALID_PARAMS，不得静默截断")
    void c19_decimalQuantityRejected() throws Exception {
        MvcResult r = create("""
                {"line_items":[{"id":"P-5-STD","quantity":1.5}]}
                """);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(cartRows()).isZero();
    }

    @Test
    @DisplayName("C20 同一幂等键可用于不同端点（键按 method+URI 隔离）")
    void c20_keyScopedByEndpoint() throws Exception {
        String key = UUID.randomUUID().toString();
        MvcResult created = create(key, "{}");
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        String cartId = json(created).path("id").asText();

        MvcResult canceled = cancel(cartId, key);
        assertThat(canceled.getResponse().getStatus()).isEqualTo(200);
        assertThat(canceled.getResponse().getHeader("Idempotent-Replayed")).isNull();
    }

    // ===================== 取消 =====================

    @Test
    @DisplayName("C21 取消：200 返回最终快照；重放同键 → Replayed；新键再取消 → 404")
    void c21_cancelLifecycle() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-5-STD","quantity":2}]}
                """);
        String key = UUID.randomUUID().toString();
        MvcResult first = cancel(cartId, key);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(first).path("id").asText()).isEqualTo(cartId);
        assertThat(json(first).path("totals").get(1).path("amount").asLong()).isEqualTo(39800L);

        MvcResult replay = cancel(cartId, key);
        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");

        assertThat(getCart(cartId).getResponse().getStatus()).isEqualTo(404);
        assertThat(cancel(cartId, UUID.randomUUID().toString()).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    @DisplayName("C22 取消不存在购物车 → 404 CART_NOT_FOUND")
    void c22_cancelUnknownCart() throws Exception {
        MvcResult r = cancel("cart_missing", UUID.randomUUID().toString());
        assertThat(r.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(r).path("code").asText()).isEqualTo("CART_NOT_FOUND");
        assertThat(json(r).path("param").asText()).isEqualTo("$.id");
    }

    // ===================== 错误与金额 =====================

    @Test
    @DisplayName("C23 不存在购物车：GET/PUT/cancel 均 404 CART_NOT_FOUND，错误对象四字段")
    void c23_unknownCartEverywhere() throws Exception {
        MvcResult getResult = getCart("cart_missing");
        assertThat(getResult.getResponse().getStatus()).isEqualTo(404);
        JsonNode err = json(getResult);
        assertThat(err.path("type").asText()).isEqualTo("invalid_request");
        assertThat(err.path("code").asText()).isEqualTo("CART_NOT_FOUND");
        assertThat(err.path("message").asText()).isNotBlank();
        assertThat(err.path("param").asText()).isEqualTo("$.id");

        assertThat(putCart("cart_missing", """
                {"line_items":[]}
                """).getResponse().getStatus()).isEqualTo(404);
        assertThat(cancel("cart_missing", UUID.randomUUID().toString()).getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    @DisplayName("C24 非法 JSON 请求体 → 400 INVALID_PARAMS，param=$.body")
    void c24_malformedJson() throws Exception {
        MvcResult r = create("{not-json");
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(json(r).path("param").asText()).isEqualTo("$.body");
    }

    @Test
    @DisplayName("C25 多行金额一致性：全部为整数分，行小计=单价×数量，subtotal=total=Σ行")
    void c25_moneyConsistency() throws Exception {
        MvcResult r = create("""
                {"line_items":[
                  {"id":"P-5-STD","quantity":3},
                  {"id":"P-6-SALE","quantity":2}
                ]}
                """);
        JsonNode body = json(r);
        long sum = 0;
        for (JsonNode line : body.path("line_items")) {
            long unit = line.path("item").path("unit_amount").asLong();
            int quantity = line.path("quantity").asInt();
            long lineAmount = line.path("totals").get(0).path("amount").asLong();
            assertThat(line.path("item").path("unit_amount").isIntegralNumber()).isTrue();
            assertThat(lineAmount).isEqualTo(unit * quantity);
            sum += lineAmount;
        }
        assertThat(body.path("totals").get(0).path("amount").asLong()).isEqualTo(sum);
        assertThat(body.path("totals").get(1).path("amount").asLong()).isEqualTo(sum);
        assertThat(sum).isEqualTo(19900L * 3 + 129900L * 2);
    }

    @Test
    @DisplayName("C26 加购后商品下架：行保留、available=false、快照价不变（不静默删除）")
    void c26_unavailableLineKept() throws Exception {
        String cartId = createCartId("""
                {"line_items":[{"id":"P-1-256G-BK","quantity":1}]}
                """);
        jdbcTemplate.update("UPDATE product_sku SET status = 'OFFLINE' WHERE sku_code = 'P-1-256G-BK'");
        clearMybatisCache();

        JsonNode body = json(getCart(cartId));
        assertThat(body.path("line_items")).hasSize(1);
        JsonNode line = body.path("line_items").get(0);
        assertThat(line.path("available").asBoolean()).isFalse();
        assertThat(line.path("item").path("id").asText()).isEqualTo("P-1-256G-BK");
        assertThat(line.path("item").path("unit_amount").asLong()).isEqualTo(599900L);
    }

    @Test
    @DisplayName("C27 POST /carts 无请求体 → 201 空购物车（line_items 可省略）")
    void c27_createWithoutBody() throws Exception {
        MvcResult r = perform(post("/carts")
                .header("Idempotency-Key", UUID.randomUUID().toString()));
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(r).path("line_items")).isEmpty();
    }
}
