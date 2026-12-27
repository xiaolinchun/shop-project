-- ============================================================
-- C-01 · Agent 购物车表（阶段二 · 购物车 4 接口）
-- 目标库：online_shop_v4
-- 前置：已执行 A-交付/sql/01-sku-model-migration.sql、02-agent-product-views.sql
-- 说明：
--   * 与 Web 端 cart_item（按买家账号 + product_id 归属）相互独立，不改造 Web 表；
--   * Cart 只是「结算前的购物篮」：不扣库存、不预占、不触发支付、无状态机；
--   * 金额单位一律整数「分」；
--   * 本脚本可重复执行（IF NOT EXISTS）。
-- ============================================================
SET NAMES utf8mb4;
USE `online_shop_v4`;

-- ------------------------------------------------------------
-- 1. 购物车主表
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_cart` (
    `id`          varchar(64)  NOT NULL COMMENT '对外 id：cart_xxx（不暴露自增 id）',
    `buyer_email` varchar(255) DEFAULT NULL COMMENT '买家邮箱（可选，原样保存，不做登录）',
    `currency`    varchar(8)   NOT NULL DEFAULT 'CNY' COMMENT '固定 CNY',
    `status`      varchar(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / CANCELED',
    `expires_at`  datetime     NOT NULL COMMENT '创建时间 + TTL（默认 7 天）',
    `created_at`  datetime     NOT NULL,
    `updated_at`  datetime     NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_agent_cart_expires` (`expires_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 购物车主表（阶段二）';

-- ------------------------------------------------------------
-- 2. 购物车行表
--    sku_name / unit_price_cents 是写入时点的快照：
--    查询时若 SKU 仍可售，用 v_agent_sku_sellable 实时适用价重新估算；
--    若 SKU 已下架/删除，保留快照照常返回该行（不静默删除）。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_cart_item` (
    `id`               varchar(64)  NOT NULL COMMENT '行 id：li_xxx',
    `cart_id`          varchar(64)  NOT NULL,
    `sku_code`         varchar(64)  NOT NULL COMMENT '变体级 SKU 编码（= feed 的 id）',
    `sku_name`         varchar(255) NOT NULL COMMENT '商品名快照',
    `unit_price_cents` int          NOT NULL COMMENT '估算单价快照（分）',
    `quantity`         int          NOT NULL COMMENT '数量 1~999',
    `sort_no`          int          NOT NULL DEFAULT 0 COMMENT '展示顺序',
    `created_at`       datetime     NOT NULL,
    `updated_at`       datetime     NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_agent_cart_item_cart` (`cart_id`),
    KEY `idx_agent_cart_item_sku` (`sku_code`),
    CONSTRAINT `fk_agent_cart_item_cart`
        FOREIGN KEY (`cart_id`) REFERENCES `agent_cart` (`id`) ON DELETE CASCADE,
    CONSTRAINT `chk_agent_cart_item_qty` CHECK (`quantity` BETWEEN 1 AND 999),
    CONSTRAINT `chk_agent_cart_item_price` CHECK (`unit_price_cents` >= 0)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 购物车行表（阶段二）';

-- ------------------------------------------------------------
-- 3. 建表校验
-- ------------------------------------------------------------
-- 3.1 表已存在
SELECT COUNT(*) AS agent_cart_tables
FROM information_schema.tables
WHERE table_schema = 'online_shop_v4'
  AND table_name IN ('agent_cart', 'agent_cart_item');

-- 3.2 当前购物车数量 / 行数量（初始应为 0）
SELECT (SELECT COUNT(*) FROM `agent_cart`)      AS cart_count,
       (SELECT COUNT(*) FROM `agent_cart_item`) AS cart_item_count;

-- 3.3 过期但未取消的购物车（巡检用；GET 时按 404 处理，不要求物理删除）
SELECT `id`, `expires_at`, `status`
FROM `agent_cart`
WHERE `status` = 'ACTIVE' AND `expires_at` < NOW();

-- ------------------------------------------------------------
-- 4. 回滚（仅在需要撤销阶段二时执行）
-- ------------------------------------------------------------
-- DROP TABLE IF EXISTS `agent_cart_item`;
-- DROP TABLE IF EXISTS `agent_cart`;
