package com.shop.online_shop.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("买家端-订单接口（2.15-2.17）")
class BuyerOrderApiTest extends ApiTestBase {

    private Map<String, Object> directOrder(int productId, Integer quantity) {
        Map<String, Object> body = new HashMap<>();
        body.put("productId", productId);
        if (quantity != null) {
            body.put("quantity", quantity);
        }
        return body;
    }

    private int createDirectOrder(String token, int productId, int quantity) throws Exception {
        JsonNode data = expectSuccess(postAs("/api/buyer/order", directOrder(productId, quantity), token));
        return data.path("id").asInt();
    }

    private int addToCart(String token, int productId, int quantity) throws Exception {
        Map<String, Object> body = Map.of("productId", productId, "quantity", quantity);
        return expectSuccess(postAs("/api/buyer/cart", body, token)).asInt();
    }

    private JsonNode history(String token) throws Exception {
        return expectSuccess(getAs("/api/buyer/order/history", token));
    }

    @Test
    @DisplayName("2.15 创建订单：未登录被拦截")
    void createOrder_requiresLogin() throws Exception {
        expectFail(postAs("/api/buyer/order", directOrder(1, 1), null), "请先登录");
    }

    @Test
    @DisplayName("2.15 直购下单成功：金额、状态、订单号、明细快照正确")
    void createOrder_directSuccess() throws Exception {
        JsonNode data = expectSuccess(postAs("/api/buyer/order", directOrder(1, 2), BUYER_TOKEN));

        assertEquals("CREATED", data.path("status").asText());
        assertEquals(0, new BigDecimal("11998.00").compareTo(data.path("totalAmount").decimalValue()));
        assertEquals("buyer01", data.path("buyerUsername").asText());
        assertTrue(data.path("orderNo").asText().matches("\\d{8}-\\d{4}"));
        JsonNode item = data.path("items").get(0);
        assertEquals(1, item.path("productId").asInt());
        assertEquals("iPhone 15", item.path("productName").asText());
        assertEquals(2, item.path("quantity").asInt());
        assertEquals(0, new BigDecimal("5999.00").compareTo(item.path("unitPrice").decimalValue()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM order_item", Integer.class));
    }

    @Test
    @DisplayName("2.15 直购下单：活动期内按活动价成交")
    void createOrder_usesSalePrice() throws Exception {
        JsonNode data = expectSuccess(postAs("/api/buyer/order", directOrder(4, 2), BUYER_TOKEN));

        assertEquals(0, new BigDecimal("318.00").compareTo(data.path("totalAmount").decimalValue()));
        assertEquals(0, new BigDecimal("159.00")
                .compareTo(data.path("items").get(0).path("unitPrice").decimalValue()));
    }

    @Test
    @DisplayName("2.15 购物车下单成功：已勾选条目移出购物车")
    void createOrder_fromCartRemovesItems() throws Exception {
        int first = addToCart(BUYER_TOKEN, 1, 2);
        int second = addToCart(BUYER_TOKEN, 2, 1);

        JsonNode data = expectSuccess(postAs("/api/buyer/order",
                Map.of("cartItemIds", java.util.List.of(first, second)), BUYER_TOKEN));

        assertEquals(0, new BigDecimal("20997.00").compareTo(data.path("totalAmount").decimalValue()));
        assertEquals(2, data.path("items").size());
        assertEquals(0, expectSuccess(getAs("/api/buyer/cart", BUYER_TOKEN)).size());
    }

    @Test
    @DisplayName("2.15 下单失败：既未勾选购物车也未指定商品")
    void createOrder_emptyRequest() throws Exception {
        expectFail(postAs("/api/buyer/order", Map.of(), BUYER_TOKEN), "购物车为空或未勾选商品");
    }

    @Test
    @DisplayName("2.15 下单失败：商品已下架")
    void createOrder_offlineProduct() throws Exception {
        expectFail(postAs("/api/buyer/order", directOrder(3, 1), BUYER_TOKEN), "商品已下架");
    }

    @Test
    @DisplayName("2.15 下单失败：库存不足")
    void createOrder_insufficientStock() throws Exception {
        JsonNode body = call(postAs("/api/buyer/order", directOrder(2, 2), BUYER_TOKEN));

        assertEquals(500, body.path("code").asInt());
        assertTrue(body.path("msg").asText().startsWith("库存不足"), "实际：" + body.path("msg").asText());
    }

    @Test
    @DisplayName("2.15 下单失败：直购数量必须大于0")
    void createOrder_invalidQuantity() throws Exception {
        expectFail(postAs("/api/buyer/order", directOrder(1, 0), BUYER_TOKEN), "数量必须大于0");
        expectFail(postAs("/api/buyer/order", directOrder(1, null), BUYER_TOKEN), "数量必须大于0");
    }

    @Test
    @DisplayName("2.15 下单失败：商品不存在")
    void createOrder_productNotFound() throws Exception {
        expectFail(postAs("/api/buyer/order", directOrder(999, 1), BUYER_TOKEN), "商品不存在");
    }

    @Test
    @DisplayName("2.15 下单失败：不能使用他人购物车条目")
    void createOrder_otherBuyerCartForbidden() throws Exception {
        int id = TestData.insertCartItem(jdbc, 100, 2, 1, 1);

        expectFail(postAs("/api/buyer/order", Map.of("cartItemIds", java.util.List.of(id)), BUYER_TOKEN),
                "无权访问");
    }

    @Test
    @DisplayName("2.16 订单历史：每页固定20条并含商品明细")
    void orderHistory_returnsPagedOrders() throws Exception {
        createDirectOrder(BUYER_TOKEN, 1, 1);
        createDirectOrder(BUYER_TOKEN, 4, 1);

        JsonNode data = history(BUYER_TOKEN);

        assertEquals(2, data.path("total").asInt());
        assertEquals(20, data.path("size").asInt());
        assertEquals(1, data.path("page").asInt());
        assertEquals(2, data.path("list").size());
        assertEquals("CREATED", data.path("list").get(0).path("status").asText());
        assertEquals(1, data.path("list").get(0).path("items").size());
    }

    @Test
    @DisplayName("2.16 订单历史：按用户隔离")
    void orderHistory_isolatedByBuyer() throws Exception {
        createDirectOrder(BUYER_TOKEN, 1, 1);

        assertEquals(1, history(BUYER_TOKEN).path("total").asInt());
        assertEquals(0, history(BUYER2_TOKEN).path("total").asInt());
    }

    @Test
    @DisplayName("2.16 订单历史：页码非法被拒绝")
    void orderHistory_invalidPage() throws Exception {
        expectFail(getAs("/api/buyer/order/history?page=0", BUYER_TOKEN), "页码必须大于等于1");
    }

    @Test
    @DisplayName("2.17 取消订单：CREATED 状态可取消")
    void cancelOrder_createdSuccess() throws Exception {
        int id = createDirectOrder(BUYER_TOKEN, 1, 1);

        expectSuccess(postEmptyAs("/api/buyer/order/" + id + "/cancel", BUYER_TOKEN));

        assertEquals("CANCELLED", history(BUYER_TOKEN).path("list").get(0).path("status").asText());
    }

    @Test
    @DisplayName("2.17 取消订单：CONFIRMED 状态可取消")
    void cancelOrder_confirmedSuccess() throws Exception {
        TestData.insertOrder(jdbc, 10, "20261111-0001", "CONFIRMED", 1, "100.00",
                LocalDateTime.of(2026, 11, 11, 9, 0));

        expectSuccess(postEmptyAs("/api/buyer/order/10/cancel", BUYER_TOKEN));

        String status = jdbc.queryForObject("SELECT status FROM orders WHERE id = 10", String.class);
        assertEquals("CANCELLED", status);
    }

    @Test
    @DisplayName("2.17 取消订单：SHIPPING 状态不可取消")
    void cancelOrder_shippingRejected() throws Exception {
        TestData.insertOrder(jdbc, 10, "20261111-0001", "SHIPPING", 1, "100.00",
                LocalDateTime.of(2026, 11, 11, 9, 0));

        expectFail(postEmptyAs("/api/buyer/order/10/cancel", BUYER_TOKEN), "当前状态不可取消");
    }

    @Test
    @DisplayName("2.17 取消订单：不能取消他人订单")
    void cancelOrder_otherBuyerForbidden() throws Exception {
        TestData.insertOrder(jdbc, 10, "20261111-0001", "CREATED", 2, "100.00",
                LocalDateTime.of(2026, 11, 11, 9, 0));

        expectFail(postEmptyAs("/api/buyer/order/10/cancel", BUYER_TOKEN), "无权访问");
    }

    @Test
    @DisplayName("2.17 取消订单：订单不存在")
    void cancelOrder_notFound() throws Exception {
        expectFail(postEmptyAs("/api/buyer/order/999/cancel", BUYER_TOKEN), "订单不存在");
    }
}
