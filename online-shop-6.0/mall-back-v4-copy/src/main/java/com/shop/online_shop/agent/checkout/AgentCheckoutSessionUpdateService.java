package com.shop.online_shop.agent.checkout;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.shop.online_shop.agent.AgentApiException;
import com.shop.online_shop.agent.AgentErrorCode;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutLineItemInput;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutSessionResponse;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutSessionUpdateRequest;
import com.shop.online_shop.agent.entity.AgentCheckoutSession;
import com.shop.online_shop.agent.entity.AgentCheckoutSessionItem;
import com.shop.online_shop.agent.entity.AgentSkuRow;
import com.shop.online_shop.mapper.AgentCheckoutSessionItemMapper;
import com.shop.online_shop.mapper.AgentCheckoutSessionMapper;
import com.shop.online_shop.mapper.AgentSkuMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 结算会话更新 / 取消（B · 阶段三更新 / 取消）。
 *
 * 更新 POST /checkout_sessions/{id}：仅 in_progress 且未过期可更新（终态禁止变更明细）；
 *   全量替换行快照，单价按更新时点 v_agent_sku_sellable.current_price_cents 刷新，
 *   重算 line_total / subtotal / total（整数分），不覆盖创建时的 idempotency_key / request_hash。
 * 取消 POST /checkout_sessions/{id}/cancel：仅 in_progress 且未过期可取消；
 *   status=canceled + canceled_at；不触碰库存；已 completed/canceled → 405 SESSION_NOT_CANCELABLE；
 *   过期/不存在 → 404 SESSION_NOT_FOUND；追加 system/info「会话已取消」消息。
 * 两者均以 SELECT ... FOR UPDATE 锁定会话行，串行化并发状态变更与 C 的 complete。
 */
@Slf4j
@Service
public class AgentCheckoutSessionUpdateService {

    private static final int MIN_QUANTITY = 1;
    private static final int MAX_QUANTITY = 999;

    @Resource
    private AgentCheckoutSessionMapper sessionMapper;

    @Resource
    private AgentCheckoutSessionItemMapper sessionItemMapper;

    @Resource
    private AgentSkuMapper skuMapper;

    @Resource
    private AgentCheckoutSessionService checkoutSessionService;

    @Resource
    private AgentCheckoutMessageService messageService;

    @Resource
    private AgentCheckoutCallbackService callbackService;

    /** POST /checkout_sessions/{id}：200 + 更新后的权威状态。 */
    @Transactional
    public AgentCheckoutSessionResponse update(String sessionId, AgentCheckoutSessionUpdateRequest request) {
        if (request == null) {
            throw AgentApiException.invalidParams("请求体不能为空", "$.body");
        }
        AgentCheckoutSession session = lockModifiableSession(sessionId);
        List<ResolvedLine> lines = resolveRequestLines(request.getLineItems());

        long subtotal = 0L;
        for (ResolvedLine line : lines) {
            subtotal += line.lineTotalCents();
        }
        LocalDateTime now = LocalDateTime.now();
        sessionItemMapper.delete(new LambdaQueryWrapper<AgentCheckoutSessionItem>()
                .eq(AgentCheckoutSessionItem::getSessionId, session.getId()));
        for (ResolvedLine line : lines) {
            AgentCheckoutSessionItem item = new AgentCheckoutSessionItem();
            item.setId("csi_" + UUID.randomUUID().toString().replace("-", ""));
            item.setSessionId(session.getId());
            item.setSkuCode(line.skuCode());
            item.setSkuName(line.skuName());
            item.setUnitPriceCents(line.unitPriceCents());
            item.setQuantity(line.quantity());
            item.setLineTotalCents(line.lineTotalCents());
            item.setSortNo(line.sortNo());
            item.setCreatedAt(now);
            item.setUpdatedAt(now);
            sessionItemMapper.insert(item);
        }
        session.setSubtotalCents(subtotal);
        session.setTotalCents(subtotal);
        session.setUpdatedAt(now);
        sessionMapper.updateById(session);

        AgentCheckoutSessionResponse response = checkoutSessionService.buildResponse(session);
        afterCommit(() -> callbackService.enqueue(session.getId(), "session.updated",
                Map.of("session", response)));
        return response;
    }

    /** POST /checkout_sessions/{id}/cancel：200 + 最终权威状态（status=canceled）。 */
    @Transactional
    public AgentCheckoutSessionResponse cancel(String sessionId) {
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
        if (AgentCheckoutStatus.COMPLETED.equals(session.getStatus())
                || AgentCheckoutStatus.CANCELED.equals(session.getStatus())) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_CANCELABLE,
                    "结算会话不可取消（已 completed / canceled）", "$.id");
        }
        if (!AgentCheckoutStatus.IN_PROGRESS.equals(session.getStatus())) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_CANCELABLE,
                    "结算会话当前状态不可取消", "$.id");
        }
        LocalDateTime now = LocalDateTime.now();
        session.setStatus(AgentCheckoutStatus.CANCELED);
        session.setCanceledAt(now);
        session.setUpdatedAt(now);
        sessionMapper.updateById(session);

        // 状态流转留痕：system/info 消息，供 GET / 回调 / 前端共用
        messageService.appendInternal(session.getId(), "system", "info", "结算会话已取消", null);

        AgentCheckoutSessionResponse response = checkoutSessionService.buildResponse(session);
        afterCommit(() -> callbackService.enqueue(session.getId(), "session.canceled",
                Map.of("session", response)));
        return response;
    }

    private AgentCheckoutSession lockModifiableSession(String sessionId) {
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
        if (!AgentCheckoutStatus.IN_PROGRESS.equals(session.getStatus())) {
            throw AgentApiException.invalidParams("结算会话已结束，禁止更新明细", "$.id");
        }
        return session;
    }

    private List<ResolvedLine> resolveRequestLines(List<AgentCheckoutLineItemInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            throw AgentApiException.invalidParams("line_items 不能为空", "$.line_items");
        }
        List<String> skuCodes = new ArrayList<>(inputs.size());
        List<Integer> quantities = new ArrayList<>(inputs.size());
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < inputs.size(); i++) {
            AgentCheckoutLineItemInput input = inputs.get(i);
            if (input == null || !StringUtils.hasText(input.getId())) {
                throw AgentApiException.invalidParams(
                        "line_items[" + i + "].id 不能为空", "$.line_items[" + i + "].id");
            }
            String skuCode = input.getId().trim();
            if (!seen.add(skuCode)) {
                throw AgentApiException.invalidParams(
                        "line_items 中同一 SKU 不可重复出现：" + skuCode, "$.line_items[" + i + "].id");
            }
            int quantity = input.getQuantity() == null ? 1 : input.getQuantity();
            if (quantity < MIN_QUANTITY || quantity > MAX_QUANTITY) {
                throw AgentApiException.invalidParams(
                        "quantity 必须在 " + MIN_QUANTITY + "~" + MAX_QUANTITY + " 之间",
                        "$.line_items[" + i + "].quantity");
            }
            skuCodes.add(skuCode);
            quantities.add(quantity);
        }
        Map<String, AgentSkuRow> skuMap = loadSellableSkus(skuCodes);
        List<ResolvedLine> lines = new ArrayList<>(skuCodes.size());
        for (int i = 0; i < skuCodes.size(); i++) {
            String skuCode = skuCodes.get(i);
            AgentSkuRow row = skuMap.get(skuCode);
            if (row == null) {
                throw new AgentApiException(AgentErrorCode.PRODUCT_NOT_FOUND,
                        "商品不存在或已下架：" + skuCode, "$.line_items[" + i + "].id");
            }
            long unitPrice = Math.max(row.getPrice() == null ? 0L : row.getPrice().longValue(), 0L);
            int quantity = quantities.get(i);
            String name = StringUtils.hasText(row.getName()) ? row.getName() : skuCode;
            lines.add(new ResolvedLine(skuCode, name, unitPrice, quantity, unitPrice * quantity, i));
        }
        return lines;
    }

    private Map<String, AgentSkuRow> loadSellableSkus(List<String> skuCodes) {
        if (skuCodes.isEmpty()) {
            return Collections.emptyMap();
        }
        List<AgentSkuRow> rows = skuMapper.selectBatchIds(skuCodes);
        Map<String, AgentSkuRow> map = new LinkedHashMap<>();
        for (AgentSkuRow row : rows) {
            map.put(row.getId(), row);
        }
        return map;
    }

    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private record ResolvedLine(String skuCode, String skuName, long unitPriceCents,
                                int quantity, long lineTotalCents, int sortNo) {
    }
}
