package com.shop.online_shop.agent.chat.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/**
 * 平台传入的历史对话元素：{ "role": "user", "content": "..." }。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentChatHistoryMessage {

    private String role;

    @JsonAlias({"text", "message"})
    private String content;
}
