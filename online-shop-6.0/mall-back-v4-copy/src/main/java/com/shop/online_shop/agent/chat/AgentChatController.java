package com.shop.online_shop.agent.chat;

import com.shop.online_shop.agent.chat.dto.AgentChatRequest;
import com.shop.online_shop.agent.chat.dto.AgentChatResponse;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 阶段四 · 商家智能体接口（B）：POST /api/agent/chat。
 *
 * 鉴权（Bearer Key）、版本头（API-Version）、幂等（POST 必带 Idempotency-Key）
 * 由 B 的 AgentWebConfig + 中间件统一处理（/api/agent/** 已预注册）。
 */
@RestController
@RequestMapping("/api/agent")
public class AgentChatController {

    @Resource
    private AgentChatService chatService;

    @PostMapping("/chat")
    public AgentChatResponse chat(@RequestBody(required = false) AgentChatRequest request) {
        return chatService.chat(request);
    }
}
