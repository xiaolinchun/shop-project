package com.shop.online_shop.agent;

import com.shop.online_shop.agent.middleware.AgentConstants;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * ACP 发现文档（A-交付/02-ACP字段对照表.md 第 2 节）：
 * 平台据此了解本商城的能力与入口。
 *
 * 阶段一 capabilities 声明 product_feed；阶段二（C 交付）追加 carts；
 * checkout 未实现前不得写入（协议核对结论）。
 * 该端点为公开发现文档，不走鉴权中间件（AgentWebConfig 已排除）。
 */
@RestController
public class AgentWellKnownController {

    @Value("${app.agent.merchant-name:第13组·在线商城}")
    private String merchantName;

    @Value("${app.agent.public-base-url:http://localhost:8080}")
    private String publicBaseUrl;

    @GetMapping("/.well-known/acp.json")
    public Map<String, Object> discovery() {
        String base = publicBaseUrl.endsWith("/")
                ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1)
                : publicBaseUrl;
        return Map.of(
                "name", merchantName,
                "protocol", Map.of(
                        "name", "acp",
                        "supported_versions", List.of(AgentConstants.SUPPORTED_API_VERSION)),
                "transports", List.of("rest"),
                "capabilities", Map.of("services", List.of("product_feed", "carts", "checkout")),
                "endpoints", Map.of(
                        "product_feed", base + "/api/agent/feed",
                        "carts", base + "/carts",
                        "checkout_sessions", base + "/checkout_sessions"));
    }
}
