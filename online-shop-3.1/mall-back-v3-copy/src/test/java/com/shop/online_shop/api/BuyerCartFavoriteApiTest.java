package com.shop.online_shop.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("买家端-购物车与收藏接口（2.7-2.14）")
class BuyerCartFavoriteApiTest extends ApiTestBase {

    private int addToCart(String token, int productId, Integer quantity) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("productId", productId);
        if (quantity != null) {
            body.put("quantity", quantity);
        }
        JsonNode data = expectSuccess(postAs("/api/buyer/cart", body, token));
        return data.asInt();
    }

    private JsonNode cartList(String token) throws Exception {
        return expectSuccess(getAs("/api/buyer/cart", token));
    }

    @Test
    @DisplayName("2.7 加入购物车：未登录被拦截")
    void addToCart_requiresLogin() throws Exception {
        Map<String, Object> body = Map.of("productId", 1, "quantity", 1);
        expectFail(postAs("/api/buyer/cart", body, null), "请先登录");
        expectFail(postAs("/api/buyer/cart", body, "invalid-token"), "请先登录");
    }

    @Test
    @DisplayName("2.7 加入购物车：成功返回条目ID")
    void addToCart_success() throws Exception {
        int id = addToCart(BUYER_TOKEN, 1, 2);

        JsonNode list = cartList(BUYER_TOKEN);
        assertEquals(1, list.size());
        assertEquals(id, list.get(0).path("id").asInt());
        assertEquals(2, list.get(0).path("quantity").asInt());
    }

    @Test
    @DisplayName("2.7 加入购物车：同一商品重复加购累加数量，不新增条目")
    void addToCart_accumulatesQuantity() throws Exception {
        int first = addToCart(BUYER_TOKEN, 1, 2);
        int second = addToCart(BUYER_TOKEN, 1, 3);

        assertEquals(first, second);
        JsonNode list = cartList(BUYER_TOKEN);
        assertEquals(1, list.size());
        assertEquals(5, list.get(0).path("quantity").asInt());
    }

    @Test
    @DisplayName("2.7 加入购物车：累计数量上限999")
    void addToCart_capsAt999() throws Exception {
        addToCart(BUYER_TOKEN, 1, 999);
        addToCart(BUYER_TOKEN, 1, 1);

        assertEquals(999, cartList(BUYER_TOKEN).get(0).path("quantity").asInt());
    }

    @Test
    @DisplayName("2.7 加入购物车：数量缺省为1")
    void addToCart_defaultQuantityIsOne() throws Exception {
        addToCart(BUYER_TOKEN, 1, null);

        assertEquals(1, cartList(BUYER_TOKEN).get(0).path("quantity").asInt());
    }

    @Test
    @DisplayName("2.7 加入购物车：数量越界被拒绝")
    void addToCart_invalidQuantity() throws Exception {
        Map<String, Object> body = Map.of("productId", 1, "quantity", 0);
        expectFail(postAs("/api/buyer/cart", body, BUYER_TOKEN), "数量必须在1~999之间");
        Map<String, Object> body2 = Map.of("productId", 1, "quantity", 1000);
        expectFail(postAs("/api/buyer/cart", body2, BUYER_TOKEN), "数量必须在1~999之间");
    }

    @Test
    @DisplayName("2.7 加入购物车：商品不存在")
    void addToCart_productNotFound() throws Exception {
        Map<String, Object> body = Map.of("productId", 999, "quantity", 1);
        expectFail(postAs("/api/buyer/cart", body, BUYER_TOKEN), "商品不存在");
    }

    @Test
    @DisplayName("2.7 加入购物车：已下架商品不可加入")
    void addToCart_offlineProductRejected() throws Exception {
        Map<String, Object> body = Map.of("productId", 3, "quantity", 1);
        expectFail(postAs("/api/buyer/cart", body, BUYER_TOKEN), "商品已下架");
    }

    @Test
    @DisplayName("2.7 加入购物车：缺少商品ID")
    void addToCart_missingProductId() throws Exception {
        Map<String, Object> body = Map.of("quantity", 1);
        expectFail(postAs("/api/buyer/cart", body, BUYER_TOKEN), "商品ID不能为空");
    }

    @Test
    @DisplayName("2.8 购物车列表：返回商品名、主图与适用价（活动价）")
    void cartList_returnsProductSnapshot() throws Exception {
        addToCart(BUYER_TOKEN, 4, 1);

        JsonNode item = cartList(BUYER_TOKEN).get(0);
        assertEquals(4, item.path("productId").asInt());
        assertEquals("蓝牙耳机", item.path("productName").asText());
        assertEquals("https://img.example.com/earphone.png", item.path("mainImageUrl").asText());
        assertEquals(159.00, item.path("unitPrice").asDouble(), 0.001);
        assertTrue(item.path("onSale").asBoolean());
    }

    @Test
    @DisplayName("2.8 购物车列表：已下架商品标记为不可售")
    void cartList_marksOfflineProduct() throws Exception {
        addToCart(BUYER_TOKEN, 1, 1);
        jdbc.update("UPDATE product SET status = 'OFFLINE', off_reason = 'MANUAL' WHERE id = 1");

        assertFalse(cartList(BUYER_TOKEN).get(0).path("onSale").asBoolean());
    }

    @Test
    @DisplayName("2.8 购物车列表：按用户隔离")
    void cartList_isolatedByBuyer() throws Exception {
        addToCart(BUYER_TOKEN, 1, 1);

        assertEquals(1, cartList(BUYER_TOKEN).size());
        assertEquals(0, cartList(BUYER2_TOKEN).size());
    }

    @Test
    @DisplayName("2.9 修改数量：成功更新")
    void updateQuantity_success() throws Exception {
        int id = addToCart(BUYER_TOKEN, 1, 2);

        expectSuccess(putAs("/api/buyer/cart/" + id + "/quantity?quantity=7", BUYER_TOKEN));
        assertEquals(7, cartList(BUYER_TOKEN).get(0).path("quantity").asInt());
    }

    @Test
    @DisplayName("2.9 修改数量：减到0等同移除")
    void updateQuantity_zeroRemovesItem() throws Exception {
        int id = addToCart(BUYER_TOKEN, 1, 2);

        expectSuccess(putAs("/api/buyer/cart/" + id + "/quantity?quantity=0", BUYER_TOKEN));
        assertEquals(0, cartList(BUYER_TOKEN).size());
    }

    @Test
    @DisplayName("2.9 修改数量：越界被拒绝")
    void updateQuantity_invalidQuantity() throws Exception {
        int id = addToCart(BUYER_TOKEN, 1, 2);

        expectFail(putAs("/api/buyer/cart/" + id + "/quantity?quantity=-1", BUYER_TOKEN),
                "数量必须在0~999之间");
        expectFail(putAs("/api/buyer/cart/" + id + "/quantity?quantity=1000", BUYER_TOKEN),
                "数量必须在0~999之间");
    }

    @Test
    @DisplayName("2.9 修改数量：不能操作他人条目")
    void updateQuantity_otherBuyerForbidden() throws Exception {
        int id = TestData.insertCartItem(jdbc, 100, 2, 1, 2);

        expectFail(putAs("/api/buyer/cart/" + id + "/quantity?quantity=3", BUYER_TOKEN), "无权访问");
    }

    @Test
    @DisplayName("2.9 修改数量：条目不存在")
    void updateQuantity_notFound() throws Exception {
        expectFail(putAs("/api/buyer/cart/999/quantity?quantity=3", BUYER_TOKEN), "条目不存在");
    }

    @Test
    @DisplayName("2.10 移除条目：成功移除")
    void removeCartItem_success() throws Exception {
        int id = addToCart(BUYER_TOKEN, 1, 1);

        expectSuccess(deleteAs("/api/buyer/cart/" + id, BUYER_TOKEN));
        assertEquals(0, cartList(BUYER_TOKEN).size());
        expectFail(deleteAs("/api/buyer/cart/" + id, BUYER_TOKEN), "条目不存在");
    }

    @Test
    @DisplayName("2.10 移除条目：不能操作他人条目")
    void removeCartItem_otherBuyerForbidden() throws Exception {
        int id = TestData.insertCartItem(jdbc, 100, 2, 1, 1);

        expectFail(deleteAs("/api/buyer/cart/" + id, BUYER_TOKEN), "无权访问");
    }

    @Test
    @DisplayName("2.11 购物车批量转收藏：成功后移出购物车")
    void cartToFavorite_success() throws Exception {
        int first = addToCart(BUYER_TOKEN, 1, 1);
        int second = addToCart(BUYER_TOKEN, 2, 1);

        JsonNode count = expectSuccess(postAs("/api/buyer/cart/to-favorite",
                Map.of("cartItemIds", List.of(first, second)), BUYER_TOKEN));

        assertEquals(2, count.asInt());
        assertEquals(0, cartList(BUYER_TOKEN).size());
        assertEquals(2, expectSuccess(getAs("/api/buyer/favorite/list", BUYER_TOKEN)).size());
    }

    @Test
    @DisplayName("2.11 购物车批量转收藏：空列表被拒绝")
    void cartToFavorite_emptyListRejected() throws Exception {
        expectFail(postAs("/api/buyer/cart/to-favorite",
                Map.of("cartItemIds", List.of()), BUYER_TOKEN), "请至少选择一条记录");
    }

    @Test
    @DisplayName("2.11 购物车批量转收藏：不能操作他人条目")
    void cartToFavorite_otherBuyerForbidden() throws Exception {
        int id = TestData.insertCartItem(jdbc, 100, 2, 1, 1);

        expectFail(postAs("/api/buyer/cart/to-favorite",
                Map.of("cartItemIds", List.of(id)), BUYER_TOKEN), "无权访问");
    }

    @Test
    @DisplayName("2.12 收藏商品：成功收藏并出现在收藏列表")
    void addFavorite_success() throws Exception {
        expectSuccess(postEmptyAs("/api/buyer/favorite/1", BUYER_TOKEN));

        JsonNode list = expectSuccess(getAs("/api/buyer/favorite/list", BUYER_TOKEN));
        assertEquals(1, list.size());
        assertEquals(1, list.get(0).path("productId").asInt());
        assertEquals("iPhone 15", list.get(0).path("productName").asText());
        assertEquals(5999.00, list.get(0).path("price").asDouble(), 0.001);
        assertTrue(list.get(0).path("onSale").asBoolean());
    }

    @Test
    @DisplayName("2.12 收藏商品：重复收藏幂等")
    void addFavorite_idempotent() throws Exception {
        expectSuccess(postEmptyAs("/api/buyer/favorite/1", BUYER_TOKEN));
        expectSuccess(postEmptyAs("/api/buyer/favorite/1", BUYER_TOKEN));

        assertEquals(1, expectSuccess(getAs("/api/buyer/favorite/list", BUYER_TOKEN)).size());
    }

    @Test
    @DisplayName("2.12 收藏商品：商品不存在")
    void addFavorite_productNotFound() throws Exception {
        expectFail(postEmptyAs("/api/buyer/favorite/999", BUYER_TOKEN), "商品不存在");
    }

    @Test
    @DisplayName("2.13 取消收藏：成功移除且重复取消不报错")
    void removeFavorite_success() throws Exception {
        expectSuccess(postEmptyAs("/api/buyer/favorite/1", BUYER_TOKEN));

        expectSuccess(deleteAs("/api/buyer/favorite/1", BUYER_TOKEN));
        expectSuccess(deleteAs("/api/buyer/favorite/1", BUYER_TOKEN));
        assertEquals(0, expectSuccess(getAs("/api/buyer/favorite/list", BUYER_TOKEN)).size());
    }

    @Test
    @DisplayName("2.14 收藏列表：已下架商品标记为不可售")
    void favoriteList_marksOfflineProduct() throws Exception {
        expectSuccess(postEmptyAs("/api/buyer/favorite/1", BUYER_TOKEN));
        jdbc.update("UPDATE product SET status = 'OFFLINE', off_reason = 'MANUAL' WHERE id = 1");

        JsonNode item = expectSuccess(getAs("/api/buyer/favorite/list", BUYER_TOKEN)).get(0);
        assertFalse(item.path("onSale").asBoolean());
    }

    @Test
    @DisplayName("2.14 收藏列表：按用户隔离")
    void favoriteList_isolatedByBuyer() throws Exception {
        expectSuccess(postEmptyAs("/api/buyer/favorite/1", BUYER_TOKEN));

        assertEquals(1, expectSuccess(getAs("/api/buyer/favorite/list", BUYER_TOKEN)).size());
        assertEquals(0, expectSuccess(getAs("/api/buyer/favorite/list", BUYER2_TOKEN)).size());
    }
}
