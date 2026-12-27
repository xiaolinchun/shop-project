-- ============================================================
-- B-02 · 商家智能体对话消息表（阶段四 · 消息流与 /api/agent/chat，B 角色）
-- 归属：B2-交付/sql/
-- 目标库：online_shop_v4
-- 前置：已执行
--   * A-交付/sql/01-sku-model-migration.sql（SKU 模型）
--   * A-交付/sql/02-agent-product-views.sql（v_agent_sku_sellable 视图）
--   * B-交付/sql/01-agent-idempotency-table.sql（通用幂等缓存表）
--   * A2-交付/sql/03-agent-checkout-tables.sql（结算会话四表，含 agent_checkout_message）
-- 说明：
--   * 结算会话消息仍落 agent_checkout_message（A2 已建表）；本表只承载
--     POST /api/agent/chat 的商家智能体多轮对话消息，避免把平台对话 session_id 写入结算会话的外键；
--   * 字段语义与统一消息结构一致：id / seq / role / type / content / param / created_at；
--     额外 product_ids 保存 assistant 回答涉及的商品 id 列表（JSON 数组字符串）；
--   * seq 为同一 chat_session_id 内从 1 递增的序号，(chat_session_id, seq) 唯一；
--   * created_at / updated_at 存本地 Asia/Shanghai 时间；
--   * 本脚本可重复执行（IF NOT EXISTS）。
-- ============================================================
SET NAMES utf8mb4;
USE `online_shop_v4`;

CREATE TABLE IF NOT EXISTS `agent_chat_message` (
    `id`              varchar(64)  NOT NULL COMMENT '消息 id：cmsg_xxx',
    `chat_session_id` varchar(128) NOT NULL COMMENT '平台对话 session_id（协议 §6 session_id，如 s-123）',
    `seq`             int          NOT NULL COMMENT '对话内递增序号（从 1 开始）',
    `message_role`    varchar(16)  NOT NULL DEFAULT 'user' COMMENT '消息角色：user / assistant / system',
    `message_type`    varchar(16)  NOT NULL DEFAULT 'info' COMMENT '消息类型：info / warning / error / order_status',
    `content`         text         NOT NULL COMMENT '消息正文（用户问题原文 / 助手回答纯文本）',
    `product_ids`     varchar(512) DEFAULT NULL COMMENT 'assistant 回答涉及商品 id 的 JSON 数组字符串，如 ["P-6-STD"]；无则 NULL',
    `param_path`      varchar(255) DEFAULT NULL COMMENT '关联参数定位（JSONPath，预留，可空）',
    `created_at`      datetime     NOT NULL,
    `updated_at`      datetime     NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_chat_msg_session_seq` (`chat_session_id`, `seq`),
    KEY `idx_chat_msg_session` (`chat_session_id`),
    CONSTRAINT `chk_chat_msg_seq` CHECK (`seq` >= 1)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '商家智能体对话消息表（阶段四 · B）';

-- ------------------------------------------------------------
-- 建表校验
-- ------------------------------------------------------------
SELECT COUNT(*) AS agent_chat_message_table
FROM information_schema.tables
WHERE table_schema = 'online_shop_v4'
  AND table_name = 'agent_chat_message';

SELECT (`chat_session_id`) AS chat_session_id,
       COUNT(*)           AS message_count,
       MIN(`seq`)         AS min_seq,
       MAX(`seq`)         AS max_seq
FROM `agent_chat_message`
GROUP BY `chat_session_id`
ORDER BY MAX(`created_at`) DESC
LIMIT 10;

-- ------------------------------------------------------------
-- 回滚（仅在需要撤销阶段四消息持久化时执行）
-- ------------------------------------------------------------
-- DROP TABLE IF EXISTS `agent_chat_message`;
