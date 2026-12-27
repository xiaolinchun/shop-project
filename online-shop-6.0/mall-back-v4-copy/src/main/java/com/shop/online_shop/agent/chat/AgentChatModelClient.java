package com.shop.online_shop.agent.chat;

import java.util.List;

/**
 * 商家智能体大模型客户端抽象（生产实现为 DeepSeekChatModelClient）。
 */
public interface AgentChatModelClient {

    /** 返回模型生成的纯文本回答；失败抛 AgentApiException。 */
    String complete(List<AgentChatModelMessage> messages);
}
