package com.shop.online_shop.agent.checkout;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.online_shop.agent.entity.AgentCheckoutCallbackLog;
import com.shop.online_shop.agent.entity.AgentCheckoutSession;
import com.shop.online_shop.mapper.AgentCheckoutCallbackLogMapper;
import com.shop.online_shop.mapper.AgentCheckoutSessionMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 结算会话 webhook 回调（C · 阶段三/四）。
 *
 * 约定：
 * · 会话 callback_url 为空则不推送，callback_status 保持 NONE；
 * · 每次事件写一行 agent_checkout_callback_log，payload 留存 JSON 快照，重试原样重发；
 * · 推送成功/失败同步回会话主表的 callback_status / callback_attempts / last_* 字段；
 * · 失败按指数退避进入 PENDING，最多 5 次，超限置 FAILED；
 * · 回调失败不影响 complete 主流程（事务提交后触发）。
 */
@Slf4j
@Service
public class AgentCheckoutCallbackService {

    private static final int MAX_ATTEMPTS = 5;
    private static final int TIMEOUT_MS = 5000;

    private final RestClient restClient;

    @Resource
    private AgentCheckoutCallbackLogMapper callbackLogMapper;

    @Resource
    private AgentCheckoutSessionMapper sessionMapper;

    @Resource
    private ObjectMapper objectMapper;

    public AgentCheckoutCallbackService() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(TIMEOUT_MS);
        factory.setReadTimeout(TIMEOUT_MS);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /** 入队并立即尝试推送；本方法不向外抛异常，避免影响 complete 主流程。 */
    public void enqueue(String sessionId, String eventType, Object data) {
        try {
            AgentCheckoutSession session = StringUtils.hasText(sessionId)
                    ? sessionMapper.selectById(sessionId.trim()) : null;
            if (session == null || !StringUtils.hasText(session.getCallbackUrl())) {
                return;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("event_type", eventType);
            payload.put("session_id", session.getId());
            payload.put("data", data);
            String json = objectMapper.writeValueAsString(payload);

            AgentCheckoutCallbackLog logRow = new AgentCheckoutCallbackLog();
            logRow.setId("cb_" + UUID.randomUUID().toString().replace("-", ""));
            logRow.setSessionId(session.getId());
            logRow.setEventType(eventType);
            logRow.setTargetUrl(session.getCallbackUrl().trim());
            logRow.setPayload(json);
            logRow.setStatus("PENDING");
            logRow.setAttempts(0);
            logRow.setMaxAttempts(MAX_ATTEMPTS);
            logRow.setNextRetryAt(LocalDateTime.now());
            logRow.setCreatedAt(LocalDateTime.now());
            logRow.setUpdatedAt(LocalDateTime.now());
            callbackLogMapper.insert(logRow);
            dispatch(logRow);
        } catch (JsonProcessingException e) {
            log.warn("[agent-callback] payload 序列化失败 session={} event={}", sessionId, eventType, e);
        } catch (Exception e) {
            log.warn("[agent-callback] 入队失败 session={} event={}", sessionId, eventType, e);
        }
    }

    /** 定时任务扫描到期重试记录。 */
    @Transactional
    public int retryPending(int limit) {
        List<AgentCheckoutCallbackLog> pending = callbackLogMapper.selectList(
                new LambdaQueryWrapper<AgentCheckoutCallbackLog>()
                        .eq(AgentCheckoutCallbackLog::getStatus, "PENDING")
                        .le(AgentCheckoutCallbackLog::getNextRetryAt, LocalDateTime.now())
                        .orderByAsc(AgentCheckoutCallbackLog::getNextRetryAt)
                        .last("LIMIT " + Math.max(1, limit)));
        for (AgentCheckoutCallbackLog logRow : pending) {
            dispatch(logRow);
        }
        return pending.size();
    }

    private void dispatch(AgentCheckoutCallbackLog logRow) {
        try {
            restClient.post()
                    .uri(logRow.getTargetUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(logRow.getPayload())
                    .retrieve()
                    .toBodilessEntity();
            mark(logRow, true, null);
        } catch (Exception e) {
            mark(logRow, false, e.getMessage());
        }
    }

    private void mark(AgentCheckoutCallbackLog logRow, boolean success, String error) {
        LocalDateTime now = LocalDateTime.now();
        int attempts = (logRow.getAttempts() == null ? 0 : logRow.getAttempts()) + 1;
        int maxAttempts = logRow.getMaxAttempts() == null ? MAX_ATTEMPTS : logRow.getMaxAttempts();
        String status = success ? "SUCCESS" : (attempts >= maxAttempts ? "FAILED" : "PENDING");

        logRow.setAttempts(attempts);
        logRow.setStatus(status);
        logRow.setLastError(success ? null : trim(error));
        logRow.setUpdatedAt(now);
        if (!success && !"FAILED".equals(status)) {
            long seconds = Math.min(3600L, 5L << Math.min(attempts, 8));
            logRow.setNextRetryAt(now.plusSeconds(seconds));
        }
        callbackLogMapper.updateById(logRow);

        AgentCheckoutSession session = sessionMapper.selectById(logRow.getSessionId());
        if (session == null) {
            return;
        }
        session.setCallbackStatus(status);
        session.setCallbackAttempts(attempts);
        session.setLastCallbackAt(now);
        session.setLastCallbackError(success ? null : trim(error));
        session.setUpdatedAt(now);
        sessionMapper.updateById(session);
    }

    private String trim(String value) {
        if (!StringUtils.hasText(value)) {
            return "webhook 推送失败";
        }
        String text = value.replaceAll("\\s+", " ").trim();
        return text.length() > 500 ? text.substring(0, 500) : text;
    }
}
