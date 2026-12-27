package com.shop.online_shop.agent.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.online_shop.agent.checkout.AgentCheckoutStatus;
import com.shop.online_shop.agent.entity.AgentCheckoutSession;
import com.shop.online_shop.agent.entity.AgentIdempotency;
import com.shop.online_shop.mapper.AgentCheckoutSessionMapper;
import com.shop.online_shop.mapper.AgentIdempotencyMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 幂等缓存清理：协议要求缓存保留 ≥ 24h；
 * Wiki 补充澄清 §五.5：缓存至少保留至对应 checkout session 终态。
 * 本任务每小时删除超过 24h 且（若关联结算会话）会话已到终态/已过期的记录。
 */
@Slf4j
@Component
public class AgentIdempotencyCleanupTask {

    @Resource
    private AgentIdempotencyMapper mapper;

    @Resource
    private AgentCheckoutSessionMapper sessionMapper;

    @Resource
    private ObjectMapper objectMapper;

    @Scheduled(fixedDelayString = "${app.task-interval-ms:300000}")
    public void cleanup() {
        LocalDateTime now = LocalDateTime.now();
        List<AgentIdempotency> candidates = mapper.selectList(new LambdaQueryWrapper<AgentIdempotency>()
                .lt(AgentIdempotency::getCreatedAt, now.minusHours(24)));
        int deleted = 0;
        for (AgentIdempotency record : candidates) {
            if (isActiveCheckoutSession(record, now)) {
                continue;
            }
            deleted += mapper.delete(new LambdaQueryWrapper<AgentIdempotency>()
                    .eq(AgentIdempotency::getIdemKey, record.getIdemKey())
                    .eq(AgentIdempotency::getEndpoint, record.getEndpoint()));
        }
        if (deleted > 0) {
            log.info("agent_idempotency 清理过期记录 {} 条", deleted);
        }
    }

    /** 响应关联的结算会话仍在进行中且未过期时，保留缓存直到会话终态。 */
    private boolean isActiveCheckoutSession(AgentIdempotency record, LocalDateTime now) {
        if (record.getEndpoint() == null || !record.getEndpoint().contains("/checkout_sessions")
                || !StringUtils.hasText(record.getResponseBody())) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(record.getResponseBody());
            String sessionId = root.path("id").asText("");
            if (!sessionId.startsWith("cs_")) {
                return false;
            }
            AgentCheckoutSession session = sessionMapper.selectById(sessionId);
            if (session == null) {
                return false;
            }
            return !AgentCheckoutStatus.isExpired(session, now) && !AgentCheckoutStatus.isTerminal(session.getStatus());
        } catch (Exception e) {
            return false;
        }
    }
}
