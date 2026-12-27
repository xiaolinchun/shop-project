package com.shop.online_shop.agent.middleware;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.online_shop.agent.AgentApiException;
import com.shop.online_shop.agent.AgentErrorResponse;
import com.shop.online_shop.agent.AgentErrorCode;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Agent 接入中间件 · 鉴权 + 版本头（B）。
 *
 * 1. Authorization: Bearer <API Key> —— 平台/商家注册 key（app.agent.api-keys），
 *    不是买家登录 token；校验失败 401 UNAUTHORIZED。
 * 2. API-Version: 2026-11-19 —— 课程统一协议版本；缺失/不符 400 INVALID_PARAMS。
 *
 * 拦截器内抛出的异常不经过 @RestControllerAdvice，因此校验失败时直接写响应。
 */
@Component
public class AgentAuthInterceptor implements HandlerInterceptor {

    @Value("${app.agent.api-keys:}")
    private String apiKeysConfig;

    @Resource
    private ObjectMapper objectMapper;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        // 1) 鉴权
        String authorization = request.getHeader(AgentConstants.HEADER_AUTHORIZATION);
        if (!StringUtils.hasText(authorization) || !authorization.startsWith("Bearer ")) {
            return reject(response, AgentErrorCode.UNAUTHORIZED,
                    "缺少 API Key，请求头需为 Authorization: Bearer <key>",
                    "@header.Authorization");
        }
        String key = authorization.substring("Bearer ".length()).trim();
        Set<String> validKeys = Arrays.stream(apiKeysConfig.split(","))
                .map(String::trim)
                .filter(k -> !k.isEmpty())
                .collect(Collectors.toSet());
        if (!validKeys.contains(key)) {
            return reject(response, AgentErrorCode.UNAUTHORIZED, "API Key 无效", "@header.Authorization");
        }
        // 2) 版本头
        String version = request.getHeader(AgentConstants.HEADER_API_VERSION);
        if (!AgentConstants.SUPPORTED_API_VERSION.equals(version)) {
            return reject(response, AgentErrorCode.INVALID_PARAMS,
                    "API-Version 必须为 " + AgentConstants.SUPPORTED_API_VERSION,
                    "$.headers.API-Version");
        }
        return true;
    }

    private boolean reject(HttpServletResponse response, AgentErrorCode code, String message, String param)
            throws IOException {
        AgentErrorResponse body = AgentErrorResponse.of(code, message, param);
        response.setStatus(code.getHttpStatus());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(body));
        return false;
    }
}
