package com.shop.online_shop.agent.checkout;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutSessionResponse;
import com.shop.online_shop.agent.entity.AgentCheckoutMessage;
import com.shop.online_shop.agent.entity.AgentCheckoutSession;
import com.shop.online_shop.entity.Order;
import com.shop.online_shop.mapper.AgentCheckoutMessageMapper;
import com.shop.online_shop.mapper.AgentCheckoutSessionMapper;
import com.shop.online_shop.mapper.OrderMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 订单状态反向同步（C · 阶段四）。
 *
 * 不改写 ACP 会话终态：completed 仍代表“会话已完成并生成订单”。
 * Web 订单后续状态通过会话内 system/order_status 消息镜像，并触发 order.status_changed 回调，
 * 平台与 Web 端都能看到同一份状态变化记录。
 */
@Slf4j
@Service
public class AgentCheckoutOrderSyncService {

    private static final String MESSAGE_TYPE_ORDER_STATUS = "order_status";

    @Resource
    private AgentCheckoutSessionMapper sessionMapper;

    @Resource
    private AgentCheckoutMessageMapper messageMapper;

    @Resource
    private OrderMapper orderMapper;

    @Resource
    private AgentCheckoutSessionService checkoutSessionService;

    @Resource
    private AgentCheckoutCallbackService callbackService;

    @Value("${app.agent.public-base-url:http://localhost:8080}")
    private String publicBaseUrl;

    /** 扫描全部已完成会话，把订单状态变化镜像到会话消息与回调。 */
    @Transactional
    public int syncAll() {
        List<AgentCheckoutSession> sessions = sessionMapper.selectList(
                new LambdaQueryWrapper<AgentCheckoutSession>()
                        .eq(AgentCheckoutSession::getStatus, AgentCheckoutStatus.COMPLETED)
                        .isNotNull(AgentCheckoutSession::getOrderNo));
        int changed = 0;
        for (AgentCheckoutSession session : sessions) {
            if (syncSession(session.getId())) {
                changed++;
            }
        }
        return changed;
    }

    /** 同步单个会话；返回 true 表示检测到新的订单状态。 */
    @Transactional
    public boolean syncSession(String sessionId) {
        AgentCheckoutSession session = StringUtils.hasText(sessionId)
                ? sessionMapper.selectById(sessionId.trim()) : null;
        if (session == null || !AgentCheckoutStatus.COMPLETED.equals(session.getStatus())
                || !StringUtils.hasText(session.getOrderNo())) {
            return false;
        }
        Order order = orderMapper.selectOne(
                new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, session.getOrderNo()));
        if (order == null || order.getStatus() == null) {
            return false;
        }
        String statusCode = order.getStatus().getCode();

        List<AgentCheckoutMessage> history = messageMapper.selectList(
                new LambdaQueryWrapper<AgentCheckoutMessage>()
                        .eq(AgentCheckoutMessage::getSessionId, session.getId())
                        .eq(AgentCheckoutMessage::getType, MESSAGE_TYPE_ORDER_STATUS)
                        .orderByDesc(AgentCheckoutMessage::getSeq));
        if (!history.isEmpty() && statusCode.equals(history.get(0).getContent())) {
            return false;
        }

        LocalDateTime now = LocalDateTime.now();
        int nextSeq = history.isEmpty() ? 1 : (history.get(0).getSeq() == null ? 1 : history.get(0).getSeq() + 1);
        AgentCheckoutMessage message = new AgentCheckoutMessage();
        message.setId("msg_" + UUID.randomUUID().toString().replace("-", ""));
        message.setSessionId(session.getId());
        message.setSeq(nextSeq);
        message.setRole("system");
        message.setType(MESSAGE_TYPE_ORDER_STATUS);
        message.setContent(statusCode);
        message.setParam("$.order.status");
        message.setCreatedAt(now);
        message.setUpdatedAt(now);
        messageMapper.insert(message);

        String permalink = baseUrl() + "/buyer/orders/" + order.getOrderNo();
        if (!permalink.equals(session.getOrderPermalinkUrl())) {
            session.setOrderPermalinkUrl(permalink);
            session.setUpdatedAt(now);
            sessionMapper.updateById(session);
        }

        AgentCheckoutSessionResponse response = checkoutSessionService.buildResponse(
                sessionMapper.selectById(session.getId()));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("session", response);
        Map<String, Object> orderInfo = new LinkedHashMap<>();
        orderInfo.put("id", order.getOrderNo());
        orderInfo.put("status", statusCode);
        data.put("order", orderInfo);
        callbackService.enqueue(session.getId(), "order.status_changed", data);
        return true;
    }

    private String baseUrl() {
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }
}
