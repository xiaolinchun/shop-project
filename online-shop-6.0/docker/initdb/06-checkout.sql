-- ============================================================
-- A-06 · Agent 结算会话表（阶段三 · 结算会话底座，A 角色）
-- 归属：A2-交付/sql/（阶段三交付物，前置脚本沿用 A-交付 / B-交付 / C-交付）
-- 目标库：online_shop_v4
-- 前置：已执行
--   * A-交付/sql/01-sku-model-migration.sql（SKU 模型）
--   * A-交付/sql/02-agent-product-views.sql（v_agent_sku_sellable 视图）
--   * B-交付/sql/01-agent-idempotency-table.sql（通用幂等缓存表）
--   * C-交付/sql/01-agent-cart-tables.sql（agent_cart 购物车表，cart_id 逻辑关联）
-- 说明：
--   * 与 Web 端 orders / order_item 相互独立，不改造 Web 表；
--   * 金额单位一律整数「分」（bigint）；
--   * 状态枚举对齐 ACP 协议第 5 节：in_progress / completed / canceled；
--     expired 为内部过期终态（惰性判定，不对外返回，过期会话 GET 返回 404 SESSION_NOT_FOUND）；
--   * line_items 在创建/更新时生成快照（名称、单价、数量、行小计），GET 不重新计算价格；
--   * 创建会话不校验、不扣减、不预占库存；complete 时按补充澄清直扣 product.stock（不用 reserved_stock）；
--   * 本脚本可重复执行（IF NOT EXISTS）。
-- ============================================================
SET NAMES utf8mb4;
USE `online_shop_v4`;

-- ------------------------------------------------------------
-- 1. 结算会话主表
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_checkout_session` (
    `id`                  varchar(64)  NOT NULL COMMENT '对外 id：cs_xxx（不暴露自增 id）',
    `status`              varchar(16)  NOT NULL DEFAULT 'in_progress' COMMENT 'ACP 状态：in_progress / completed / canceled；expired 为内部过期终态',
    `currency`            varchar(8)   NOT NULL DEFAULT 'CNY' COMMENT '固定 CNY',
    `buyer_id`            varchar(128) DEFAULT NULL COMMENT '买家标识快照（协议 buyer.id）',
    `buyer_name`          varchar(128) DEFAULT NULL COMMENT '买家姓名快照（协议 buyer.name）',
    `buyer_email`         varchar(255) DEFAULT NULL COMMENT '买家邮箱快照（请求 buyer.email；未提供时继承关联购物车 buyer_email）',
    `buyer_phone`         varchar(64)  DEFAULT NULL COMMENT '买家手机号快照（请求 buyer.phone；Wiki 补充澄清的身份锚点）',
    `cart_id`             varchar(64)  DEFAULT NULL COMMENT '来源购物车 agent_cart.id（逻辑关联，可空）',
    `idempotency_key`     varchar(255) DEFAULT NULL COMMENT '创建会话时使用的 Idempotency-Key（中间件缓存 24h 失效后的业务层兜底幂等 + 审计追溯）',
    `request_hash`        char(32)     DEFAULT NULL COMMENT '创建请求指纹 MD5（method+URI+query+body，与中间件同算法，用于同键异体判定 409）',
    `subtotal_cents`      bigint       NOT NULL DEFAULT 0 COMMENT '商品小计（分）= Σ line_total_cents',
    `total_cents`         bigint       NOT NULL DEFAULT 0 COMMENT '应付合计（分）；无运费/税/折扣，当前 = subtotal_cents（C 建单读取）',
    `expires_at`          datetime     NOT NULL COMMENT '过期时间 = created_at + TTL（默认 60 分钟，app.agent.checkout-session-ttl-minutes）',
    `callback_url`        varchar(512) DEFAULT NULL COMMENT '平台回调地址（创建请求 callback_url 扩展字段，可空；C webhook 推送目标）',
    `callback_status`     varchar(16)  NOT NULL DEFAULT 'NONE' COMMENT '回调状态：NONE / PENDING / SUCCESS / FAILED（A 只写 NONE，C 推送时更新）',
    `callback_attempts`   int          NOT NULL DEFAULT 0 COMMENT '回调累计尝试次数（C 重试时递增）',
    `last_callback_at`    datetime     DEFAULT NULL COMMENT '最近一次回调时间（C 回填）',
    `last_callback_error` varchar(512) DEFAULT NULL COMMENT '最近一次回调失败原因（C 回填）',
    `order_id`            int          DEFAULT NULL COMMENT 'complete 生成的 Web 订单 orders.id（C 回填）',
    `order_no`            varchar(32)  DEFAULT NULL COMMENT 'Web 订单号快照，如 20261119-0001（C 回填）',
    `order_permalink_url` varchar(512) DEFAULT NULL COMMENT '买家回 Web 查看订单的地址（C 回填，如 {base}/buyer/orders）',
    `completed_at`        datetime     DEFAULT NULL COMMENT '完成时间（C complete 回填）',
    `canceled_at`         datetime     DEFAULT NULL COMMENT '取消时间（B cancel 回填）',
    `created_at`          datetime     NOT NULL,
    `updated_at`          datetime     NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_checkout_session_idem` (`idempotency_key`),
    KEY `idx_checkout_session_status_expires` (`status`, `expires_at`),
    KEY `idx_checkout_session_cart` (`cart_id`),
    KEY `idx_checkout_session_order` (`order_no`),
    CONSTRAINT `chk_checkout_session_amount` CHECK (`subtotal_cents` >= 0 AND `total_cents` >= 0)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 结算会话主表（阶段三）';

-- ------------------------------------------------------------
-- 2. 结算会话行快照表
--    快照 = 创建/更新时点的 SKU 名称与单价（分），GET 不重算价格；
--    同一会话内同一 SKU 唯一（line_items[].id 即 sku_code）。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_checkout_session_item` (
    `id`               varchar(64)  NOT NULL COMMENT '内部行主键：csi_xxx（不下发；响应行的 id 是 sku_code）',
    `session_id`       varchar(64)  NOT NULL,
    `sku_code`         varchar(64)  NOT NULL COMMENT '变体级 SKU 编码（= feed 的 id = 协议 line_items[].id）',
    `sku_name`         varchar(255) NOT NULL COMMENT '商品名快照（创建/更新时点）',
    `unit_price_cents` bigint       NOT NULL COMMENT '成交单价快照（分）；当前适用价，创建后冻结',
    `quantity`         int          NOT NULL COMMENT '数量 1~999',
    `line_total_cents` bigint       NOT NULL COMMENT '行小计（分）= unit_price_cents × quantity',
    `sort_no`          int          NOT NULL DEFAULT 0 COMMENT '展示顺序（= 请求 line_items 下标）',
    `created_at`       datetime     NOT NULL,
    `updated_at`       datetime     NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_checkout_item_session_sku` (`session_id`, `sku_code`),
    KEY `idx_checkout_item_session` (`session_id`),
    CONSTRAINT `fk_checkout_item_session`
        FOREIGN KEY (`session_id`) REFERENCES `agent_checkout_session` (`id`) ON DELETE CASCADE,
    CONSTRAINT `chk_checkout_item_qty` CHECK (`quantity` BETWEEN 1 AND 999),
    CONSTRAINT `chk_checkout_item_amount`
        CHECK (`unit_price_cents` >= 0 AND `line_total_cents` >= 0)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 结算会话行快照表（阶段三）';

-- ------------------------------------------------------------
-- 3. 会话消息表（协议 messages[]；B 阶段 3 消息流 / 阶段 4 对话持久化）
--    seq 为会话内从 1 递增的序号，(session_id, seq) 唯一；
--    created_at 存本地 Asia/Shanghai 时间，输出转 ISO 8601 UTC。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_checkout_message` (
    `id`           varchar(64)  NOT NULL COMMENT '消息 id：msg_xxx',
    `session_id`   varchar(64)  NOT NULL,
    `seq`          int          NOT NULL COMMENT '会话内递增序号（从 1 开始）',
    `message_role` varchar(16)  NOT NULL DEFAULT 'system' COMMENT '消息角色：user / assistant / system',
    `message_type` varchar(16)  NOT NULL DEFAULT 'info' COMMENT '消息类型：info / warning / error',
    `content`      text         NOT NULL COMMENT '消息正文（纯文本）',
    `param_path`   varchar(255) DEFAULT NULL COMMENT '关联参数定位（JSONPath，如 $.line_items[0]）',
    `created_at`   datetime     NOT NULL,
    `updated_at`   datetime     NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_checkout_msg_session_seq` (`session_id`, `seq`),
    KEY `idx_checkout_msg_session` (`session_id`),
    CONSTRAINT `fk_checkout_msg_session`
        FOREIGN KEY (`session_id`) REFERENCES `agent_checkout_session` (`id`) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 结算会话消息表（阶段三/四）';

-- ------------------------------------------------------------
-- 4. 会话回调日志表（C 的 webhook 幂等与重试；A 只建表与实体，不写入）
--    每次回调事件一行：payload 留存事件快照，重试时原样重发；
--    status + next_retry_at 供定时任务扫描重试。
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_checkout_callback_log` (
    `id`            varchar(64)  NOT NULL COMMENT '回调记录 id：cb_xxx',
    `session_id`    varchar(64)  NOT NULL,
    `event_type`    varchar(64)  NOT NULL COMMENT '事件类型：session.created / session.updated / session.completed / session.canceled / order.status_changed',
    `target_url`    varchar(512) DEFAULT NULL COMMENT '实际推送地址',
    `payload`       text         NOT NULL COMMENT '回调请求体（JSON 快照，重试原样重发）',
    `status`        varchar(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / SUCCESS / FAILED',
    `attempts`      int          NOT NULL DEFAULT 0 COMMENT '已尝试次数',
    `max_attempts`  int          NOT NULL DEFAULT 5 COMMENT '最大尝试次数',
    `next_retry_at` datetime     DEFAULT NULL COMMENT '下次重试时间（指数退避）',
    `last_error`    varchar(512) DEFAULT NULL COMMENT '最近一次失败原因',
    `created_at`    datetime     NOT NULL,
    `updated_at`    datetime     NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_checkout_cb_session` (`session_id`),
    KEY `idx_checkout_cb_retry` (`status`, `next_retry_at`),
    CONSTRAINT `fk_checkout_cb_session`
        FOREIGN KEY (`session_id`) REFERENCES `agent_checkout_session` (`id`) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 结算会话回调日志表（阶段 4 · C）';

-- ------------------------------------------------------------
-- 5. 建表校验
-- ------------------------------------------------------------
-- 5.1 表已存在（应为 4）
SELECT COUNT(*) AS agent_checkout_tables
FROM information_schema.tables
WHERE table_schema = 'online_shop_v4'
  AND table_name IN ('agent_checkout_session',
                     'agent_checkout_session_item',
                     'agent_checkout_message',
                     'agent_checkout_callback_log');

-- 5.2 当前结算会话数量 / 行数量（初始应为 0）
SELECT (SELECT COUNT(*) FROM `agent_checkout_session`)      AS checkout_session_count,
       (SELECT COUNT(*) FROM `agent_checkout_session_item`) AS checkout_item_count;

-- 5.3 已过期但仍为 in_progress 的会话（巡检用；读取时按 404 SESSION_NOT_FOUND 处理，不要求物理删除）
SELECT `id`, `expires_at`, `status`
FROM `agent_checkout_session`
WHERE `status` = 'in_progress' AND `expires_at` < NOW();

-- 5.4 金额一致性巡检（应为空）：行小计合计 <> 会话 subtotal_cents
SELECT s.`id`, s.`subtotal_cents`, COALESCE(SUM(i.`line_total_cents`), 0) AS item_sum
FROM `agent_checkout_session` s
LEFT JOIN `agent_checkout_session_item` i ON i.`session_id` = s.`id`
GROUP BY s.`id`, s.`subtotal_cents`
HAVING s.`subtotal_cents` <> COALESCE(SUM(i.`line_total_cents`), 0);

-- ------------------------------------------------------------
-- 6. 回滚（仅在需要撤销阶段三时执行；按依赖倒序）
-- ------------------------------------------------------------
-- DROP TABLE IF EXISTS `agent_checkout_callback_log`;
-- DROP TABLE IF EXISTS `agent_checkout_message`;
-- DROP TABLE IF EXISTS `agent_checkout_session_item`;
-- DROP TABLE IF EXISTS `agent_checkout_session`;
