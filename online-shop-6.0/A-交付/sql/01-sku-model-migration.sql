-- ============================================================
-- A-02 · SKU 模型改造脚本（MySQL 8.x）
-- 目标库：online_shop_v4
-- 使用前提：已备份数据库；本脚本每个 DDL 只执行一次
-- 执行顺序：01（本文件）→ 02-agent-product-views.sql
-- ============================================================
SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 1;
USE `online_shop_v4`;

-- ------------------------------------------------------------
-- 1. product 扩展：SPU 公共属性
-- ------------------------------------------------------------
ALTER TABLE `product`
    ADD COLUMN `attributes` JSON NULL
        COMMENT 'SPU 公共属性（品牌/型号/保修等），与 SKU 属性合并后供 agent feed 使用'
        AFTER `description`;

-- ------------------------------------------------------------
-- 2. 新增 SKU 表（价格单位：分；库存：SKU 账面库存）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `product_sku` (
    `id`              int          NOT NULL AUTO_INCREMENT,
    `product_id`      int          NOT NULL COMMENT '所属 SPU（product.id）',
    `sku_code`        varchar(64)  NOT NULL COMMENT '对外稳定编码 P-{productId}-{variantCode}',
    `spec_name`       varchar(128) NOT NULL DEFAULT '标准版' COMMENT '规格展示名',
    `attributes`      json         NULL COMMENT '变体属性，如 {"颜色":"黑色","容量":"256GB"}',
    `price_cents`     int          NOT NULL COMMENT '发布价（分）',
    `sale_price_cents` int         NULL COMMENT '活动价（分）',
    `sale_start_at`   datetime     NULL COMMENT '活动开始时间',
    `sale_end_at`     datetime     NULL COMMENT '活动结束时间',
    `stock`           int          NOT NULL DEFAULT 0 COMMENT 'SKU 账面库存（非负整数）',
    `status`          varchar(20)  NOT NULL DEFAULT 'ONLINE' COMMENT 'ONLINE / OFFLINE',
    `image_urls`      json         NULL COMMENT '规格图 JSON 数组；为空回退 SPU 图',
    `published_at`    datetime     NULL COMMENT '发布时间',
    `created_at`      datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`      datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_sku_code` (`sku_code`),
    UNIQUE KEY `uk_product_spec` (`product_id`, `spec_name`),
    KEY `idx_sku_product` (`product_id`),
    KEY `idx_sku_status` (`status`),
    CONSTRAINT `fk_sku_product` FOREIGN KEY (`product_id`) REFERENCES `product` (`id`),
    CONSTRAINT `chk_sku_price` CHECK (`price_cents` >= 0),
    CONSTRAINT `chk_sku_stock` CHECK (`stock` >= 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'SKU 表（最小可售单元，ACP feed 的行粒度）';

-- ------------------------------------------------------------
-- 3. order_item 扩展：下单规格快照
--    保持可空，避免尚未改造的 Web 下单代码写入失败
-- ------------------------------------------------------------
ALTER TABLE `order_item`
    ADD COLUMN `sku_id` int NULL COMMENT '下单 SKU（product_sku.id）' AFTER `product_id`,
    ADD COLUMN `sku_code` varchar(64) NULL COMMENT 'SKU 编码快照' AFTER `sku_id`,
    ADD COLUMN `sku_attributes` json NULL COMMENT 'SKU 属性快照' AFTER `product_name`;

-- ------------------------------------------------------------
-- 4. cart_item 扩展：购物车行可定位规格
-- ------------------------------------------------------------
ALTER TABLE `cart_item`
    ADD COLUMN `sku_id` int NULL COMMENT '加入购物车的 SKU（product_sku.id）' AFTER `product_id`;

-- ------------------------------------------------------------
-- 5. 回填：每个现有商品生成 1 个默认 SKU（P-{id}-STD）
--    价格 元→分 四舍五入；库存与状态保持一致
-- ------------------------------------------------------------
INSERT INTO `product_sku`
    (`product_id`, `sku_code`, `spec_name`, `attributes`,
     `price_cents`, `sale_price_cents`, `sale_start_at`, `sale_end_at`,
     `stock`, `status`, `image_urls`, `published_at`)
SELECT p.`id`,
       CONCAT('P-', p.`id`, '-STD'),
       '标准版',
       JSON_OBJECT(),
       CAST(ROUND(p.`price` * 100) AS SIGNED),
       CASE WHEN p.`sale_price` IS NULL THEN NULL
            ELSE CAST(ROUND(p.`sale_price` * 100) AS SIGNED) END,
       p.`sale_start_at`,
       p.`sale_end_at`,
       p.`stock`,
       p.`status`,
       CASE WHEN p.`image_urls` IS NULL THEN NULL
            ELSE CAST(p.`image_urls` AS JSON) END,
       p.`published_at`
FROM `product` p
WHERE NOT EXISTS (SELECT 1 FROM `product_sku` s WHERE s.`product_id` = p.`id`);

-- ------------------------------------------------------------
-- 6. 回填：历史订单明细挂到默认 SKU
-- ------------------------------------------------------------
UPDATE `order_item` oi
JOIN `product_sku` s
  ON s.`product_id` = oi.`product_id`
 AND s.`sku_code` = CONCAT('P-', oi.`product_id`, '-STD')
SET oi.`sku_id` = s.`id`,
    oi.`sku_code` = s.`sku_code`,
    oi.`sku_attributes` = JSON_OBJECT()
WHERE oi.`sku_id` IS NULL;

-- ------------------------------------------------------------
-- 7. 回填：历史购物车行挂到默认 SKU
-- ------------------------------------------------------------
UPDATE `cart_item` ci
JOIN `product_sku` s
  ON s.`product_id` = ci.`product_id`
 AND s.`sku_code` = CONCAT('P-', ci.`product_id`, '-STD')
SET ci.`sku_id` = s.`id`
WHERE ci.`sku_id` IS NULL;

-- ------------------------------------------------------------
-- 8. 索引与外键（回填完成后建立）
-- ------------------------------------------------------------
ALTER TABLE `order_item`
    ADD KEY `idx_item_sku` (`sku_id`),
    ADD CONSTRAINT `fk_item_sku` FOREIGN KEY (`sku_id`) REFERENCES `product_sku` (`id`);

ALTER TABLE `cart_item`
    ADD KEY `idx_cart_sku` (`sku_id`),
    ADD CONSTRAINT `fk_cart_sku` FOREIGN KEY (`sku_id`) REFERENCES `product_sku` (`id`);

-- ------------------------------------------------------------
-- 9. 补充 SPU 公共属性（演示数据；可按实际资料修改）
-- ------------------------------------------------------------
UPDATE `product` SET `attributes` = JSON_OBJECT(
    '品牌', 'Apple', '型号', 'iPhone 15', '保修', '全国联保') WHERE `id` = 1;
UPDATE `product` SET `attributes` = JSON_OBJECT(
    '品牌', 'Xiaomi', '型号', '小米14 Ultra', '保修', '全国联保') WHERE `id` = 2;
UPDATE `product` SET `attributes` = JSON_OBJECT(
    '品牌', 'Apple', '型号', 'MacBook Air M3', '保修', '全国联保') WHERE `id` = 3;
UPDATE `product` SET `attributes` = JSON_OBJECT(
    '品牌', 'Apple', '型号', 'iPad Air 5') WHERE `id` = 4;
UPDATE `product` SET `attributes` = JSON_OBJECT(
    '成色', '九成新', '类型', '山地自行车') WHERE `id` = 5;
UPDATE `product` SET `attributes` = JSON_OBJECT(
    '品牌', 'Apple', '型号', 'AirPods Pro 2', '成色', '在保') WHERE `id` = 6;

-- 默认 SKU 的规格属性补充（便于 feed 展示结构化规格）
UPDATE `product_sku` SET `attributes` = JSON_OBJECT('容量', '256GB', '颜色', '原色钛金属')
WHERE `sku_code` = 'P-1-STD';
UPDATE `product_sku` SET `attributes` = JSON_OBJECT('内存', '16GB', '存储', '512GB')
WHERE `sku_code` = 'P-2-STD';
UPDATE `product_sku` SET `attributes` = JSON_OBJECT('内存', '16GB', '存储', '512GB', '颜色', '午夜色')
WHERE `sku_code` = 'P-3-STD';
UPDATE `product_sku` SET `attributes` = JSON_OBJECT('存储', '64GB', '网络', 'WiFi')
WHERE `sku_code` = 'P-4-STD';
UPDATE `product_sku` SET `attributes` = JSON_OBJECT('尺寸', '均码')
WHERE `sku_code` = 'P-5-STD';
UPDATE `product_sku` SET `attributes` = JSON_OBJECT('版本', 'USB-C')
WHERE `sku_code` = 'P-6-STD';

-- ------------------------------------------------------------
-- 10. 可选演示段：把 iPhone 15 拆成 3 个 SKU（总量仍为 10）
--     仅在需要演示「一 SPU 多 SKU」时执行；无需演示可整段跳过
-- ------------------------------------------------------------
UPDATE `product_sku`
SET `spec_name` = '256GB 原色钛金属',
    `attributes` = JSON_OBJECT('容量', '256GB', '颜色', '原色钛金属'),
    `stock` = 4
WHERE `sku_code` = 'P-1-STD';

INSERT INTO `product_sku`
    (`product_id`, `sku_code`, `spec_name`, `attributes`,
     `price_cents`, `sale_price_cents`, `stock`, `status`, `published_at`)
VALUES
    (1, 'P-1-256G-BK', '256GB 黑色钛金属',
     JSON_OBJECT('容量', '256GB', '颜色', '黑色钛金属'),
     599900, NULL, 3, 'ONLINE', '2026-10-01 10:00:00'),
    (1, 'P-1-512G-TI', '512GB 原色钛金属',
     JSON_OBJECT('容量', '512GB', '颜色', '原色钛金属'),
     729900, NULL, 3, 'ONLINE', '2026-10-01 10:00:00');

-- 可选段回滚（如需撤销演示变体）：
-- DELETE FROM product_sku WHERE sku_code IN ('P-1-256G-BK','P-1-512G-TI');
-- UPDATE product_sku SET spec_name='标准版', attributes=JSON_OBJECT(), stock=10
--  WHERE sku_code='P-1-STD';

-- ------------------------------------------------------------
-- 11. 迁移校验（四条均须返回 0 / 空集）
-- ------------------------------------------------------------
-- 11.1 是否还有商品没有 SKU
SELECT COUNT(*) AS products_without_sku
FROM `product` p
LEFT JOIN `product_sku` s ON s.`product_id` = p.`id`
WHERE s.`id` IS NULL;

-- 11.2 是否存在负价 / 负库存
SELECT COUNT(*) AS illegal_sku
FROM `product_sku`
WHERE `price_cents` < 0 OR `stock` < 0;

-- 11.3 SPU 冗余库存是否等于 SKU 汇总
SELECT p.`id`, p.`stock` AS spu_stock, SUM(s.`stock`) AS sku_stock_sum
FROM `product` p
JOIN `product_sku` s ON s.`product_id` = p.`id`
GROUP BY p.`id`, p.`stock`
HAVING p.`stock` <> SUM(s.`stock`);

-- 11.4 订单 / 购物车是否存在未挂 SKU 的行
SELECT
    (SELECT COUNT(*) FROM `order_item` WHERE `sku_id` IS NULL) AS order_item_without_sku,
    (SELECT COUNT(*) FROM `cart_item`  WHERE `sku_id` IS NULL) AS cart_item_without_sku;

-- 11.5 默认 SKU 的价格是否与原商品一致（分）
SELECT COUNT(*) AS price_mismatch
FROM `product_sku` s
JOIN `product` p ON s.`product_id` = p.`id`
WHERE s.`sku_code` = CONCAT('P-', p.`id`, '-STD')
  AND s.`price_cents` <> CAST(ROUND(p.`price` * 100) AS SIGNED);

-- ============================================================
-- 回滚脚本（仅在需要整体撤销改造时执行，执行前务必备份）
-- ============================================================
-- ALTER TABLE `cart_item`  DROP FOREIGN KEY `fk_cart_sku`;
-- ALTER TABLE `cart_item`  DROP INDEX `idx_cart_sku`;
-- ALTER TABLE `cart_item`  DROP COLUMN `sku_id`;
-- ALTER TABLE `order_item` DROP FOREIGN KEY `fk_item_sku`;
-- ALTER TABLE `order_item` DROP INDEX `idx_item_sku`;
-- ALTER TABLE `order_item` DROP COLUMN `sku_attributes`;
-- ALTER TABLE `order_item` DROP COLUMN `sku_code`;
-- ALTER TABLE `order_item` DROP COLUMN `sku_id`;
-- DROP TABLE IF EXISTS `product_sku`;
-- ALTER TABLE `product` DROP COLUMN `attributes`;
