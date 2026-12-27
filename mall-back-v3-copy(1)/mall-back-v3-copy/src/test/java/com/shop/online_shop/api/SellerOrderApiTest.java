package com.shop.online_shop.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("卖家端-订单接口（3.12-3.17）")
class SellerOrderApiTest extends ApiTestBase {

    private static final LocalDateTime BASE = LocalDateTime.of(2026, 11, 11, 9, 0);

    private int orderWithItem(int orderId, String orderNo, String status, int productId,
                              String productName, String unitPrice, int quantity, LocalDateTime createdAt) {
        TestData.insertOrder(jdbc, orderId, orderNo, status, 1, unitPrice, createdAt);
        TestData.insertOrderItem(jdbc, orderId, orderId, productId, productName, unitPrice, quantity);
        return orderId;
    }

    private String orderStatus(int orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }

    private int stockOf(int productId) {
        return jdbc.queryForObject("SELECT stock FROM product WHERE id = ?", Integer.class, productId);
    }

    @Test
    @DisplayName("3.12 商品订单列表：返回该商品全部订单并按创建时间升序")
    void getProductOrders_returnsOrdersAsc() throws Exception {
        orderWithItem(10, "20261111-0001", "CREATED", 1, "iPhone 15", "5999.00", 1, BASE);
        orderWithItem(11, "20261111-0002", "CONFIRMED", 1, "iPhone 15", "5999.00", 2, BASE.plusHours(1));

        JsonNode data = expectSuccess(getAs("/api/seller/product/1/orders", SELLER_TOKEN));

        assertEquals(2, data.path("total").asInt());
        assertEquals(10, data.path("list").get(0).path("id").asInt());
        assertEquals(11, data.path("list").get(1).path("id").asInt());
        assertEquals("CREATED", data.path("list").get(0).path("status").asText());
        assertEquals(1, data.path("list").get(0).path("items").size());
        assertTrue(data.path("list").get(0).path("stayDays").asInt() >= 0);
    }

    @Test
    @DisplayName("3.12 商品订单列表：无订单返回空页")
    void getProductOrders_empty() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/seller/product/4/orders", SELLER_TOKEN));

        assertEquals(0, data.path("total").asInt());
        assertEquals(0, data.path("list").size());
    }

    @Test
    @DisplayName("3.12 商品订单列表：他人商品不可查看")
    void getProductOrders_otherSellerForbidden() throws Exception {
        expectFail(getAs("/api/seller/product/5/orders", SELLER_TOKEN), "无权访问");
    }

    @Test
    @DisplayName("3.13 商家确认：CREATED → CONFIRMED，不可重复确认")
    void confirmOrder_stateTransition() throws Exception {
        orderWithItem(10, "20261111-0001", "CREATED", 1, "iPhone 15", "5999.00", 1, BASE);

        expectSuccess(postEmptyAs("/api/seller/order/10/confirm", SELLER_TOKEN));
        assertEquals("CONFIRMED", orderStatus(10));

        expectFail(postEmptyAs("/api/seller/order/10/confirm", SELLER_TOKEN), "当前状态不允许该操作");
    }

    @Test
    @DisplayName("3.13 商家确认：订单不存在")
    void confirmOrder_notFound() throws Exception {
        expectFail(postEmptyAs("/api/seller/order/999/confirm", SELLER_TOKEN), "订单不存在");
    }

    @Test
    @DisplayName("3.14 备货完成：CONFIRMED → STOCKED，不可跳跃")
    void markStockDone_stateTransition() throws Exception {
        orderWithItem(10, "20261111-0001", "CREATED", 1, "iPhone 15", "5999.00", 1, BASE);
        expectFail(postEmptyAs("/api/seller/order/10/stock-done", SELLER_TOKEN), "当前状态不允许该操作");

        jdbc.update("UPDATE orders SET status = 'CONFIRMED' WHERE id = 10");
        expectSuccess(postEmptyAs("/api/seller/order/10/stock-done", SELLER_TOKEN));
        assertEquals("STOCKED", orderStatus(10));
    }

    @Test
    @DisplayName("3.15 开始发货：STOCKED → SHIPPING")
    void shipOrder_success() throws Exception {
        orderWithItem(10, "20261111-0001", "STOCKED", 1, "iPhone 15", "5999.00", 2, BASE);

        expectSuccess(postEmptyAs("/api/seller/order/10/ship", SELLER_TOKEN));

        assertEquals("SHIPPING", orderStatus(10));
        assertEquals(10, stockOf(1), "发货环节只校验库存，不扣减");
    }

    @Test
    @DisplayName("3.15 开始发货：库存不足被拒绝（AB-15）")
    void shipOrder_insufficientStock() throws Exception {
        orderWithItem(10, "20261111-0001", "STOCKED", 2, "MacBook Air M3", "8999.00", 2, BASE);

        JsonNode body = call(postEmptyAs("/api/seller/order/10/ship", SELLER_TOKEN));

        assertEquals(500, body.path("code").asInt());
        assertTrue(body.path("msg").asText().startsWith("库存不足"), "实际：" + body.path("msg").asText());
        assertEquals("STOCKED", orderStatus(10));
    }

    @Test
    @DisplayName("3.15 开始发货：未备货完成不可发货")
    void shipOrder_wrongStatus() throws Exception {
        orderWithItem(10, "20261111-0001", "CONFIRMED", 1, "iPhone 15", "5999.00", 1, BASE);

        expectFail(postEmptyAs("/api/seller/order/10/ship", SELLER_TOKEN), "当前状态不允许该操作");
    }

    @Test
    @DisplayName("3.15 开始发货：商品不存在")
    void shipOrder_productNotFound() throws Exception {
        orderWithItem(10, "20261111-0001", "STOCKED", 999, "已删除商品", "1.00", 1, BASE);

        expectFail(postEmptyAs("/api/seller/order/10/ship", SELLER_TOKEN), "商品不存在");
    }

    @Test
    @DisplayName("3.16 交易完成：SHIPPING → COMPLETED 并扣减库存（AB-17）")
    void completeOrder_deductsStock() throws Exception {
        orderWithItem(10, "20261111-0001", "SHIPPING", 1, "iPhone 15", "5999.00", 2, BASE);

        expectSuccess(postEmptyAs("/api/seller/order/10/complete", SELLER_TOKEN));

        assertEquals("COMPLETED", orderStatus(10));
        assertEquals(8, stockOf(1));
    }

    @Test
    @DisplayName("3.16 交易完成：库存扣减为0时自动下架")
    void completeOrder_autoOfflineWhenStockZero() throws Exception {
        orderWithItem(10, "20261111-0001", "SHIPPING", 6, "4K 显示器", "999.00", 2, BASE);

        expectSuccess(postEmptyAs("/api/seller/order/10/complete", SELLER_TOKEN));

        java.util.Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, off_reason FROM product WHERE id = 6");
        assertEquals(0, stockOf(6));
        assertEquals("OFFLINE", row.get("status"));
        assertEquals("STOCK_OUT", row.get("off_reason"));
    }

    @Test
    @DisplayName("3.16 交易完成：不可重复完成")
    void completeOrder_repeatRejected() throws Exception {
        orderWithItem(10, "20261111-0001", "SHIPPING", 1, "iPhone 15", "5999.00", 1, BASE);
        expectSuccess(postEmptyAs("/api/seller/order/10/complete", SELLER_TOKEN));

        expectFail(postEmptyAs("/api/seller/order/10/complete", SELLER_TOKEN), "当前状态不允许该操作");
    }

    @Test
    @DisplayName("3.16 交易完成：库存被外部改小后拒绝成交")
    void completeOrder_insufficientStock() throws Exception {
        orderWithItem(10, "20261111-0001", "SHIPPING", 1, "iPhone 15", "5999.00", 3, BASE);
        jdbc.update("UPDATE product SET stock = 1 WHERE id = 1");

        JsonNode body = call(postEmptyAs("/api/seller/order/10/complete", SELLER_TOKEN));

        assertEquals(500, body.path("code").asInt());
        assertTrue(body.path("msg").asText().startsWith("库存不足"), "实际：" + body.path("msg").asText());
        assertEquals("SHIPPING", orderStatus(10), "失败时应回滚状态");
    }

    @Test
    @DisplayName("3.17 卖家取消订单：发货中可取消")
    void cancelOrder_shippingSuccess() throws Exception {
        orderWithItem(10, "20261111-0001", "SHIPPING", 1, "iPhone 15", "5999.00", 1, BASE);

        expectSuccess(postEmptyAs("/api/seller/order/10/cancel", SELLER_TOKEN));

        assertEquals("CANCELLED", orderStatus(10));
    }

    @Test
    @DisplayName("3.17 卖家取消订单：已完成不可取消")
    void cancelOrder_completedRejected() throws Exception {
        orderWithItem(10, "20261111-0001", "COMPLETED", 1, "iPhone 15", "5999.00", 1, BASE);

        expectFail(postEmptyAs("/api/seller/order/10/cancel", SELLER_TOKEN), "当前状态不可取消");
    }

    @Test
    @DisplayName("3.17 卖家取消订单：已取消不可重复取消")
    void cancelOrder_cancelledRejected() throws Exception {
        orderWithItem(10, "20261111-0001", "CANCELLED", 1, "iPhone 15", "5999.00", 1, BASE);

        expectFail(postEmptyAs("/api/seller/order/10/cancel", SELLER_TOKEN), "当前状态不可取消");
    }

    @Test
    @DisplayName("3.12/AB-16 卡单标记：备货后库存不足时展示需求、当前库存与已发货量")
    void productOrders_marksShipBlocked() throws Exception {
        orderWithItem(10, "20261111-0001", "STOCKED", 2, "MacBook Air M3", "8999.00", 5, BASE);

        JsonNode item = expectSuccess(getAs("/api/seller/product/2/orders", SELLER_TOKEN))
                .path("list").get(0);

        assertEquals(true, item.path("shipBlocked").asBoolean());
        assertEquals(5, item.path("needQty").asInt());
        assertEquals(1, item.path("currentStock").asInt());
        assertEquals(0, item.path("shippedQty").asInt());
    }
}
