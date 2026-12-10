package com.shop.online_shop.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 幂等缓存记录（A-交付/02-ACP字段对照表.md 第 6 节）：
 * 首个响应按 (idem_key, endpoint) 落库，保留 ≥ 24h，重放时原样返回。
 */
@Data
@TableName("agent_idempotency")
public class AgentIdempotency {

    /** 客户端生成的 UUID v4 */
    @TableId(type = IdType.INPUT)
    private String idemKey;

    /** endpoint 标识：method + URI，如 "POST /carts" */
    private String endpoint;

    /** 请求指纹（method+URI+query+body 的 MD5） */
    private String requestHash;

    /** 首次响应的 HTTP 状态码 */
    private Integer responseCode;

    /** 首次响应体（JSON 字符串） */
    private String responseBody;

    private LocalDateTime createdAt;
}
