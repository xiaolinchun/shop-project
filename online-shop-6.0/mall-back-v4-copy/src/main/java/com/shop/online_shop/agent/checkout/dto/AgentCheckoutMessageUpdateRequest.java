package com.shop.online_shop.agent.checkout.dto;

import lombok.Data;

/**
 * 会话消息更新请求（B · 消息流扩展接口）：按需更新 content / type / param。
 */
@Data
public class AgentCheckoutMessageUpdateRequest {

    private String content;

    private String type;

    private String param;
}
