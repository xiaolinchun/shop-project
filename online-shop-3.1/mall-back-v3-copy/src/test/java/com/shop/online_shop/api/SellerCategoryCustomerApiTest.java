package com.shop.online_shop.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("卖家端-分类与顾客接口（3.18-3.23）")
class SellerCategoryCustomerApiTest extends ApiTestBase {

    private static final LocalDateTime BASE = LocalDateTime.of(2026, 11, 11, 9, 0);

    @Test
    @DisplayName("3.18 分类树：返回两级分类并统计本卖家商品数")
    void categoryTree_returnsCounts() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/seller/category/tree", SELLER_TOKEN));

        assertEquals(2, data.size());
        JsonNode phoneRoot = data.get(0);
        assertEquals(1, phoneRoot.path("id").asInt());
        assertEquals(0, phoneRoot.path("productCount").asInt());
        JsonNode phoneChild = phoneRoot.path("children").get(0);
        assertEquals(5, phoneChild.path("id").asInt());
        assertEquals(2, phoneChild.path("productCount").asInt());
        JsonNode tabletChild = phoneRoot.path("children").get(1);
        assertEquals(7, tabletChild.path("id").asInt());
        assertEquals(1, tabletChild.path("productCount").asInt());
        assertEquals(2, data.get(1).path("children").get(0).path("productCount").asInt());
    }

    @Test
    @DisplayName("3.19 新增分类：成功挂到指定父分类")
    void addCategory_success() throws Exception {
        expectSuccess(postAs("/api/seller/category",
                Map.of("parentId", 1, "categoryName", "智能手表"), SELLER_TOKEN));

        JsonNode children = expectSuccess(getAs("/api/seller/category/tree", SELLER_TOKEN))
                .get(0).path("children");
        assertEquals(3, children.size());
        assertEquals("智能手表", children.get(2).path("categoryName").asText());
    }

    @Test
    @DisplayName("3.19 新增分类：同级重名被拒绝")
    void addCategory_duplicateName() throws Exception {
        expectFail(postAs("/api/seller/category",
                Map.of("parentId", 1, "categoryName", "手机"), SELLER_TOKEN), "分类名称已存在");
    }

    @Test
    @DisplayName("3.19 新增分类：父分类不存在")
    void addCategory_parentNotFound() throws Exception {
        expectFail(postAs("/api/seller/category",
                Map.of("parentId", 999, "categoryName", "新分类"), SELLER_TOKEN), "父分类不存在");
    }

    @Test
    @DisplayName("3.19 新增分类：名称或父分类为空")
    void addCategory_invalidInput() throws Exception {
        expectFail(postAs("/api/seller/category",
                Map.of("parentId", 1, "categoryName", "  "), SELLER_TOKEN), "分类名称不能为空");
        expectFail(postAs("/api/seller/category",
                Map.of("categoryName", "新分类"), SELLER_TOKEN), "父分类ID不能为空");
    }

    @Test
    @DisplayName("3.20 重命名分类：成功更新")
    void renameCategory_success() throws Exception {
        expectSuccess(postEmptyAs("/api/seller/category/rename/5?categoryName=智能手机", SELLER_TOKEN));

        assertEquals("智能手机",
                jdbc.queryForObject("SELECT category_name FROM category WHERE id = 5", String.class));
    }

    @Test
    @DisplayName("3.20 重命名分类：分类不存在或名称为空")
    void renameCategory_invalid() throws Exception {
        expectFail(postEmptyAs("/api/seller/category/rename/999?categoryName=新名称", SELLER_TOKEN),
                "分类不存在");
        expectFail(postEmptyAs("/api/seller/category/rename/5?categoryName=", SELLER_TOKEN),
                "分类名称不能为空");
    }

    @Test
    @DisplayName("3.21 删除分类：空分类可删除")
    void deleteCategory_success() throws Exception {
        jdbc.update("DELETE FROM product WHERE id = 3");

        expectSuccess(deleteAs("/api/seller/category/7", SELLER_TOKEN));

        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM category WHERE id = 7", Integer.class));
    }

    @Test
    @DisplayName("3.21 删除分类：分类下有商品时拒绝")
    void deleteCategory_withProductsRejected() throws Exception {
        expectFail(deleteAs("/api/seller/category/5", SELLER_TOKEN), "分类下存在商品，无法删除");
    }

    @Test
    @DisplayName("3.21 删除分类：分类下有子分类时拒绝")
    void deleteCategory_withChildrenRejected() throws Exception {
        expectFail(deleteAs("/api/seller/category/1", SELLER_TOKEN), "分类下存在子分类，无法删除");
    }

    @Test
    @DisplayName("3.21 删除分类：分类不存在")
    void deleteCategory_notFound() throws Exception {
        expectFail(deleteAs("/api/seller/category/999", SELLER_TOKEN), "分类不存在");
    }

    @Test
    @DisplayName("3.22 顾客列表：按注册时间倒序并隐藏敏感字段")
    void listCustomers_returnsSafeFields() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/seller/customer/list", SELLER_TOKEN));

        assertEquals(2, data.path("total").asInt());
        assertEquals(10, data.path("size").asInt());
        JsonNode first = data.path("list").get(0);
        assertEquals("buyer02", first.path("username").asText());
        assertEquals("13900000000", first.path("phone").asText());

        String raw = data.toString();
        assertFalse(raw.contains("password"), "顾客列表不应返回密码字段");
        assertFalse(raw.contains("token"), "顾客列表不应返回令牌字段");
    }

    @Test
    @DisplayName("3.22 顾客列表：缺少顾客时返回空页")
    void listCustomers_empty() throws Exception {
        jdbc.execute("DELETE FROM buyer_account");

        JsonNode data = expectSuccess(getAs("/api/seller/customer/list", SELLER_TOKEN));

        assertEquals(0, data.path("total").asInt());
    }

    @Test
    @DisplayName("3.23 顾客购买历史：不存在顾客")
    void customerHistory_unknownUser() throws Exception {
        expectFail(getAs("/api/seller/customer/nobody/history", SELLER_TOKEN), "顾客不存在");
    }

    @Test
    @DisplayName("3.23 顾客购买历史：按时间倒序返回")
    void customerHistory_returnsOrdersDesc() throws Exception {
        TestData.insertOrder(jdbc, 10, "20261111-0001", "COMPLETED", 1, "100.00", BASE);
        TestData.insertOrderItem(jdbc, 10, 10, 1, "iPhone 15", "5999.00", 1);
        TestData.insertOrder(jdbc, 11, "20261111-0002", "CREATED", 1, "200.00", BASE.plusHours(2));
        TestData.insertOrderItem(jdbc, 11, 11, 4, "蓝牙耳机", "159.00", 1);

        JsonNode data = expectSuccess(getAs("/api/seller/customer/buyer01/history", SELLER_TOKEN));

        assertEquals(2, data.path("total").asInt());
        assertEquals(11, data.path("list").get(0).path("id").asInt());
        assertEquals(10, data.path("list").get(1).path("id").asInt());
        assertEquals(10, data.path("size").asInt());
        assertTrue(data.path("list").get(0).path("stayDays").asInt() >= 0);
    }

    @Test
    @DisplayName("3.23 顾客购买历史：卡单订单置顶展示证据")
    void customerHistory_blockedOrderFirst() throws Exception {
        TestData.insertOrder(jdbc, 10, "20261111-0001", "COMPLETED", 1, "100.00", BASE);
        TestData.insertOrderItem(jdbc, 10, 10, 1, "iPhone 15", "5999.00", 1);
        TestData.insertOrder(jdbc, 11, "20261111-0002", "STOCKED", 1, "200.00", BASE.plusHours(2));
        TestData.insertOrderItem(jdbc, 11, 11, 2, "MacBook Air M3", "8999.00", 3);

        JsonNode list = expectSuccess(getAs("/api/seller/customer/buyer01/history", SELLER_TOKEN))
                .path("list");

        assertEquals(11, list.get(0).path("id").asInt());
        assertEquals(true, list.get(0).path("shipBlocked").asBoolean());
        assertEquals(3, list.get(0).path("needQty").asInt());
        assertEquals(1, list.get(0).path("currentStock").asInt());
        assertEquals(false, list.get(1).path("shipBlocked").asBoolean());
    }
}
