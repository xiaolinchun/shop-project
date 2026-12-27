package com.shop.online_shop.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 成员 D · 整体测试：商品 feed 接口协议验收（阶段一）。
 *
 * 在 B 的 25 项黑盒自测之外，补充「协议契约级」断言：
 * 鉴权/版本头、分页边界与稳定性、字段类型与内部字段隔离、
 * SKU 变体粒度、活动价、下架过滤、stock=0 仍返回、发现文档。
 */
@SpringBootTest(properties = {"app.agent.api-keys=test-agent-key"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AgentFeedContractApiTest {

    private static final String API_KEY = "test-agent-key";
    private static final String VERSION = "2026-11-19";
    private static final String FEED = "/api/agent/feed";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 同一测试事务内直改库后清 MyBatis 一级缓存，保证下一次请求读到新数据 */
    @Autowired
    private SqlSessionTemplate sqlSessionTemplate;

    private MvcResult perform(MockHttpServletRequestBuilder builder) throws Exception {
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult feedWith(String query, String apiKey, String version) throws Exception {
        MockHttpServletRequestBuilder builder = get(FEED + query);
        if (apiKey != null) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        if (version != null) {
            builder.header("API-Version", version);
        }
        return perform(builder);
    }

    private MvcResult feed(String query) throws Exception {
        return feedWith(query, API_KEY, VERSION);
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode productsOf(JsonNode body) {
        return body.path("products");
    }

    private List<String> idsOf(JsonNode body) {
        List<String> ids = new ArrayList<>();
        for (JsonNode product : productsOf(body)) {
            ids.add(product.path("id").asText());
        }
        return ids;
    }

    private JsonNode findProduct(JsonNode body, String id) {
        for (JsonNode product : productsOf(body)) {
            if (id.equals(product.path("id").asText())) {
                return product;
            }
        }
        return null;
    }

    private static final String ISO_UTC =
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z";

    // ===================== 鉴权 / 版本头 =====================

    @Test
    @DisplayName("F01 无 Authorization → 401 UNAUTHORIZED，param=@header.Authorization")
    void f01_missingAuth() throws Exception {
        MvcResult r = feedWith("", null, VERSION);
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
        JsonNode body = json(r);
        assertThat(body.path("type").asText()).isEqualTo("invalid_request");
        assertThat(body.path("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(body.path("param").asText()).isEqualTo("@header.Authorization");
    }

    @Test
    @DisplayName("F02 错误 Bearer token → 401 UNAUTHORIZED")
    void f02_wrongAuth() throws Exception {
        MvcResult r = feedWith("", "wrong-key", VERSION);
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(r).path("code").asText()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    @DisplayName("F03 缺 API-Version → 400 INVALID_PARAMS，param=@header.API-Version")
    void f03_missingVersion() throws Exception {
        MvcResult r = feedWith("", API_KEY, null);
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        JsonNode body = json(r);
        assertThat(body.path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(body.path("param").asText()).isEqualTo("$.headers.API-Version");
    }

    @Test
    @DisplayName("F04 错误 API-Version → 400 INVALID_PARAMS")
    void f04_wrongVersion() throws Exception {
        MvcResult r = feedWith("", API_KEY, "2026-11-18");
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(r).path("param").asText()).isEqualTo("$.headers.API-Version");
    }

    @Test
    @DisplayName("F05 feed 为 GET：不带 Idempotency-Key 也返回 200")
    void f05_getNeedsNoIdempotencyKey() throws Exception {
        MvcResult r = feed("");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
    }

    // ===================== 分页 =====================

    @Test
    @DisplayName("F06 默认分页 page=1&size=50：外层 {page,size,total,products} 且 total=可售 SKU 数")
    void f06_defaultPagination() throws Exception {
        JsonNode body = json(feed(""));
        assertThat(body.path("page").asInt()).isEqualTo(1);
        assertThat(body.path("size").asInt()).isEqualTo(50);
        assertThat(body.path("total").asInt()).isEqualTo(8); // 9 个 SKU，P-4-STD 下架 → 8 可售
        assertThat(productsOf(body)).hasSize(8);
    }

    @Test
    @DisplayName("F07 分页切分正确：size=3 → 3/3/2，total 恒为 8")
    void f07_paginationSlices() throws Exception {
        JsonNode p1 = json(feed("?page=1&size=3"));
        JsonNode p2 = json(feed("?page=2&size=3"));
        JsonNode p3 = json(feed("?page=3&size=3"));
        assertThat(productsOf(p1)).hasSize(3);
        assertThat(productsOf(p2)).hasSize(3);
        assertThat(productsOf(p3)).hasSize(2);
        assertThat(p3.path("total").asInt()).isEqualTo(8);
    }

    @Test
    @DisplayName("F08 分页边界：size=100 允许；size=101 / size=0 / page=0 / page=-1 → 400")
    void f08_paginationBoundaries() throws Exception {
        assertThat(feed("?size=100").getResponse().getStatus()).isEqualTo(200);

        MvcResult size101 = feed("?size=101");
        assertThat(size101.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(size101).path("param").asText()).isEqualTo("$.size");

        MvcResult size0 = feed("?size=0");
        assertThat(size0.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(size0).path("code").asText()).isEqualTo("INVALID_PARAMS");

        MvcResult page0 = feed("?page=0");
        assertThat(page0.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(page0).path("param").asText()).isEqualTo("$.page");

        MvcResult pageNegative = feed("?page=-1");
        assertThat(pageNegative.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    @DisplayName("F09 非数字分页参数 → 400 INVALID_PARAMS（param 定位到字段）")
    void f09_paginationTypeMismatch() throws Exception {
        MvcResult page = feed("?page=abc");
        assertThat(page.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(page).path("code").asText()).isEqualTo("INVALID_PARAMS");
        assertThat(json(page).path("param").asText()).isEqualTo("$.page");

        MvcResult size = feed("?size=abc");
        assertThat(size.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(size).path("param").asText()).isEqualTo("$.size");
    }

    @Test
    @DisplayName("F10 超出范围页 → 200、products=[]、total 不变")
    void f10_outOfRangePage() throws Exception {
        JsonNode body = json(feed("?page=99&size=50"));
        assertThat(body.path("page").asInt()).isEqualTo(99);
        assertThat(productsOf(body)).isEmpty();
        assertThat(body.path("total").asInt()).isEqualTo(8);
    }

    @Test
    @DisplayName("F11 翻页稳定：size=2 逐页遍历，无重复、无遗漏、顺序与首页一致")
    void f11_stablePagination() throws Exception {
        List<String> all = idsOf(json(feed("?page=1&size=100")));
        List<String> walked = new ArrayList<>();
        for (int page = 1; page <= 10; page++) {
            JsonNode body = json(feed("?page=" + page + "&size=2"));
            List<String> ids = idsOf(body);
            if (ids.isEmpty()) {
                break;
            }
            walked.addAll(ids);
        }
        assertThat(walked).hasSize(8);
        assertThat(new HashSet<>(walked)).hasSize(8);
        assertThat(walked).isEqualTo(all);
    }

    // ===================== 字段契约 =====================

    @Test
    @DisplayName("F12 必填字段与类型：id/name/price/stock，price 整数分、stock≥0")
    void f12_requiredFields() throws Exception {
        JsonNode body = json(feed("?size=100"));
        assertThat(productsOf(body)).isNotEmpty();
        for (JsonNode p : productsOf(body)) {
            assertThat(p.path("id").asText()).isNotBlank();
            assertThat(p.path("sku").asText()).isEqualTo(p.path("id").asText());
            assertThat(p.path("name").asText()).isNotBlank();
            assertThat(p.path("price").isIntegralNumber()).isTrue();
            assertThat(p.path("price").asLong()).isGreaterThanOrEqualTo(0);
            assertThat(p.path("stock").isIntegralNumber()).isTrue();
            assertThat(p.path("stock").asInt()).isGreaterThanOrEqualTo(0);
            assertThat(p.path("category").asText()).isNotBlank();
            assertThat(p.path("description").asText()).doesNotContain("<", ">");
            assertThat(p.path("images").isArray()).isTrue();
            assertThat(p.path("attributes").isObject()).isTrue();
            assertThat(p.path("created_at").asText()).matches(ISO_UTC);
            assertThat(p.path("updated_at").asText()).matches(ISO_UTC);
        }
    }

    @Test
    @DisplayName("F13 内部字段不下发：book_stock/spu_status/sku_status/product_id/category_id/published_at")
    void f13_internalFieldsHidden() throws Exception {
        JsonNode body = json(feed("?size=100"));
        for (JsonNode p : productsOf(body)) {
            assertThat(p.has("book_stock")).isFalse();
            assertThat(p.has("spu_status")).isFalse();
            assertThat(p.has("sku_status")).isFalse();
            assertThat(p.has("product_id")).isFalse();
            assertThat(p.has("category_id")).isFalse();
            assertThat(p.has("published_at")).isFalse();
            assertThat(p.has("sale_price_cents")).isFalse();
        }
    }

    @Test
    @DisplayName("F14 SKU 变体拆分：同一 SPU 的 3 个变体是 3 条独立商品，id/价格/属性各不相同")
    void f14_variantsAreIndependentSkus() throws Exception {
        JsonNode body = json(feed("?size=100"));
        JsonNode std = findProduct(body, "P-1-STD");
        JsonNode black = findProduct(body, "P-1-256G-BK");
        JsonNode titanium = findProduct(body, "P-1-512G-TI");

        assertThat(std).isNotNull();
        assertThat(black).isNotNull();
        assertThat(titanium).isNotNull();

        assertThat(black.path("price").asLong()).isEqualTo(599900L);
        assertThat(titanium.path("price").asLong()).isEqualTo(729900L);
        assertThat(black.path("attributes").path("容量").asText()).isEqualTo("256GB");
        assertThat(black.path("attributes").path("颜色").asText()).isEqualTo("黑色钛金属");
        assertThat(titanium.path("attributes").path("容量").asText()).isEqualTo("512GB");
        assertThat(black.path("name").asText()).isNotEqualTo(titanium.path("name").asText());
    }

    @Test
    @DisplayName("F15 全局 id 唯一：一页内 id 不重复，且 total 等于去重后 id 数")
    void f15_idsGloballyUnique() throws Exception {
        JsonNode body = json(feed("?size=100"));
        List<String> ids = idsOf(body);
        Set<String> unique = new HashSet<>(ids);
        assertThat(unique).hasSize(ids.size());
        assertThat(unique).hasSize(body.path("total").asInt());
    }

    @Test
    @DisplayName("F16 活动价优先：活动期内 P-6-SALE=129900 分，同 SPU 的 P-6-STD=159900 分")
    void f16_salePriceApplied() throws Exception {
        JsonNode body = json(feed("?size=100"));
        assertThat(findProduct(body, "P-6-SALE").path("price").asLong()).isEqualTo(129900L);
        assertThat(findProduct(body, "P-6-STD").path("price").asLong()).isEqualTo(159900L);
    }

    @Test
    @DisplayName("F17 下架过滤：SKU 下架（P-4-STD）不出现在 feed，total 相应减少")
    void f17_offlineSkuExcluded() throws Exception {
        JsonNode body = json(feed("?size=100"));
        assertThat(findProduct(body, "P-4-STD")).isNull();
    }

    @Test
    @DisplayName("F18 SPU 下架时其 ONLINE 变体也不下发（双 ONLINE 过滤）")
    void f18_offlineSpuExcluded() throws Exception {
        jdbcTemplate.update("UPDATE product SET status = 'OFFLINE' WHERE id = 2");
        sqlSessionTemplate.clearCache();

        JsonNode body = json(feed("?size=100"));
        assertThat(findProduct(body, "P-2-STD")).isNull();
        assertThat(body.path("total").asInt()).isEqualTo(7);
    }

    @Test
    @DisplayName("F19 stock=0 的 SKU 仍返回（智能体据此判断缺货），stock 不为负")
    void f19_zeroStockStillReturned() throws Exception {
        jdbcTemplate.update("UPDATE product_sku SET stock = 0 WHERE sku_code = 'P-2-STD'");
        sqlSessionTemplate.clearCache();

        JsonNode body = json(feed("?size=100"));
        JsonNode p2 = findProduct(body, "P-2-STD");
        assertThat(p2).isNotNull();
        assertThat(p2.path("stock").asInt()).isZero();
    }

    // ===================== 发现文档 =====================

    @Test
    @DisplayName("F20 发现文档公开可读：无鉴权/版本头 → 200，能力含 product_feed+carts+checkout，含 checkout_sessions 端点")
    void f20_discoveryDocument() throws Exception {
        MvcResult r = perform(get("/.well-known/acp.json"));
        assertThat(r.getResponse().getStatus()).isEqualTo(200);

        JsonNode body = json(r);
        assertThat(body.path("name").asText()).isNotBlank();
        assertThat(body.path("protocol").path("name").asText()).isEqualTo("acp");
        assertThat(body.path("protocol").path("supported_versions").get(0).asText())
                .isEqualTo(VERSION);
        assertThat(body.path("transports").get(0).asText()).isEqualTo("rest");

        List<String> services = new ArrayList<>();
        body.path("capabilities").path("services").forEach(n -> services.add(n.asText()));
        assertThat(services).contains("product_feed", "carts", "checkout");

        assertThat(body.path("endpoints").path("product_feed").asText())
                .endsWith("/api/agent/feed");
        assertThat(body.path("endpoints").path("carts").asText()).endsWith("/carts");
        assertThat(body.path("endpoints").path("checkout_sessions").asText())
                .endsWith("/checkout_sessions");
    }
}
