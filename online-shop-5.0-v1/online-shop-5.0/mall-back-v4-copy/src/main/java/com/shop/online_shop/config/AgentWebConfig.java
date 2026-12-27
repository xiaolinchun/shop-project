package com.shop.online_shop.config;

import com.shop.online_shop.agent.middleware.AgentAuthInterceptor;
import com.shop.online_shop.agent.middleware.AgentIdempotencyInterceptor;
import com.shop.online_shop.agent.middleware.AgentRequestCacheFilter;
import jakarta.annotation.Resource;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Agent 接入专用 Web 配置（B）—— 与既有 WebConfig 并列，不改 Web 端任何拦截规则。
 *
 * 拦截范围：/api/agent/**（阶段一）、/carts/**（阶段二）、/checkout_sessions/**（阶段三）；
 * 三个前缀共用鉴权、版本头、幂等中间件与可重复读 Filter。
 * /.well-known/acp.json 为公开发现文档，不在拦截范围内。
 */
@Configuration
public class AgentWebConfig implements WebMvcConfigurer {

    @Resource
    private AgentAuthInterceptor agentAuthInterceptor;

    @Resource
    private AgentIdempotencyInterceptor agentIdempotencyInterceptor;

    @Resource
    private AgentRequestCacheFilter agentRequestCacheFilter;

    private static final String[] AGENT_PATHS = {
            "/api/agent/**",
            "/carts/**",           // 阶段二
            "/checkout_sessions/**" // 阶段三
    };

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 鉴权 + 版本头（所有 agent 接口）
        registry.addInterceptor(agentAuthInterceptor)
                .addPathPatterns(AGENT_PATHS);
        // 幂等（对 POST 生效；GET 直接放行）
        registry.addInterceptor(agentIdempotencyInterceptor)
                .addPathPatterns(AGENT_PATHS);
    }

    @Bean
    public FilterRegistrationBean<AgentRequestCacheFilter> agentRequestCacheFilterRegistration() {
        FilterRegistrationBean<AgentRequestCacheFilter> registration =
                new FilterRegistrationBean<>(agentRequestCacheFilter);
        registration.addUrlPatterns(
                "/api/agent", "/api/agent/*",
                "/carts", "/carts/*",
                "/checkout_sessions", "/checkout_sessions/*");
        registration.setOrder(1);
        registration.setName("agentRequestCacheFilter");
        return registration;
    }
}
