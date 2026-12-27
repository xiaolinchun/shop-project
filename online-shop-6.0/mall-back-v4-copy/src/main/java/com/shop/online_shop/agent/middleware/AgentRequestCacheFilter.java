package com.shop.online_shop.agent.middleware;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Agent 接入请求缓存 Filter：对 Agent 路径的请求做可重复读包装，
 * 供幂等拦截器计算 request_hash 使用。注册路径见 AgentWebConfig。
 */
@Component
public class AgentRequestCacheFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ("POST".equalsIgnoreCase(request.getMethod())) {
            chain.doFilter(new RepeatableRequestWrapper(request), response);
        } else {
            chain.doFilter(request, response);
        }
    }
}
