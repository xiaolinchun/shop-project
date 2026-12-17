package com.shop.online_shop.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

@DisplayName("卖家端-账号与商品接口（3.1-3.11、3.24）")
class SellerAccountProductApiTest extends ApiTestBase {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private Map<String, Object> loginBody(String username, String password) {
        Map<String, Object> body = new HashMap<>();
        body.put("username", username);
        body.put("password", password);
        return body;
    }

    private Map<String, Object> productBody(String name, String price, Integer categoryId, Integer stock) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("description", "<p>测试商品</p>");
        body.put("imageUrls", List.of("https://img.example.com/new.png"));
        body.put("price", price == null ? null : new BigDecimal(price));
        body.put("categoryId", categoryId);
        body.put("stock", stock);
        return body;
    }

    private MockMultipartHttpServletRequestBuilder uploadAs(String token) {
        return withToken(multipart("/api/seller/product/image/upload"), token);
    }

    private MockMultipartHttpServletRequestBuilder withToken(MockMultipartHttpServletRequestBuilder builder,
                                                             String token) {
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder;
    }

    // ===================== 3.1 - 3.2 账号 =====================

    @Test
    @DisplayName("3.1 卖家登录：成功返回48位令牌并持久化")
    void login_success() throws Exception {
        JsonNode data = expectSuccess(postAs("/api/seller/login",
                loginBody("seller01", "seller123"), null));

        assertEquals(48, data.asText().length());
        assertEquals(data.asText(),
                jdbc.queryForObject("SELECT token FROM seller WHERE username = 'seller01'", String.class));
    }

    @Test
    @DisplayName("3.1 卖家登录：密码错误")
    void login_wrongPassword() throws Exception {
        expectFail(postAs("/api/seller/login", loginBody("seller01", "bad"), null), "用户名或密码错误");
    }

    @Test
    @DisplayName("3.1 卖家登录：账号不存在")
    void login_unknownUser() throws Exception {
        expectFail(postAs("/api/seller/login", loginBody("nobody", "seller123"), null), "用户名或密码错误");
    }

    @Test
    @DisplayName("3.1 卖家登录：用户名为空")
    void login_blankUsername() throws Exception {
        expectFail(postAs("/api/seller/login", loginBody("", "seller123"), null), "用户名不能为空");
    }

    @Test
    @DisplayName("卖家接口鉴权：未携带或携带非法令牌被拦截")
    void sellerApi_requiresToken() throws Exception {
        expectFail(getAs("/api/seller/product/list", null), "请先登录");
        expectFail(getAs("/api/seller/product/list", "bad-token"), "请先登录");
    }

    @Test
    @DisplayName("3.2 修改密码：成功后新密码可登录")
    void modifyPassword_success() throws Exception {
        expectSuccess(postAs("/api/seller/password/modify",
                Map.of("username", "seller01", "oldPassword", "seller123", "newPassword", "newpass123"),
                SELLER_TOKEN));

        JsonNode token = expectSuccess(postAs("/api/seller/login",
                loginBody("seller01", "newpass123"), null));
        assertEquals(48, token.asText().length());
    }

    @Test
    @DisplayName("3.2 修改密码：旧密码错误")
    void modifyPassword_wrongOldPassword() throws Exception {
        expectFail(postAs("/api/seller/password/modify",
                Map.of("username", "seller01", "oldPassword", "wrong", "newPassword", "newpass123"),
                SELLER_TOKEN), "旧密码错误");
    }

    @Test
    @DisplayName("3.2 修改密码：新密码少于8位")
    void modifyPassword_shortNewPassword() throws Exception {
        expectFail(postAs("/api/seller/password/modify",
                Map.of("username", "seller01", "oldPassword", "seller123", "newPassword", "1234567"),
                SELLER_TOKEN), "新密码不少于8位");
    }

    // ===================== 3.4 发布商品 =====================

    @Test
    @DisplayName("3.4 发布商品：成功且默认在售")
    void publish_success() throws Exception {
        expectSuccess(postAs("/api/seller/product/publish",
                productBody("新商品", "199.99", 5, 3), SELLER_TOKEN));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, off_reason, stock, seller_id, category_id FROM product WHERE name = '新商品'");
        assertEquals("ONLINE", row.get("status"));
        assertNull(row.get("off_reason"));
        assertEquals(3, ((Number) row.get("stock")).intValue());
        assertEquals("seller01", row.get("seller_id"));
        assertEquals(5, ((Number) row.get("category_id")).intValue());
    }

    @Test
    @DisplayName("3.4 发布商品：不允许挂到一级分类")
    void publish_topLevelCategoryRejected() throws Exception {
        expectFail(postAs("/api/seller/product/publish",
                productBody("新商品", "199.99", 1, 3), SELLER_TOKEN), "不允许挂载到一级分类");
    }

    @Test
    @DisplayName("3.4 发布商品：分类不存在")
    void publish_categoryNotFound() throws Exception {
        expectFail(postAs("/api/seller/product/publish",
                productBody("新商品", "199.99", 999, 3), SELLER_TOKEN), "分类ID无效");
    }

    @Test
    @DisplayName("3.4 发布商品：价格必须大于0")
    void publish_invalidPrice() throws Exception {
        expectFail(postAs("/api/seller/product/publish",
                productBody("新商品", "0", 5, 3), SELLER_TOKEN), "价格必须大于0");
    }

    @Test
    @DisplayName("3.4 发布商品：库存至少为1")
    void publish_invalidStock() throws Exception {
        expectFail(postAs("/api/seller/product/publish",
                productBody("新商品", "199.99", 5, 0), SELLER_TOKEN), "库存至少为1");
    }

    @Test
    @DisplayName("3.4 发布商品：名称不能为空")
    void publish_blankName() throws Exception {
        expectFail(postAs("/api/seller/product/publish",
                productBody("  ", "199.99", 5, 3), SELLER_TOKEN), "商品名称不能为空");
    }

    // ===================== 3.5 - 3.11 商品管理 =====================

    @Test
    @DisplayName("3.5 商品列表：默认展示在售商品，仅返回本卖家数据")
    void listProducts_filtersBySellerAndStatus() throws Exception {
        JsonNode all = expectSuccess(getAs("/api/seller/product/list", SELLER_TOKEN));
        assertEquals(4, all.path("total").asInt());

        JsonNode online = expectSuccess(getAs("/api/seller/product/list?status=ONLINE", SELLER_TOKEN));
        assertEquals(4, online.path("total").asInt());

        JsonNode offline = expectSuccess(getAs("/api/seller/product/list?status=OFFLINE", SELLER_TOKEN));
        assertEquals(1, offline.path("total").asInt());
        assertEquals(3, offline.path("list").get(0).path("id").asInt());
    }

    @Test
    @DisplayName("3.5 商品列表：关键词、分类、分页与非法状态")
    void listProducts_filtersAndValidates() throws Exception {
        JsonNode byKeyword = expectSuccess(getAs("/api/seller/product/list?keyword=MacBook", SELLER_TOKEN));
        assertEquals(1, byKeyword.path("total").asInt());

        JsonNode byCategory = expectSuccess(getAs("/api/seller/product/list?categoryId=5", SELLER_TOKEN));
        assertEquals(2, byCategory.path("total").asInt());

        JsonNode paged = expectSuccess(getAs("/api/seller/product/list?page=2&size=2", SELLER_TOKEN));
        assertEquals(4, paged.path("total").asInt());
        assertEquals(2, paged.path("page").asInt());

        expectFail(getAs("/api/seller/product/list?status=UNKNOWN", SELLER_TOKEN), "商品状态不正确");
        expectFail(getAs("/api/seller/product/list?page=0", SELLER_TOKEN), "页码必须大于0");
    }

    @Test
    @DisplayName("3.5 商品卡片：在途量、已发货量与预警标记口径正确")
    void listProducts_fillsSellerMetrics() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        TestData.insertOrder(jdbc, 10, "20261111-0001", "CONFIRMED", 1, "100.00", now);
        TestData.insertOrderItem(jdbc, 10, 10, 1, "iPhone 15", "5999.00", 2);
        TestData.insertOrder(jdbc, 11, "20261111-0002", "SHIPPING", 2, "100.00", now);
        TestData.insertOrderItem(jdbc, 11, 11, 1, "iPhone 15", "5999.00", 1);

        JsonNode product = expectSuccess(getAs("/api/seller/product/1", SELLER_TOKEN));

        assertEquals(3, product.path("pendingQuantity").asInt());
        assertEquals(1, product.path("shippedQuantity").asInt());
        assertEquals(false, product.path("pendingAlert").asBoolean());
    }

    @Test
    @DisplayName("3.5 商品卡片：在途量达到库存时触发预警")
    void listProducts_pendingAlertWhenPendingReachStock() throws Exception {
        TestData.insertOrder(jdbc, 10, "20261111-0001", "CONFIRMED", 1, "100.00", LocalDateTime.now());
        TestData.insertOrderItem(jdbc, 10, 10, 6, "4K 显示器", "999.00", 2);

        JsonNode product = expectSuccess(getAs("/api/seller/product/6", SELLER_TOKEN));

        assertEquals(2, product.path("pendingQuantity").asInt());
        assertEquals(true, product.path("pendingAlert").asBoolean());
    }

    @Test
    @DisplayName("3.6 历史商品：仅返回本卖家已下架商品")
    void listHistoryProducts_returnsOfflineOnly() throws Exception {
        JsonNode data = expectSuccess(getAs("/api/seller/product/history", SELLER_TOKEN));

        assertEquals(1, data.size());
        assertEquals(3, data.get(0).path("id").asInt());
        assertEquals("OFFLINE", data.get(0).path("status").asText());
    }

    @Test
    @DisplayName("3.7 商品详情：本人商品可查，他人商品不可越权")
    void getProductDetail_checksOwnership() throws Exception {
        JsonNode own = expectSuccess(getAs("/api/seller/product/1", SELLER_TOKEN));
        assertEquals("iPhone 15", own.path("name").asText());
        assertEquals("手机数码 / 手机", own.path("categoryName").asText());

        expectFail(getAs("/api/seller/product/5", SELLER_TOKEN), "无权访问");
        expectFail(getAs("/api/seller/product/999", SELLER_TOKEN), "商品不存在");
    }

    @Test
    @DisplayName("3.8 修改库存：成功更新")
    void updateStock_success() throws Exception {
        expectSuccess(postEmptyAs("/api/seller/product/stock/1?stock=20", SELLER_TOKEN));

        assertEquals(20, jdbc.queryForObject("SELECT stock FROM product WHERE id = 1", Integer.class));
    }

    @Test
    @DisplayName("3.8 修改库存：负数、超上限与缺参被拒绝")
    void updateStock_invalidInput() throws Exception {
        expectFail(postEmptyAs("/api/seller/product/stock/1?stock=-1", SELLER_TOKEN), "库存不能为负");
        expectFail(postEmptyAs("/api/seller/product/stock/1?stock=100000", SELLER_TOKEN), "库存不能超过99999");
        expectFail(postEmptyAs("/api/seller/product/stock/1", SELLER_TOKEN), "缺少必要参数：stock");
    }

    @Test
    @DisplayName("3.8 修改库存：存在进行中订单时不能清零")
    void updateStock_zeroWithActiveOrderRejected() throws Exception {
        TestData.insertOrder(jdbc, 10, "20261111-0001", "CREATED", 1, "100.00", LocalDateTime.now());
        TestData.insertOrderItem(jdbc, 10, 10, 1, "iPhone 15", "5999.00", 1);

        expectFail(postEmptyAs("/api/seller/product/stock/1?stock=0", SELLER_TOKEN),
                "存在进行中的订单，请先处理完订单");
    }

    @Test
    @DisplayName("3.8 修改库存：清零后自动下架并记录 STOCK_OUT")
    void updateStock_zeroAutoOffline() throws Exception {
        expectSuccess(postEmptyAs("/api/seller/product/stock/2?stock=0", SELLER_TOKEN));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, off_reason, stock, closed_at FROM product WHERE id = 2");
        assertEquals("OFFLINE", row.get("status"));
        assertEquals("STOCK_OUT", row.get("off_reason"));
        assertEquals(0, ((Number) row.get("stock")).intValue());
        assertNotNull(row.get("closed_at"));
    }

    @Test
    @DisplayName("3.9 修改分类：成功调整")
    void changeCategory_success() throws Exception {
        expectSuccess(postEmptyAs("/api/seller/product/1/recategory?categoryId=6", SELLER_TOKEN));

        assertEquals(6, jdbc.queryForObject("SELECT category_id FROM product WHERE id = 1", Integer.class));
    }

    @Test
    @DisplayName("3.9 修改分类：一级分类、无效分类、越权商品被拒绝")
    void changeCategory_invalidCases() throws Exception {
        expectFail(postEmptyAs("/api/seller/product/1/recategory?categoryId=1", SELLER_TOKEN),
                "不允许挂载到一级分类");
        expectFail(postEmptyAs("/api/seller/product/1/recategory?categoryId=999", SELLER_TOKEN),
                "分类须存在");
        expectFail(postEmptyAs("/api/seller/product/1/recategory?categoryId=0", SELLER_TOKEN),
                "分类ID无效");
        expectFail(postEmptyAs("/api/seller/product/5/recategory?categoryId=6", SELLER_TOKEN), "无权访问");
    }

    @Test
    @DisplayName("3.10 下架商品：成功记录 MANUAL")
    void offlineProduct_success() throws Exception {
        expectSuccess(postEmptyAs("/api/seller/product/off/2", SELLER_TOKEN));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, off_reason, closed_at FROM product WHERE id = 2");
        assertEquals("OFFLINE", row.get("status"));
        assertEquals("MANUAL", row.get("off_reason"));
        assertNotNull(row.get("closed_at"));
    }

    @Test
    @DisplayName("3.10 下架商品：存在未完成订单时拒绝")
    void offlineProduct_withActiveOrderRejected() throws Exception {
        TestData.insertOrder(jdbc, 10, "20261111-0001", "CONFIRMED", 1, "100.00", LocalDateTime.now());
        TestData.insertOrderItem(jdbc, 10, 10, 1, "iPhone 15", "5999.00", 1);

        expectFail(postEmptyAs("/api/seller/product/off/1", SELLER_TOKEN), "存在未完成订单，无法下架");
    }

    @Test
    @DisplayName("3.10 下架商品：已下架商品重复下架幂等")
    void offlineProduct_alreadyOffline() throws Exception {
        expectSuccess(postEmptyAs("/api/seller/product/off/3", SELLER_TOKEN));
    }

    @Test
    @DisplayName("3.11 上架商品：库存为0不可上架")
    void onlineProduct_zeroStockRejected() throws Exception {
        expectFail(postEmptyAs("/api/seller/product/on/3", SELLER_TOKEN), "库存为0，无法上架");
    }

    @Test
    @DisplayName("3.11 上架商品：成功恢复在售并清空下架信息")
    void onlineProduct_success() throws Exception {
        expectSuccess(postEmptyAs("/api/seller/product/off/2", SELLER_TOKEN));
        expectSuccess(postEmptyAs("/api/seller/product/on/2", SELLER_TOKEN));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, off_reason, closed_at FROM product WHERE id = 2");
        assertEquals("ONLINE", row.get("status"));
        assertNull(row.get("off_reason"));
        assertNull(row.get("closed_at"));
    }

    @Test
    @DisplayName("3.24 设置活动价：成功写入活动价与起止时间")
    void setSalePrice_success() throws Exception {
        LocalDateTime start = LocalDateTime.now().plusHours(1);
        LocalDateTime end = start.plusDays(2);

        expectSuccess(postAs("/api/seller/product/1/sale",
                Map.of("salePrice", new BigDecimal("4999.00"),
                        "saleStartAt", start.format(DATE_TIME),
                        "saleEndAt", end.format(DATE_TIME)), SELLER_TOKEN));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT sale_price, sale_start_at, sale_end_at FROM product WHERE id = 1");
        assertEquals(0, new BigDecimal("4999.00").compareTo((BigDecimal) row.get("sale_price")));
        assertNotNull(row.get("sale_start_at"));
        assertNotNull(row.get("sale_end_at"));
    }

    @Test
    @DisplayName("3.24 设置活动价：已有进行中活动时拒绝")
    void setSalePrice_existingPromotionRejected() throws Exception {
        expectSuccess(postAs("/api/seller/product/1/sale",
                Map.of("salePrice", new BigDecimal("4999.00"),
                        "saleStartAt", LocalDateTime.now().format(DATE_TIME),
                        "saleEndAt", LocalDateTime.now().plusDays(2).format(DATE_TIME)), SELLER_TOKEN));

        expectFail(postAs("/api/seller/product/1/sale",
                Map.of("salePrice", new BigDecimal("3999.00"),
                        "saleStartAt", LocalDateTime.now().format(DATE_TIME),
                        "saleEndAt", LocalDateTime.now().plusDays(3).format(DATE_TIME)), SELLER_TOKEN),
                "该商品已有进行中的活动");
    }

    @Test
    @DisplayName("3.24 设置活动价：起止时间非法与活动价非法被拒绝")
    void setSalePrice_invalidInput() throws Exception {
        LocalDateTime start = LocalDateTime.now().plusDays(2);
        LocalDateTime end = LocalDateTime.now().plusDays(1);
        expectFail(postAs("/api/seller/product/1/sale",
                Map.of("salePrice", new BigDecimal("4999.00"),
                        "saleStartAt", start.format(DATE_TIME),
                        "saleEndAt", end.format(DATE_TIME)), SELLER_TOKEN), "结束时间必须晚于开始时间");

        expectFail(postAs("/api/seller/product/1/sale",
                Map.of("salePrice", new BigDecimal("0"),
                        "saleStartAt", start.format(DATE_TIME),
                        "saleEndAt", start.plusDays(1).format(DATE_TIME)), SELLER_TOKEN), "活动价必须大于0");
    }

    @Test
    @DisplayName("3.3 上传商品图片：空文件、非法格式被拒绝")
    void upload_rejectsInvalidFile() throws Exception {
        MockMultipartFile empty = new MockMultipartFile("file", "a.png", "image/png", new byte[0]);
        expectFail(uploadAs(SELLER_TOKEN).file(empty), "图片不能为空");

        MockMultipartFile txt = new MockMultipartFile("file", "a.txt", "text/plain", "abc".getBytes());
        expectFail(uploadAs(SELLER_TOKEN).file(txt), "仅支持 JPG/PNG 格式图片");
    }

    @Test
    @DisplayName("3.3 上传商品图片：超过5MB被拒绝")
    void upload_rejectsOversizeFile() throws Exception {
        MockMultipartFile big = new MockMultipartFile("file", "big.png", "image/png",
                new byte[6 * 1024 * 1024]);

        expectFail(uploadAs(SELLER_TOKEN).file(big), "图片大小不能超过5MB");
    }

    @Test
    @DisplayName("3.3 上传商品图片：PNG 上传成功并返回可访问路径")
    void upload_success() throws Exception {
        MockMultipartFile png = new MockMultipartFile("file", "a.png", "image/png",
                new byte[]{(byte) 0x89, 'P', 'N', 'G'});

        JsonNode data = expectSuccess(uploadAs(SELLER_TOKEN).file(png));

        assertTrue(data.asText().matches("/uploads/[0-9a-f]{32}\\.png"), "实际：" + data.asText());
    }
}
