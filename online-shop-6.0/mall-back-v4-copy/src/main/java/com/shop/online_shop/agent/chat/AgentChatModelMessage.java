package com.shop.online_shop.agent.chat;

/**
 * 发送给大模型的消息（role + content）。
 */
public record AgentChatModelMessage(String role, String content) {
}
