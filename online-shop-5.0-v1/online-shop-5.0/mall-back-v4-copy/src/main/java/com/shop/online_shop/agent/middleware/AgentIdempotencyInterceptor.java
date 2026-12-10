package com.shop.online_shop.agent.middleware;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.online_shop.agent.AgentErrorCode;
import com.shop.online_shop.agent.AgentErrorResponse;
import com.shop.online_shop.agent.entity.AgentIdempotency;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Agent 接入中间件 · 幂等（B）。
 *
 * 协议要求：所有 POST 必带 Idempotency-Key（UUID v4，≤255 字符）；
 * 重复请求返回首次缓存响应（原状态码 + 原 body），并加响应头
 * Idempotent-Replayed: true。GET（如 feed）不校验。
 *
 * 同一 Key 携带不同请求内容（method + URI + query + body 指纹不一致）时，
 * 按 A-交付/03 §6.3 返回 409 request_not_idempotent / ORDER_ALREADY_EXISTS，
 * 不得把首次响应错误地重放给另一个请求。
 *
 * 缓存写入由 {@link AgentIdempotencyAdvice} 在响应时完成。
 */
@Component
public class AgentIdempotencyInterceptor implements HandlerInterceptor {

    @Resource
    private AgentIdempotencyStore store;

    @Resource
    private ObjectMapper objectMapper;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return true; // GET / PUT 等不做幂等（阶段二 PUT /carts/{id} 为全量替换，按协议不要求）
        }
        String key = request.getHeader(AgentConstants.HEADER_IDEMPOTENCY_KEY);
        if (!StringUtils.hasText(key)) {
            return reject(response, "缺少幂等键：所有 POST 请求必须携带 Idempotency-Key 头");
        }
        if (key.length() > 255 || !isValidUuidV4(key)) {
            return reject(response, "Idempotency-Key 必须为 UUID v4 格式且不超过 255 字符");
        }
        String endpoint = request.getMethod() + " " + request.getRequestURI();
        String requestHash = requestHash(request, key);
        AgentIdempotency cached = store.find(key, endpoint);
        if (cached != null) {
            if (!requestHash.equals(cached.getRequestHash())) {
                return rejectConflict(response);
            }
            response.setStatus(cached.getResponseCode());
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setHeader(AgentConstants.HEADER_IDEMPOTENT_REPLAYED, "true");
            response.getWriter().write(cached.getResponseBody() == null ? "" : cached.getResponseBody());
            return false; // 重放响应直接返回，不再进 Controller
        }
        request.setAttribute(AgentConstants.ATTR_IDEM_KEY, key);
        request.setAttribute(AgentConstants.ATTR_IDEM_ENDPOINT, endpoint);
        request.setAttribute(AgentConstants.ATTR_IDEM_HASH, requestHash);
        return true;
    }

    /** 请求指纹：method + URI + query + body 的 MD5（body 来自可重复读包装器） */
    private String requestHash(HttpServletRequest request, String idemKey) {
        String body = "";
        if (request instanceof RepeatableRequestWrapper wrapper) {
            body = new String(wrapper.getBody(), StandardCharsets.UTF_8);
        }
        String raw = request.getMethod() + "|" + request.getRequestURI() + "|" + request.getQueryString() + "|" + body;
        return org.springframework.util.DigestUtils.md5DigestAsHex(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** 协议要求 UUID v4：既校验格式，也校验版本号 */
    private boolean isValidUuidV4(String value) {
        try {
            return UUID.fromString(value).version() == 4;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** 同一 Key 已绑定不同请求内容 → 409 request_not_idempotent */
    private boolean rejectConflict(HttpServletResponse response) throws IOException {
        AgentErrorResponse body = AgentErrorResponse.of(AgentErrorCode.ORDER_ALREADY_EXISTS,
                "同一 Idempotency-Key 已用于不同的请求内容", "@header.Idempotency-Key");
        response.setStatus(AgentErrorCode.ORDER_ALREADY_EXISTS.getHttpStatus());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(body));
        return false;
    }

    private boolean reject(HttpServletResponse response, String message) throws IOException {
        AgentErrorResponse body = AgentErrorResponse.of(AgentErrorCode.INVALID_PARAMS, message,
                "@header." + AgentConstants.HEADER_IDEMPOTENCY_KEY);
        response.setStatus(AgentErrorCode.INVALID_PARAMS.getHttpStatus());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(body));
        return false;
    }
}
