package com.shop.online_shop.agent.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.online_shop.agent.AgentApiException;
import com.shop.online_shop.agent.AgentErrorCode;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 商家智能体大模型客户端 · DeepSeek（国产大模型，OpenAI 兼容 chat/completions 协议）。
 *
 * 配置（application.yml · app.agent.chat.*）：
 *   base-url    默认 https://api.deepseek.com
 *   api-key     通过环境变量 DEEPSEEK_API_KEY 注入，禁止写入仓库
 *   model       默认 deepseek-chat
 *   timeout-ms  读取超时，默认 10000（wiki 建议接口总耗时 ≤ 10s）
 */
@Slf4j
@Component
public class DeepSeekChatModelClient implements AgentChatModelClient {

    @Resource
    private ObjectMapper objectMapper;

    @Value("${app.agent.chat.base-url:https://api.deepseek.com}")
    private String baseUrl;

    @Value("${app.agent.chat.api-key:}")
    private String apiKey;

    @Value("${app.agent.chat.model:deepseek-chat}")
    private String model;

    @Value("${app.agent.chat.timeout-ms:10000}")
    private int timeoutMs;

    private RestClient restClient;

    @PostConstruct
    public void init() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.min(3000, Math.max(1000, timeoutMs)));
        factory.setReadTimeout(Math.max(1000, timeoutMs));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public String complete(List<AgentChatModelMessage> messages) {
        if (!StringUtils.hasText(apiKey)) {
            throw new AgentApiException(AgentErrorCode.INTERNAL_ERROR,
                    "商家智能体未配置大模型 API Key（请注入环境变量 DEEPSEEK_API_KEY）", null);
        }
        List<Map<String, String>> wireMessages = new ArrayList<>(messages.size());
        for (AgentChatModelMessage message : messages) {
            Map<String, String> item = new LinkedHashMap<>();
            item.put("role", message.role());
            item.put("content", message.content());
            wireMessages.add(item);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", wireMessages);
        body.put("stream", false);
        body.put("temperature", 0.3);

        try {
            String raw = restClient.post()
                    .uri(endpoint())
                    .header("Authorization", "Bearer " + apiKey.trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(raw == null ? "{}" : raw);
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            if (!StringUtils.hasText(content)) {
                log.warn("[agent-chat] DeepSeek 返回空内容");
                throw new AgentApiException(AgentErrorCode.INTERNAL_ERROR, "商家智能体未返回有效回答", null);
            }
            return content.trim();
        } catch (AgentApiException e) {
            throw e;
        } catch (Exception e) {
            log.error("[agent-chat] 调用 DeepSeek 失败：{}", e.getMessage());
            throw new AgentApiException(AgentErrorCode.INTERNAL_ERROR, "商家智能体调用大模型失败", null);
        }
    }

    private String endpoint() {
        String base = baseUrl == null ? "https://api.deepseek.com" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.endsWith("/chat/completions") ? base : base + "/chat/completions";
    }
}
