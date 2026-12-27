package com.shop.online_shop.api;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;

/**
 * 集成测试基线数据。每个用例执行前重置，保证用例相互独立。
 *
 * 账号：buyer01 / buyer12345，buyer02 / buyer12345，
 *       seller01 / seller123，seller02 / seller123
 * 商品：1 iPhone 15（在售，库存10）；2 MacBook Air M3（在售，库存1）；
 *       3 iPad Air 5（已下架，库存0）；4 蓝牙耳机（在售，活动价159，库存50）；
 *       5 机械键盘（seller02 在售，库存5）；6 4K 显示器（在售，库存2，最新发布）
 */
final class TestData {

    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();
    private static final String BUYER_HASH = ENCODER.encode("buyer12345");
    private static final String SELLER_HASH = ENCODER.encode("seller123");

    private static final LocalDateTime BUYER1_CREATED = LocalDateTime.of(2026, 10, 10, 20, 15);
    private static final LocalDateTime BUYER2_CREATED = LocalDateTime.of(2026, 10, 11, 9, 0);

    private TestData() {
    }

    static void reset(JdbcTemplate jdbc) {
        jdbc.execute("DELETE FROM order_item");
        jdbc.execute("DELETE FROM orders");
        jdbc.execute("DELETE FROM cart_item");
        jdbc.execute("DELETE FROM favorite");
        jdbc.execute("DELETE FROM product");
        jdbc.execute("DELETE FROM category");
        jdbc.execute("DELETE FROM buyer_account");
        jdbc.execute("DELETE FROM seller");

        jdbc.update("INSERT INTO seller (username, password_hash, token) VALUES (?, ?, ?)",
                "seller01", SELLER_HASH, "seller-token");
        jdbc.update("INSERT INTO seller (username, password_hash, token) VALUES (?, ?, ?)",
                "seller02", SELLER_HASH, "seller2-token");

        jdbc.update("INSERT INTO buyer_account (id, username, password_hash, phone, default_trade_location, token, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                1, "buyer01", BUYER_HASH, "13800138000", "图书馆正门", "buyer-token", ts(BUYER1_CREATED));
        jdbc.update("INSERT INTO buyer_account (id, username, password_hash, phone, default_trade_location, token, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                2, "buyer02", BUYER_HASH, "13900000000", null, "buyer2-token", ts(BUYER2_CREATED));

        jdbc.update("INSERT INTO category (id, parent_id, category_name) VALUES (1, 0, '手机数码')");
        jdbc.update("INSERT INTO category (id, parent_id, category_name) VALUES (2, 0, '电脑办公')");
        jdbc.update("INSERT INTO category (id, parent_id, category_name) VALUES (5, 1, '手机')");
        jdbc.update("INSERT INTO category (id, parent_id, category_name) VALUES (6, 2, '笔记本电脑')");
        jdbc.update("INSERT INTO category (id, parent_id, category_name) VALUES (7, 1, '平板电脑')");

        LocalDateTime saleStart = LocalDateTime.now().minusDays(1);
        LocalDateTime saleEnd = LocalDateTime.now().plusDays(1);

        insertProduct(jdbc, 1, "iPhone 15", "<p>全新未拆封，支持全国联保。</p>",
                "[\"https://img.example.com/iphone.png\"]", "5999.00", null, null, null,
                "ONLINE", null, 10, LocalDateTime.of(2026, 10, 1, 10, 0), null, "seller01", 5);
        insertProduct(jdbc, 2, "MacBook Air M3", "<p>13 英寸，M3 芯片。</p>",
                "[\"https://img.example.com/mba-1.png\",\"https://img.example.com/mba-2.png\"]",
                "8999.00", null, null, null,
                "ONLINE", null, 1, LocalDateTime.of(2026, 10, 3, 9, 0), null, "seller01", 6);
        insertProduct(jdbc, 3, "iPad Air 5", "<p>M1 芯片，轻微使用痕迹。</p>",
                "[\"https://img.example.com/ipad.png\"]", "3899.00", null, null, null,
                "OFFLINE", "STOCK_OUT", 0, LocalDateTime.of(2026, 9, 1, 10, 0),
                LocalDateTime.of(2026, 9, 30, 22, 0), "seller01", 7);
        insertProduct(jdbc, 4, "蓝牙耳机", "<p>主动降噪，在保。</p>",
                "[\"https://img.example.com/earphone.png\"]", "199.00", "159.00", saleStart, saleEnd,
                "ONLINE", null, 50, LocalDateTime.of(2026, 10, 5, 20, 0), null, "seller01", 5);
        insertProduct(jdbc, 5, "机械键盘", "<p>87 键青轴。</p>",
                "[\"https://img.example.com/keyboard.png\"]", "299.00", null, null, null,
                "ONLINE", null, 5, LocalDateTime.of(2026, 10, 6, 12, 0), null, "seller02", 6);
        insertProduct(jdbc, 6, "4K 显示器", "<p>27 英寸 4K IPS。</p>",
                "[\"https://img.example.com/monitor.png\"]", "999.00", null, null, null,
                "ONLINE", null, 2, LocalDateTime.of(2026, 11, 1, 8, 0), null, "seller01", 6);

        // 显式插入主键后重置自增序列，避免后续接口自动插入时与种子数据主键冲突
        for (String table : new String[]{"buyer_account", "product", "category", "orders", "order_item", "cart_item", "favorite"}) {
            jdbc.execute("ALTER TABLE " + table + " ALTER COLUMN id RESTART WITH 1000");
        }
    }

    static void insertProduct(JdbcTemplate jdbc, int id, String name, String description, String imageUrls,
                              String price, String salePrice, LocalDateTime saleStart, LocalDateTime saleEnd,
                              String status, String offReason, int stock, LocalDateTime publishedAt,
                              LocalDateTime closedAt, String sellerId, int categoryId) {
        jdbc.update("INSERT INTO product (id, name, description, image_urls, price, sale_price, sale_start_at, "
                        + "sale_end_at, status, off_reason, stock, published_at, closed_at, seller_id, category_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, name, description, imageUrls, new BigDecimal(price),
                salePrice == null ? null : new BigDecimal(salePrice),
                saleStart == null ? null : ts(saleStart),
                saleEnd == null ? null : ts(saleEnd),
                status, offReason, stock, ts(publishedAt),
                closedAt == null ? null : ts(closedAt), sellerId, categoryId);
    }

    static int insertOrder(JdbcTemplate jdbc, int id, String orderNo, String status, int buyerId,
                           String total, LocalDateTime createdAt) {
        return insertOrder(jdbc, id, orderNo, status, buyerId, total, createdAt, createdAt);
    }

    static int insertOrder(JdbcTemplate jdbc, int id, String orderNo, String status, int buyerId,
                           String total, LocalDateTime createdAt, LocalDateTime updatedAt) {
        jdbc.update("INSERT INTO orders (id, order_no, status, total_amount, buyer_account_id, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, orderNo, status, new BigDecimal(total), buyerId, ts(createdAt), ts(updatedAt));
        return id;
    }

    static void insertOrderItem(JdbcTemplate jdbc, int id, int orderId, int productId,
                                String productName, String unitPrice, int quantity) {
        jdbc.update("INSERT INTO order_item (id, order_id, product_id, product_name, unit_price, quantity) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                id, orderId, productId, productName, new BigDecimal(unitPrice), quantity);
    }

    /** 直接写一条购物车记录（用于构造他人数据等场景） */
    static int insertCartItem(JdbcTemplate jdbc, int id, int buyerId, int productId, int quantity) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO cart_item (id, buyer_account_id, product_id, quantity, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                id, buyerId, productId, quantity, ts(now), ts(now));
        return id;
    }

    static Timestamp ts(LocalDateTime time) {
        return Timestamp.valueOf(time);
    }
}
