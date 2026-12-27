package com.shop.online_shop.agent.chat.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 商家智能体响应（协议 §6）：
 * { "answer": "...", "products": ["P-1002"] }
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AgentChatResponse {

    private String answer;

    /** 回答涉及商品列表（可选语义，始终输出数组） */
    private List<String> products;
}
