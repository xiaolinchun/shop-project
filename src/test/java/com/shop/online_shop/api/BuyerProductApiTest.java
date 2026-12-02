package com.shop.online_shop.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@DisplayName("买家端-商品浏览接口（2.1-2.4、2.18）")
class BuyerProductApiTest extends ApiTestBase {

    @Test
    @DisplayName("2.1 浏览当前最新在售商品：返回发布时间最新的在售商品")
    void currentProduct_returnsLatestOnlineProduct() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/current", null));

        assertEquals(6, data.path("id").asInt());
        assertEquals("4K 显示器", data.path("name").asText());
        assertEquals("ONLINE", data.path("status").asText());
    }

    @Test
    @DisplayName("2.2 商品列表：默认仅返回在售商品并按发布时间倒序")
    void productList_defaultReturnsOnlineProductsOrderByTimeDesc() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/list", null));

        assertEquals(5, data.path("total").asInt());
        assertEquals(1, data.path("page").asInt());
        assertEquals(10, data.path("size").asInt());
        JsonNode list = data.path("list");
        assertEquals(5, list.size());
        assertEquals(6, list.get(0).path("id").asInt());
        assertEquals(5, list.get(1).path("id").asInt());
        assertEquals(4, list.get(2).path("id").asInt());
        assertEquals(2, list.get(3).path("id").asInt());
        assertEquals(1, list.get(4).path("id").asInt());
        assertEquals("电脑办公 / 笔记本电脑", list.get(0).path("categoryName").asText());
        assertEquals("https://img.example.com/monitor.png", list.get(0).path("mainImageUrl").asText());
    }

    @Test
    @DisplayName("2.2 商品列表：关键词模糊搜索")
    void productList_filtersByKeyword() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/list?keyword=iPhone", null));

        assertEquals(1, data.path("total").asInt());
        assertEquals("iPhone 15", data.path("list").get(0).path("name").asText());
    }

    @Test
    @DisplayName("2.2 商品列表：按分类过滤")
    void productList_filtersByCategory() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/list?categoryId=5", null));

        assertEquals(2, data.path("total").asInt());
        assertEquals(4, data.path("list").get(0).path("id").asInt());
        assertEquals(1, data.path("list").get(1).path("id").asInt());
    }

    @Test
    @DisplayName("2.2 商品列表：TIME_ASC 升序排序")
    void productList_sortsByTimeAsc() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/list?sort=TIME_ASC", null));

        JsonNode list = data.path("list");
        assertEquals(1, list.get(0).path("id").asInt());
        assertEquals(2, list.get(1).path("id").asInt());
        assertEquals(6, list.get(4).path("id").asInt());
    }

    @Test
    @DisplayName("2.2 商品列表：CATEGORY 按分类升序、同分类内发布时间倒序")
    void productList_sortsByCategory() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/list?sort=CATEGORY", null));

        JsonNode list = data.path("list");
        assertEquals(4, list.get(0).path("id").asInt());
        assertEquals(1, list.get(1).path("id").asInt());
        assertEquals(6, list.get(2).path("id").asInt());
        assertEquals(5, list.get(3).path("id").asInt());
        assertEquals(2, list.get(4).path("id").asInt());
    }

    @Test
    @DisplayName("2.2 商品列表：分页参数生效")
    void productList_paginates() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/list?page=2&size=2", null));

        assertEquals(5, data.path("total").asInt());
        assertEquals(2, data.path("page").asInt());
        assertEquals(2, data.path("size").asInt());
        assertEquals(2, data.path("list").size());
        assertEquals(4, data.path("list").get(0).path("id").asInt());
        assertEquals(2, data.path("list").get(1).path("id").asInt());
    }

    @Test
    @DisplayName("2.2 商品列表：页码小于1时返回参数校验错误")
    void productList_rejectsInvalidPage() throws Exception {
        expectFail(getAs("/api/buyer/product/list?page=0", null), "页码必须大于等于1");
        expectFail(getAs("/api/buyer/product/list?size=0", null), "每页条数必须大于等于1");
    }

    @Test
    @DisplayName("2.3 商品搜索：缺少 keyword 时返回缺参提示")
    void search_missingKeyword() throws Exception {
        expectFail(getAs("/api/buyer/product/search", null), "缺少必要参数：keyword");
    }

    @Test
    @DisplayName("2.3 商品搜索：keyword 为空白时返回校验错误")
    void search_blankKeyword() throws Exception {
        expectFail(get("/api/buyer/product/search").param("keyword", "  "), "关键词不能为空");
    }

    @Test
    @DisplayName("2.3 商品搜索：命中商品")
    void search_matchesProduct() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/search?keyword=MacBook", null));

        assertEquals(1, data.path("total").asInt());
        assertEquals("MacBook Air M3", data.path("list").get(0).path("name").asText());
    }

    @Test
    @DisplayName("2.3 商品搜索：无匹配时返回空列表")
    void search_noMatch() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/search?keyword=不存在的商品", null));

        assertEquals(0, data.path("total").asInt());
        assertEquals(0, data.path("list").size());
    }

    @Test
    @DisplayName("2.4 商品详情：返回适用价、主图与分类全名")
    void productDetail_returnsEnrichedFields() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/1", null));

        assertEquals(1, data.path("id").asInt());
        assertEquals(5999.00, data.path("price").asDouble(), 0.001);
        assertEquals(5999.00, data.path("currentPrice").asDouble(), 0.001);
        assertEquals("https://img.example.com/iphone.png", data.path("mainImageUrl").asText());
        assertEquals("手机数码 / 手机", data.path("categoryName").asText());
    }

    @Test
    @DisplayName("2.4 商品详情：活动期内 currentPrice 取活动价")
    void productDetail_usesSalePriceWithinPromotion() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/4", null));

        assertEquals(199.00, data.path("price").asDouble(), 0.001);
        assertEquals(159.00, data.path("currentPrice").asDouble(), 0.001);
    }

    @Test
    @DisplayName("2.4 商品详情：已下架商品买家不可访问")
    void productDetail_offlineProductRejected() throws Exception {
        expectFail(getAs("/api/buyer/product/3", null), "商品已下架");
    }

    @Test
    @DisplayName("2.4 商品详情：商品不存在")
    void productDetail_notFound() throws Exception {
        expectFail(getAs("/api/buyer/product/999", null), "商品不存在");
    }

    @Test
    @DisplayName("2.18 商品分类树：返回一级分类及其子分类")
    void categoryTree_returnsNestedTree() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/category/tree", null));

        assertEquals(2, data.size());
        assertEquals(1, data.get(0).path("id").asInt());
        assertEquals("手机数码", data.get(0).path("categoryName").asText());
        JsonNode children = data.get(0).path("children");
        assertEquals(2, children.size());
        assertEquals(5, children.get(0).path("id").asInt());
        assertEquals(7, children.get(1).path("id").asInt());
        assertEquals(2, data.get(1).path("id").asInt());
        assertEquals(6, data.get(1).path("children").get(0).path("id").asInt());
    }

    @Test
    @DisplayName("2.2 商品列表：已下架商品不出现在列表中")
    void productList_excludesOfflineProducts() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/buyer/product/list?keyword=iPad", null));

        assertEquals(0, data.path("total").asInt());
        assertTrue(data.path("list").isEmpty());
    }
}
