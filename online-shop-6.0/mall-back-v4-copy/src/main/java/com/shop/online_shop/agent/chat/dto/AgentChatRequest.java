package com.shop.online_shop.agent.chat.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/**
 * 商家智能体请求（协议 §6）：
 * { "session_id": "s-123", "question": "...", "context": { "product_id": "P-1002", "history": [...] } }
 *
 * 平台"测试连接"与第三方调用可能使用近似字段名（sessionId / message / input 等），
 * 这里用别名做兼容，未知字段直接忽略，避免因字段名差异返回 400。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentChatRequest {

    @JsonProperty("session_id")
    @JsonAlias({"sessionId", "chat_session_id", "conversation_id"})
    private String sessionId;

    @JsonAlias({"message", "query", "input", "text", "content"})
    private String question;

    @JsonAlias({"meta", "metadata"})
    private AgentChatContext context;
}
