package com.shop.online_shop.agent.middleware;

/**
 * Agent 接入公共常量（header 名 / request attribute 名）。
 */
public final class AgentConstants {

    private AgentConstants() {
    }

    /** 平台 API Key 请求头：Authorization: Bearer <key> */
    public static final String HEADER_AUTHORIZATION = "Authorization";
    /** 协议版本请求头 */
    public static final String HEADER_API_VERSION = "API-Version";
    /** 幂等键请求头（所有 POST 必带） */
    public static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";
    /** 幂等重放响应头 */
    public static final String HEADER_IDEMPOTENT_REPLAYED = "Idempotent-Replayed";

    /** 课程统一协议版本（A-交付/02-ACP字段对照表.md） */
    public static final String SUPPORTED_API_VERSION = "2026-11-19";

    /** request attribute：本次幂等键（interceptor 校验通过后写入，advice 读取后落库） */
    public static final String ATTR_IDEM_KEY = "agentIdemKey";
    /** request attribute：幂等 endpoint 标识（method + URI） */
    public static final String ATTR_IDEM_ENDPOINT = "agentIdemEndpoint";
    /** request attribute：幂等请求指纹（method + URI + query + body 的 MD5） */
    public static final String ATTR_IDEM_HASH = "agentIdemHash";
}
