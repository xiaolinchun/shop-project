package com.shop.online_shop.agent.checkout;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.shop.online_shop.agent.AgentApiException;
import com.shop.online_shop.agent.AgentErrorCode;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutMessageRequest;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutMessageResponse;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutMessageUpdateRequest;
import com.shop.online_shop.agent.entity.AgentCheckoutMessage;
import com.shop.online_shop.agent.entity.AgentCheckoutSession;
import com.shop.online_shop.mapper.AgentCheckoutMessageMapper;
import com.shop.online_shop.mapper.AgentCheckoutSessionMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 结算会话消息流模块（B · 阶段三/阶段四）。
 *
 * 统一消息结构：{ id, seq, role, type, content, param, created_at }，
 * 持久化表 agent_checkout_message；seq 在会话内从 1 递增（(session_id, seq) 唯一）。
 * 写入方：B 的会话取消系统消息 / 对话消息接口、C 的订单状态镜像；
 * 读取方：A 的 GET/创建响应、回调 data.session.messages、前端与智能体。
 */
@Service
public class AgentCheckoutMessageService {

    private static final ZoneOffset ZONE = ZoneOffset.ofHours(8);
    private static final int MAX_CONTENT_LENGTH = 8000;
    private static final int MAX_PARAM_LENGTH = 255;
    public static final Set<String> ROLES = Set.of("user", "assistant", "system");
    /** info/warning/error 为 ACP 基础类型；order_status 为阶段四订单状态镜像扩展类型 */
    public static final Set<String> TYPES = Set.of("info", "warning", "error", "order_status");
    private static final String DEFAULT_TYPE = "info";

    @Resource
    private AgentCheckoutSessionMapper sessionMapper;

    @Resource
    private AgentCheckoutMessageMapper messageMapper;

    /** 追加消息（扩展接口）：201 返回到新消息。 */
    @Transactional
    public AgentCheckoutMessageResponse append(String sessionId, AgentCheckoutMessageRequest request) {
        if (request == null) {
            throw AgentApiException.invalidParams("请求体不能为空", "$.body");
        }
        String role = normalizeRole(request.getRole(), "$.role");
        String type = normalizeType(request.getType(), "$.type");
        String content = normalizeContent(request.getContent(), "$.content");
        String param = normalizeParam(request.getParam());
        return toResponse(appendInternal(sessionId, role, type, content, param));
    }

    /** 内部追加：供取消会话、对话流程等服务调用；校验会话存在且未过期。 */
    @Transactional
    public AgentCheckoutMessage appendInternal(String sessionId, String role, String type,
                                              String content, String param) {
        AgentCheckoutSession session = lockSession(sessionId);
        return insertMessage(session.getId(), role, type, content, param, LocalDateTime.now());
    }

    /** 更新消息（扩展接口）：按需更新 content / type / param。 */
    @Transactional
    public AgentCheckoutMessageResponse update(String sessionId, String messageId,
                                               AgentCheckoutMessageUpdateRequest request) {
        if (request == null) {
            throw AgentApiException.invalidParams("请求体不能为空", "$.body");
        }
        boolean hasContent = request.getContent() != null;
        boolean hasType = request.getType() != null;
        boolean hasParam = request.getParam() != null;
        if (!hasContent && !hasType && !hasParam) {
            throw AgentApiException.invalidParams("至少提供 content / type / param 之一", "$.body");
        }
        AgentCheckoutSession session = lockSession(sessionId);
        if (!StringUtils.hasText(messageId)) {
            throw new AgentApiException(AgentErrorCode.MESSAGE_NOT_FOUND, "会话消息不存在", "$.message_id");
        }
        AgentCheckoutMessage message = messageMapper.selectOne(new LambdaQueryWrapper<AgentCheckoutMessage>()
                .eq(AgentCheckoutMessage::getId, messageId.trim())
                .eq(AgentCheckoutMessage::getSessionId, session.getId()));
        if (message == null) {
            throw new AgentApiException(AgentErrorCode.MESSAGE_NOT_FOUND, "会话消息不存在", "$.message_id");
        }
        String content = hasContent ? normalizeContent(request.getContent(), "$.content") : message.getContent();
        String type = hasType ? normalizeType(request.getType(), "$.type") : message.getType();
        String param = hasParam ? normalizeParam(request.getParam()) : message.getParam();
        LocalDateTime now = LocalDateTime.now();
        messageMapper.update(null, new LambdaUpdateWrapper<AgentCheckoutMessage>()
                .eq(AgentCheckoutMessage::getId, message.getId())
                .eq(AgentCheckoutMessage::getSessionId, session.getId())
                .set(AgentCheckoutMessage::getContent, content)
                .set(AgentCheckoutMessage::getType, type)
                .set(AgentCheckoutMessage::getParam, param)
                .set(AgentCheckoutMessage::getUpdatedAt, now));
        message.setContent(content);
        message.setType(type);
        message.setParam(param);
        message.setUpdatedAt(now);
        return toResponse(message);
    }

    /** 查询会话消息：按 seq 升序。 */
    public List<AgentCheckoutMessageResponse> list(String sessionId) {
        AgentCheckoutSession session = StringUtils.hasText(sessionId)
                ? sessionMapper.selectById(sessionId.trim()) : null;
        if (session == null) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_FOUND, "结算会话不存在", "$.id");
        }
        if (AgentCheckoutStatus.isExpired(session, LocalDateTime.now())) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_FOUND, "结算会话不存在或已过期", "$.id");
        }
        List<AgentCheckoutMessage> messages = messageMapper.selectList(
                new LambdaQueryWrapper<AgentCheckoutMessage>()
                        .eq(AgentCheckoutMessage::getSessionId, session.getId())
                        .orderByAsc(AgentCheckoutMessage::getSeq));
        List<AgentCheckoutMessageResponse> result = new ArrayList<>(messages.size());
        for (AgentCheckoutMessage message : messages) {
            result.add(toResponse(message));
        }
        return result;
    }

    private AgentCheckoutSession lockSession(String sessionId) {
        AgentCheckoutSession session = StringUtils.hasText(sessionId)
                ? sessionMapper.selectOne(new LambdaQueryWrapper<AgentCheckoutSession>()
                        .eq(AgentCheckoutSession::getId, sessionId.trim())
                        .last("FOR UPDATE"))
                : null;
        if (session == null) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_FOUND, "结算会话不存在", "$.id");
        }
        if (AgentCheckoutStatus.isExpired(session, LocalDateTime.now())) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_FOUND, "结算会话不存在或已过期", "$.id");
        }
        return session;
    }

    private AgentCheckoutMessage insertMessage(String sessionId, String role, String type,
                                               String content, String param, LocalDateTime now) {
        AgentCheckoutMessage latest = messageMapper.selectOne(new LambdaQueryWrapper<AgentCheckoutMessage>()
                .eq(AgentCheckoutMessage::getSessionId, sessionId)
                .orderByDesc(AgentCheckoutMessage::getSeq)
                .last("LIMIT 1"));
        int nextSeq = latest == null || latest.getSeq() == null ? 1 : latest.getSeq() + 1;
        AgentCheckoutMessage message = new AgentCheckoutMessage();
        message.setId("msg_" + UUID.randomUUID().toString().replace("-", ""));
        message.setSessionId(sessionId);
        message.setSeq(nextSeq);
        message.setRole(role);
        message.setType(type);
        message.setContent(content);
        message.setParam(param);
        message.setCreatedAt(now);
        message.setUpdatedAt(now);
        messageMapper.insert(message);
        return message;
    }

    private String normalizeRole(String role, String param) {
        if (!StringUtils.hasText(role)) {
            throw AgentApiException.invalidParams("role 不能为空，可选 user / assistant / system", param);
        }
        String trimmed = role.trim();
        if (!ROLES.contains(trimmed)) {
            throw AgentApiException.invalidParams("role 必须为 user / assistant / system 之一", param);
        }
        return trimmed;
    }

    private String normalizeType(String type, String param) {
        if (!StringUtils.hasText(type)) {
            return DEFAULT_TYPE;
        }
        String trimmed = type.trim();
        if (!TYPES.contains(trimmed)) {
            throw AgentApiException.invalidParams("type 必须为 info / warning / error / order_status 之一", param);
        }
        return trimmed;
    }

    private String normalizeContent(String content, String param) {
        if (!StringUtils.hasText(content)) {
            throw AgentApiException.invalidParams("content 不能为空", param);
        }
        String trimmed = content.trim();
        if (trimmed.length() > MAX_CONTENT_LENGTH) {
            throw AgentApiException.invalidParams("content 长度不能超过 " + MAX_CONTENT_LENGTH, param);
        }
        return trimmed;
    }

    private String normalizeParam(String param) {
        if (!StringUtils.hasText(param)) {
            return null;
        }
        String trimmed = param.trim();
        if (trimmed.length() > MAX_PARAM_LENGTH) {
            throw AgentApiException.invalidParams("param 长度不能超过 " + MAX_PARAM_LENGTH, "$.param");
        }
        return trimmed;
    }

    private AgentCheckoutMessageResponse toResponse(AgentCheckoutMessage message) {
        return AgentCheckoutMessageResponse.builder()
                .id(message.getId())
                .seq(message.getSeq())
                .role(message.getRole())
                .type(message.getType())
                .content(message.getContent())
                .param(message.getParam())
                .createdAt(message.getCreatedAt() == null ? null
                        : message.getCreatedAt().atOffset(ZONE).toInstant().toString())
                .build();
    }
}
