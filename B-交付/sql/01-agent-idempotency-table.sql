-- ============================================================
-- B-01 · Agent 幂等缓存表（阶段一交付 · B）
-- 目标库：online_shop_v4
-- 依据：A-交付/02-ACP字段对照表.md 第 6 节
--   * 所有 POST 必带 Idempotency-Key（UUID v4，≤255 字符）
--   * 重复请求返回首次缓存响应，并加响应头 Idempotent-Replayed: true
--   * 缓存保留 ≥ 24h（清理任务 AgentIdempotencyCleanupTask 自动删过期记录）
--   * 阶段一 feed 为 GET 无需幂等；本表自阶段二 POST /carts 起开始写入
-- ============================================================
SET NAMES utf8mb4;
USE `online_shop_v4`;

CREATE TABLE IF NOT EXISTS `agent_idempotency` (
    `idem_key`      VARCHAR(255) NOT NULL                COMMENT '客户端幂等键（UUID v4）',
    `endpoint`      VARCHAR(255) NOT NULL                COMMENT 'endpoint 标识：method + URI，如 POST /carts',
    `request_hash`  CHAR(32)     NOT NULL                COMMENT '请求指纹（method+URI+query+body 的 MD5）',
    `response_code` INT          NOT NULL                COMMENT '首次响应的 HTTP 状态码',
    `response_body` MEDIUMTEXT   NULL                    COMMENT '首次响应体（JSON）',
    `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '落库时间（清理任务以此为基准删 24h 前记录）',
    PRIMARY KEY (`idem_key`, `endpoint`),
    KEY `idx_agent_idem_created` (`created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_general_ci
  COMMENT = 'Agent 接口幂等缓存（B 交付）';

-- 自查：表存在且为空（阶段一尚未有 POST 写入，属预期）
SELECT COUNT(*) AS idem_rows FROM `agent_idempotency`;

-- 回滚
-- DROP TABLE IF EXISTS `agent_idempotency`;
