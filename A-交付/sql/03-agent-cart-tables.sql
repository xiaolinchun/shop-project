-- ============================================================
-- A-06 · ACP 购物车 / 幂等记录表（阶段二）
-- 目标库：online_shop_v4
-- 说明：只新增表，不改动 Web 商城既有表
-- ============================================================
SET NAMES utf8mb4;
USE `online_shop_v4`;

-- ------------------------------------------------------------
-- 1. ACP 购物车（匿名，按 cart_id 访问）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_cart` (
    `id`          varchar(32)  NOT NULL COMMENT '对外购物车 ID，cart_xxx',
    `buyer_email` varchar(255) NULL COMMENT '买家邮箱（可选）',
    `currency`    varchar(8)   NOT NULL DEFAULT 'CNY' COMMENT 'ISO 4217',
    `status`      varchar(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / CANCELED',
    `created_at`  datetime     NOT NULL,
    `updated_at`  datetime     NOT NULL,
    `expires_at`  datetime     NOT NULL COMMENT '过期后 GET 返回 404',
    PRIMARY KEY (`id`),
    KEY `idx_agent_cart_expire` (`status`, `expires_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'ACP 购物车';

-- ------------------------------------------------------------
-- 2. ACP 购物车行（存 SKU 与加入时快照）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_cart_item` (
    `id`          bigint       NOT NULL AUTO_INCREMENT,
    `cart_id`     varchar(32)  NOT NULL,
    `sku_code`    varchar(64)  NOT NULL COMMENT 'product_sku.sku_code',
    `sku_name`    varchar(255) NULL COMMENT '加入时商品名快照',
    `unit_amount` int          NOT NULL DEFAULT 0 COMMENT '加入时估算单价（分）',
    `quantity`    int          NOT NULL,
    `created_at`  datetime     NOT NULL,
    `updated_at`  datetime     NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_agent_cart_item_cart` (`cart_id`),
    CONSTRAINT `fk_agent_cart_item_cart` FOREIGN KEY (`cart_id`)
        REFERENCES `agent_cart` (`id`) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'ACP 购物车行';

-- ------------------------------------------------------------
-- 3. 幂等记录（所有 ACP POST 复用）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_idempotency` (
    `id`            bigint       NOT NULL AUTO_INCREMENT,
    `idem_key`      varchar(255) NOT NULL COMMENT 'Idempotency-Key，UUID v4',
    `endpoint`      varchar(191) NOT NULL COMMENT '方法 + 路径（含资源 id）',
    `request_hash`  char(64)     NOT NULL COMMENT '请求体 SHA-256',
    `response_code` int          NULL COMMENT '首次成功响应码',
    `response_body` longtext     NULL COMMENT '首次成功响应 JSON',
    `status`        varchar(16)  NOT NULL COMMENT 'PROCESSING / DONE',
    `created_at`    datetime     NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_agent_idem` (`idem_key`, `endpoint`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'ACP 幂等记录';

-- ------------------------------------------------------------
-- 4. 校验
-- ------------------------------------------------------------
SELECT COUNT(*) AS cart_table_exists FROM information_schema.tables
WHERE table_schema = 'online_shop_v4' AND table_name = 'agent_cart';
SELECT COUNT(*) AS cart_item_table_exists FROM information_schema.tables
WHERE table_schema = 'online_shop_v4' AND table_name = 'agent_cart_item';
SELECT COUNT(*) AS idempotency_table_exists FROM information_schema.tables
WHERE table_schema = 'online_shop_v4' AND table_name = 'agent_idempotency';
