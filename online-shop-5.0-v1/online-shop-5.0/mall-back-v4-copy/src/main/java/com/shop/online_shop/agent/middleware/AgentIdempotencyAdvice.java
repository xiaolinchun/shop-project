package com.shop.online_shop.agent.middleware;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.nio.charset.StandardCharsets;

/**
 * 幂等缓存写入：controller 返回响应时（无论成败），若本次请求经过幂等拦截器
 * 放行且未命中缓存，则把 {状态码, 响应体} 落库为该 Idempotency-Key 的首次响应。
 *
 * 只对携带 {@link AgentConstants#ATTR_IDEM_KEY} 的请求生效（即 agent 路径的 POST）。
 * 注意：拦截器命中缓存直接写出的响应不经过 controller，因此不会被重复落库。
 */
@Component
@RestControllerAdvice(basePackages = "com.shop.online_shop.agent")
public class AgentIdempotencyAdvice implements ResponseBodyAdvice<Object> {

    @Resource
    private AgentIdempotencyStore store;

    @Resource
    private ObjectMapper objectMapper;

    @Override
    public boolean supports(MethodParameter returnType,
                            @NonNull Class<? extends HttpMessageConverter<?>> converterType) {
        HttpServletRequest request = currentRequest();
        return request != null && request.getAttribute(AgentConstants.ATTR_IDEM_KEY) != null;
    }

    @Override
    @NonNull
    public Object beforeBodyWrite(Object body,
                                  @NonNull MethodParameter returnType,
                                  @NonNull MediaType selectedContentType,
                                  @NonNull Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  @NonNull ServerHttpRequest request,
                                  @NonNull ServerHttpResponse response) {
        try {
            HttpServletRequest servletRequest = ((ServletServerHttpRequest) request).getServletRequest();
            jakarta.servlet.http.HttpServletResponse servletResponse =
                    ((ServletServerHttpResponse) response).getServletResponse();

            String key = (String) servletRequest.getAttribute(AgentConstants.ATTR_IDEM_KEY);
            String endpoint = (String) servletRequest.getAttribute(AgentConstants.ATTR_IDEM_ENDPOINT);
            String hash = (String) servletRequest.getAttribute(AgentConstants.ATTR_IDEM_HASH);
            if (key == null || endpoint == null) {
                return body;
            }
            String responseBody;
            if (body instanceof byte[] bytes) {
                responseBody = new String(bytes, StandardCharsets.UTF_8);
            } else if (body instanceof String s) {
                responseBody = s;
            } else {
                responseBody = objectMapper.writeValueAsString(body);
            }
            store.store(key, endpoint, hash, servletResponse.getStatus(), responseBody);
        } catch (Exception e) {
            // 幂等缓存写入失败不应影响业务响应
        }
        return body;
    }

    private HttpServletRequest currentRequest() {
        ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        return attrs == null ? null : attrs.getRequest();
    }
}
