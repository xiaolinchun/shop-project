-- ============================================================
-- A-03 · Agent 商品数据视图（阶段一 feed / 阶段二 购物车共用）
-- 目标库：online_shop_v4
-- 前置：已执行 01-sku-model-migration.sql
-- 说明：
--   * id / sku 统一为 sku_code（变体级全局唯一）
--   * price 一律为「分」
--   * 视图列 `stock` 直接就是协议要的「当前库存」= 可卖量（账面 − 预占）
--     若要看账面库存，用内部列 `book_stock`，不要下发给平台
--   * 视图只读
-- ============================================================
SET NAMES utf8mb4;
USE `online_shop_v4`;

-- ------------------------------------------------------------
-- 1. SKU 全量视图
-- ------------------------------------------------------------
CREATE OR REPLACE VIEW `v_agent_sku_feed` AS
SELECT
    s.`sku_code`                                            AS `id`,
    s.`sku_code`                                            AS `sku`,
    s.`product_id`                                          AS `product_id`,
    CONCAT(p.`name`,
           CASE WHEN s.`spec_name` = '标准版' THEN ''
                ELSE CONCAT(' ', s.`spec_name`) END)          AS `name`,
    s.`price_cents`                                         AS `price_cents`,
    s.`sale_price_cents`                                    AS `sale_price_cents`,
    CASE
        WHEN s.`sale_price_cents` IS NOT NULL
         AND s.`sale_start_at` IS NOT NULL
         AND s.`sale_end_at` IS NOT NULL
         AND NOW() >= s.`sale_start_at`
         AND NOW() <= s.`sale_end_at`
        THEN s.`sale_price_cents`
        ELSE s.`price_cents`
    END                                                     AS `current_price_cents`,
    s.`stock`                                               AS `book_stock`,
    GREATEST(s.`stock` - COALESCE(r.`reserved`, 0), 0)       AS `stock`,
    CASE
        WHEN c.`id` IS NULL THEN NULL
        WHEN pc.`id` IS NULL THEN c.`category_name`
        ELSE CONCAT(pc.`category_name`, ' / ', c.`category_name`)
    END                                                     AS `category`,
    p.`category_id`                                         AS `category_id`,
    p.`description`                                         AS `description`,
    COALESCE(s.`image_urls`, CAST(p.`image_urls` AS JSON))  AS `images`,
    JSON_MERGE_PATCH(
        COALESCE(p.`attributes`, JSON_OBJECT()),
        COALESCE(s.`attributes`, JSON_OBJECT())
    )                                                       AS `attributes`,
    COALESCE(s.`published_at`, s.`created_at`)              AS `created_at`,
    s.`updated_at`                                          AS `updated_at`,
    s.`published_at`                                        AS `published_at`,
    p.`status`                                              AS `spu_status`,
    s.`status`                                              AS `sku_status`
FROM `product_sku` s
JOIN `product` p          ON p.`id` = s.`product_id`
LEFT JOIN `category` c    ON c.`id` = p.`category_id`
LEFT JOIN `category` pc   ON pc.`id` = c.`parent_id`
LEFT JOIN (
    -- 预占量：已支付且未成交订单（PAID / CONFIRMED / STOCKED / SHIPPING）
    SELECT oi.`sku_id` AS `sku_id`, SUM(oi.`quantity`) AS `reserved`
    FROM `order_item` oi
    JOIN `orders` o ON o.`id` = oi.`order_id`
    WHERE o.`status` IN ('PAID', 'CONFIRMED', 'STOCKED', 'SHIPPING')
    GROUP BY oi.`sku_id`
) r ON r.`sku_id` = s.`id`;

-- ------------------------------------------------------------
-- 2. 可售 SKU 视图：feed / 购物车只允许引用这里的行
-- ------------------------------------------------------------
CREATE OR REPLACE VIEW `v_agent_sku_sellable` AS
SELECT *
FROM `v_agent_sku_feed`
WHERE `spu_status` = 'ONLINE'
  AND `sku_status` = 'ONLINE';

-- ------------------------------------------------------------
-- 3. 校验与自查
-- ------------------------------------------------------------
-- 3.1 在线可售 SKU 数
SELECT COUNT(*) AS sellable_sku_count FROM `v_agent_sku_sellable`;

-- 3.2 feed 样例（阶段一联调用；只输出协议字段）
SELECT `id`, `sku`, `name`, `current_price_cents` AS `price`,
       `stock`, `category`, `description`, `images`, `attributes`,
       `created_at`, `updated_at`
FROM `v_agent_sku_sellable`
ORDER BY `published_at` DESC, `id`
LIMIT 20;

-- 3.3 完整性：不应存在空编码 / 空价格 / 负库存
SELECT COUNT(*) AS bad_rows
FROM `v_agent_sku_feed`
WHERE `id` IS NULL
   OR `price_cents` IS NULL
   OR `stock` < 0
   OR `current_price_cents` < 0;

-- 3.4 默认 SKU 的账面库存与商品表对账（多 SKU 商品只看默认 SKU，属预期）
SELECT `product_id`, `sku`, `book_stock`, `stock`
FROM `v_agent_sku_feed`
WHERE `sku` = CONCAT('P-', `product_id`, '-STD')
ORDER BY `product_id`;

-- ------------------------------------------------------------
-- 4. 视图变更时回滚
-- ------------------------------------------------------------
-- DROP VIEW IF EXISTS `v_agent_sku_sellable`;
-- DROP VIEW IF EXISTS `v_agent_sku_feed`;
