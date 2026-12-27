package com.shop.online_shop.agent.checkout.dto;

import lombok.Data;

/**
 * 会话消息追加请求（B · 消息流扩展接口）。
 * { "role": "user" | "assistant" | "system", "type": "info" | "warning" | "error", "content": "...", "param": "$.line_items[0]" }
 */
@Data
public class AgentCheckoutMessageRequest {

    private String role;

    /** 缺省按 info 处理 */
    private String type;

    private String content;

    private String param;
}
