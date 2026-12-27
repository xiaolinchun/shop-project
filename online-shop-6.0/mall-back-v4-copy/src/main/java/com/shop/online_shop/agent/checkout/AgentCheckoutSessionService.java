package com.shop.online_shop.agent.checkout;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.shop.online_shop.agent.AgentApiException;
import com.shop.online_shop.agent.AgentErrorCode;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutBuyer;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutLineItemInput;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutLineItemResponse;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutLink;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutMessageResponse;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutOrder;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutSessionRequest;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutSessionResponse;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutTotal;
import com.shop.online_shop.agent.entity.AgentCart;
import com.shop.online_shop.agent.entity.AgentCartItem;
import com.shop.online_shop.agent.entity.AgentCheckoutMessage;
import com.shop.online_shop.agent.entity.AgentCheckoutSession;
import com.shop.online_shop.agent.entity.AgentCheckoutSessionItem;
import com.shop.online_shop.agent.entity.AgentSkuRow;
import com.shop.online_shop.mapper.AgentCartItemMapper;
import com.shop.online_shop.mapper.AgentCartMapper;
import com.shop.online_shop.mapper.AgentCheckoutMessageMapper;
import com.shop.online_shop.mapper.AgentCheckoutSessionItemMapper;
import com.shop.online_shop.mapper.AgentCheckoutSessionMapper;
import com.shop.online_shop.mapper.AgentSkuMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Agent 结算会话服务（A · 阶段三基础：创建 + 查询）。
 *
 * 口径（ACP 协议第 4 节 + A-交付/02、03 + 阶段三分工）：
 * · 创建：支持两种行来源——请求 line_items 或扩展字段 cart_id（读取 C 的 agent_cart）；
 *   商品数据一律经 AgentSkuMapper 查 v_agent_sku_sellable，禁止直查 product / 自算价格；
 *   unit_price 取创建时点适用价（分）并冻结为快照，line_total = unit_price × quantity；
 *   创建会话不校验、不扣减、不预占库存（库存校验与扣减由 C 的 complete 负责）；
 * · 幂等：B 的中间件（Idempotency-Key + agent_idempotency 缓存）为第一道防线；
 *   本服务再以 agent_checkout_session.idempotency_key + request_hash 兜底：
 *   同键同体返回已创建的会话（不重复建会话），同键异体返回 409 ORDER_ALREADY_EXISTS；
 * · 查询：返回 ACP 权威状态（line_items / totals / messages / links，快照不重新取价）；
 *   不存在或已过期（in_progress 且 expires_at <= now）→ 404 SESSION_NOT_FOUND；
 *   已完成/已取消的会话照常返回 200（status 字段体现状态，isTerminal 供 B/C 判断）。
 */
@Slf4j
@Service
public class AgentCheckoutSessionService {

    private static final ZoneOffset ZONE = ZoneOffset.ofHours(8); // 库内本地时间 = Asia/Shanghai
    private static final String CURRENCY = "CNY";
    private static final String CART_STATUS_ACTIVE = "ACTIVE";
    private static final String CALLBACK_STATUS_NONE = "NONE";
    private static final int MIN_QUANTITY = 1;
    private static final int MAX_QUANTITY = 999;
    private static final int MAX_BUYER_ID_LENGTH = 128;
    private static final int MAX_BUYER_NAME_LENGTH = 128;
    private static final int MAX_BUYER_EMAIL_LENGTH = 255;
    private static final int MAX_BUYER_PHONE_LENGTH = 64;
    private static final int MAX_CALLBACK_URL_LENGTH = 512;
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern CALLBACK_URL_PATTERN =
            Pattern.compile("^https?://\\S+$");

    @Resource
    private AgentCheckoutSessionMapper sessionMapper;

    @Resource
    private AgentCheckoutSessionItemMapper sessionItemMapper;

    @Resource
    private AgentCheckoutMessageMapper messageMapper;

    @Resource
    private AgentCartMapper agentCartMapper;

    @Resource
    private AgentCartItemMapper agentCartItemMapper;

    @Resource
    private AgentSkuMapper skuMapper;

    @Value("${app.agent.public-base-url:http://localhost:8080}")
    private String publicBaseUrl;

    @Value("${app.agent.checkout-session-ttl-minutes:60}")
    private int checkoutSessionTtlMinutes;

    /** 创建结算会话：201 + 完整权威状态 */
    @Transactional
    public AgentCheckoutSessionResponse create(AgentCheckoutSessionRequest request,
                                               String idempotencyKey,
                                               String requestHash) {
        if (request == null) {
            throw AgentApiException.invalidParams("请求体不能为空", "$.body");
        }
        String normalizedIdemKey = StringUtils.hasText(idempotencyKey) ? idempotencyKey.trim() : null;
        // 业务层幂等兜底：中间件缓存超过 24h 被清理后，同键请求仍不得重复建会话
        if (normalizedIdemKey != null) {
            AgentCheckoutSession existing = findByIdempotencyKey(normalizedIdemKey, false);
            if (existing != null) {
                return replay(existing, requestHash);
            }
        }

        String currency = normalizeCurrency(request.getCurrency());
        String callbackUrl = normalizeCallbackUrl(request.getCallbackUrl());
        String cartId = StringUtils.hasText(request.getCartId()) ? request.getCartId().trim() : null;

        AgentCart cart = null;
        if (cartId != null) {
            if (request.getLineItems() != null && !request.getLineItems().isEmpty()) {
                throw AgentApiException.invalidParams("cart_id 与 line_items 只能二选一", "$.line_items");
            }
            cart = requireActiveCart(cartId);
        }
        BuyerSnapshot buyer = normalizeBuyer(request.getBuyer(), cart);
        List<ResolvedLine> lines = cart != null
                ? resolveCartLines(cart)
                : resolveRequestLines(request.getLineItems());

        long subtotal = 0L;
        for (ResolvedLine line : lines) {
            subtotal += line.lineTotalCents();
        }

        LocalDateTime now = LocalDateTime.now();
        AgentCheckoutSession session = new AgentCheckoutSession();
        session.setId("cs_" + UUID.randomUUID().toString().replace("-", ""));
        session.setStatus(AgentCheckoutStatus.IN_PROGRESS);
        session.setCurrency(currency);
        session.setBuyerId(buyer == null ? null : buyer.id());
        session.setBuyerName(buyer == null ? null : buyer.name());
        session.setBuyerEmail(buyer == null ? null : buyer.email());
        session.setBuyerPhone(buyer == null ? null : buyer.phone());
        session.setCartId(cartId);
        session.setIdempotencyKey(normalizedIdemKey);
        session.setRequestHash(requestHash);
        session.setSubtotalCents(subtotal);
        session.setTotalCents(subtotal); // 无运费/税/折扣：total = subtotal
        session.setExpiresAt(now.plusMinutes(checkoutSessionTtlMinutes));
        session.setCallbackUrl(callbackUrl);
        session.setCallbackStatus(CALLBACK_STATUS_NONE);
        session.setCallbackAttempts(0);
        session.setCreatedAt(now);
        session.setUpdatedAt(now);
        try {
            sessionMapper.insert(session);
        } catch (DuplicateKeyException e) {
            // 并发同键：唯一索引 uk_checkout_session_idem 兜底，锁定读取首个已提交会话
            AgentCheckoutSession existing = normalizedIdemKey == null
                    ? null : findByIdempotencyKey(normalizedIdemKey, true);
            if (existing != null) {
                return replay(existing, requestHash);
            }
            throw e;
        }
        insertItems(session.getId(), lines, now);
        return buildResponse(session);
    }

    /** 查询结算会话：返回 ACP 权威状态；不存在 / 已过期 → 404 SESSION_NOT_FOUND */
    public AgentCheckoutSessionResponse get(String sessionId) {
        AgentCheckoutSession session = StringUtils.hasText(sessionId)
                ? sessionMapper.selectById(sessionId.trim()) : null;
        if (session == null) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_FOUND,
                    "结算会话不存在", "$.id");
        }
        if (AgentCheckoutStatus.isExpired(session, LocalDateTime.now())) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_FOUND,
                    "结算会话不存在或已过期", "$.id");
        }
        return buildResponse(session);
    }

    // ------------------------------------------------------------------
    // 幂等兜底
    // ------------------------------------------------------------------

    private AgentCheckoutSession findByIdempotencyKey(String idempotencyKey, boolean forUpdate) {
        LambdaQueryWrapper<AgentCheckoutSession> wrapper = new LambdaQueryWrapper<AgentCheckoutSession>()
                .eq(AgentCheckoutSession::getIdempotencyKey, idempotencyKey);
        if (forUpdate) {
            wrapper.last("FOR UPDATE");
        }
        return sessionMapper.selectOne(wrapper);
    }

    /** 同键重放：请求指纹一致返回已创建的会话；不一致按协议返回 409（与中间件行为一致） */
    private AgentCheckoutSessionResponse replay(AgentCheckoutSession existing, String requestHash) {
        if (requestHash != null && existing.getRequestHash() != null
                && !requestHash.equals(existing.getRequestHash())) {
            throw new AgentApiException(AgentErrorCode.ORDER_ALREADY_EXISTS,
                    "同一 Idempotency-Key 已用于不同的创建请求", "@header.Idempotency-Key");
        }
        return buildResponse(existing);
    }

    // ------------------------------------------------------------------
    // 请求参数校验与解析
    // ------------------------------------------------------------------

    private String normalizeCurrency(String currency) {
        if (currency == null) {
            return CURRENCY;
        }
        String trimmed = currency.trim();
        if (!CURRENCY.equals(trimmed)) {
            throw AgentApiException.invalidParams("currency 仅支持 CNY", "$.currency");
        }
        return CURRENCY;
    }

    private String normalizeCallbackUrl(String callbackUrl) {
        if (!StringUtils.hasText(callbackUrl)) {
            return null;
        }
        String trimmed = callbackUrl.trim();
        if (trimmed.length() > MAX_CALLBACK_URL_LENGTH
                || !CALLBACK_URL_PATTERN.matcher(trimmed).matches()) {
            throw AgentApiException.invalidParams(
                    "callback_url 必须是合法的 http(s) 地址且不超过 " + MAX_CALLBACK_URL_LENGTH + " 字符",
                    "$.callback_url");
        }
        return trimmed;
    }

    private BuyerSnapshot normalizeBuyer(AgentCheckoutBuyer buyer, AgentCart cart) {
        String id = null;
        String name = null;
        String email = null;
        String phone = null;
        if (buyer != null) {
            id = trimToNull(buyer.getId());
            if (id != null && id.length() > MAX_BUYER_ID_LENGTH) {
                throw AgentApiException.invalidParams(
                        "buyer.id 长度不能超过 " + MAX_BUYER_ID_LENGTH, "$.buyer.id");
            }
            name = trimToNull(buyer.getName());
            if (name != null && name.length() > MAX_BUYER_NAME_LENGTH) {
                throw AgentApiException.invalidParams(
                        "buyer.name 长度不能超过 " + MAX_BUYER_NAME_LENGTH, "$.buyer.name");
            }
            email = normalizeEmail(buyer.getEmail());
            phone = trimToNull(buyer.getPhone());
            if (phone != null && phone.length() > MAX_BUYER_PHONE_LENGTH) {
                throw AgentApiException.invalidParams(
                        "buyer.phone 长度不能超过 " + MAX_BUYER_PHONE_LENGTH, "$.buyer.phone");
            }
        }
        // 关联购物车模式：请求未提供 buyer.email 时继承购物车归属邮箱（与 C 购物车口径一致）
        // C 购物车当前只存 buyer_email，phone 由请求提供，不在此继承。
        if (email == null && cart != null && StringUtils.hasText(cart.getBuyerEmail())) {
            email = cart.getBuyerEmail();
        }
        if (id == null && name == null && email == null && phone == null) {
            return null;
        }
        return new BuyerSnapshot(id, name, email, phone);
    }

    private String normalizeEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return null;
        }
        String trimmed = email.trim();
        if (trimmed.length() > MAX_BUYER_EMAIL_LENGTH || !EMAIL_PATTERN.matcher(trimmed).matches()) {
            throw AgentApiException.invalidParams("buyer.email 格式不正确", "$.buyer.email");
        }
        return trimmed;
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    // ------------------------------------------------------------------
    // 行来源：请求 line_items 或关联购物车 agent_cart
    // ------------------------------------------------------------------

    private AgentCart requireActiveCart(String cartId) {
        AgentCart cart = agentCartMapper.selectById(cartId);
        if (cart == null
                || !CART_STATUS_ACTIVE.equals(cart.getStatus())
                || cart.getExpiresAt() == null
                || !cart.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw new AgentApiException(AgentErrorCode.CART_NOT_FOUND,
                    "购物车不存在或已过期", "$.cart_id");
        }
        return cart;
    }

    private List<ResolvedLine> resolveCartLines(AgentCart cart) {
        List<AgentCartItem> items = agentCartItemMapper.selectList(new LambdaQueryWrapper<AgentCartItem>()
                .eq(AgentCartItem::getCartId, cart.getId())
                .orderByAsc(AgentCartItem::getSortNo));
        if (items.isEmpty()) {
            throw AgentApiException.invalidParams("购物车为空，无法创建结算会话", "$.cart_id");
        }
        List<String> skuCodes = new ArrayList<>(items.size());
        List<Integer> quantities = new ArrayList<>(items.size());
        Set<String> seen = new LinkedHashSet<>();
        for (AgentCartItem item : items) {
            if (item == null || !StringUtils.hasText(item.getSkuCode())) {
                throw AgentApiException.invalidParams("购物车行缺少 SKU 编码", "$.cart_id");
            }
            String skuCode = item.getSkuCode().trim();
            if (!seen.add(skuCode)) {
                throw AgentApiException.invalidParams("购物车中存在重复 SKU：" + skuCode, "$.cart_id");
            }
            int quantity = item.getQuantity() == null ? 0 : item.getQuantity();
            if (quantity < MIN_QUANTITY || quantity > MAX_QUANTITY) {
                throw AgentApiException.invalidParams("购物车行数量越界：" + skuCode, "$.cart_id");
            }
            skuCodes.add(skuCode);
            quantities.add(quantity);
        }
        return buildResolvedLines(skuCodes, quantities, "$.cart_id");
    }

    private List<ResolvedLine> resolveRequestLines(List<AgentCheckoutLineItemInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            throw AgentApiException.invalidParams(
                    "line_items 不能为空（或提供 cart_id 引用购物车）", "$.line_items");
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
                        "line_items 中同一 SKU 不可重复出现：" + skuCode,
                        "$.line_items[" + i + "].id");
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
        return buildResolvedLines(skuCodes, quantities, "$.line_items");
    }

    /**
     * 校验 SKU 可售并解析出快照行：商品数据单一来源为 v_agent_sku_sellable，
     * 单价取当前适用价（分）；不存在/已下架 → PRODUCT_NOT_FOUND。
     */
    private List<ResolvedLine> buildResolvedLines(List<String> skuCodes, List<Integer> quantities,
                                                  String errorParamRoot) {
        Map<String, AgentSkuRow> skuMap = loadSellableSkus(skuCodes);
        List<ResolvedLine> lines = new ArrayList<>(skuCodes.size());
        for (int i = 0; i < skuCodes.size(); i++) {
            String skuCode = skuCodes.get(i);
            AgentSkuRow row = skuMap.get(skuCode);
            if (row == null) {
                String param = "$.line_items".equals(errorParamRoot)
                        ? "$.line_items[" + i + "].id" : errorParamRoot;
                throw new AgentApiException(AgentErrorCode.PRODUCT_NOT_FOUND,
                        "商品不存在或已下架：" + skuCode, param);
            }
            long unitPrice = Math.max(row.getPrice() == null ? 0L : row.getPrice().longValue(), 0L);
            int quantity = quantities.get(i);
            long lineTotal = unitPrice * quantity;
            String name = StringUtils.hasText(row.getName()) ? row.getName() : skuCode;
            lines.add(new ResolvedLine(skuCode, name, unitPrice, quantity, lineTotal, i));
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

    private void insertItems(String sessionId, List<ResolvedLine> lines, LocalDateTime now) {
        for (ResolvedLine line : lines) {
            AgentCheckoutSessionItem item = new AgentCheckoutSessionItem();
            item.setId("csi_" + UUID.randomUUID().toString().replace("-", ""));
            item.setSessionId(sessionId);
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
    }

    // ------------------------------------------------------------------
    // 响应组装：ACP 权威状态
    // ------------------------------------------------------------------

    /** 供 B 的更新/取消与 C 的 complete 复用同一份 ACP 权威状态组装逻辑。 */
    public AgentCheckoutSessionResponse buildResponse(AgentCheckoutSession session) {
        List<AgentCheckoutSessionItem> items = sessionItemMapper.selectList(
                new LambdaQueryWrapper<AgentCheckoutSessionItem>()
                        .eq(AgentCheckoutSessionItem::getSessionId, session.getId())
                        .orderByAsc(AgentCheckoutSessionItem::getSortNo));
        List<AgentCheckoutLineItemResponse> lineItems = new ArrayList<>(items.size());
        for (AgentCheckoutSessionItem item : items) {
            lineItems.add(AgentCheckoutLineItemResponse.builder()
                    .id(item.getSkuCode())
                    .name(item.getSkuName())
                    .quantity(item.getQuantity())
                    .unitPrice(item.getUnitPriceCents())
                    .lineTotal(item.getLineTotalCents())
                    .build());
        }

        List<AgentCheckoutMessage> messages = messageMapper.selectList(
                new LambdaQueryWrapper<AgentCheckoutMessage>()
                        .eq(AgentCheckoutMessage::getSessionId, session.getId())
                        .orderByAsc(AgentCheckoutMessage::getSeq));
        List<AgentCheckoutMessageResponse> messageList = new ArrayList<>(messages.size());
        for (AgentCheckoutMessage message : messages) {
            messageList.add(AgentCheckoutMessageResponse.builder()
                    .id(message.getId())
                    .seq(message.getSeq())
                    .role(message.getRole())
                    .type(message.getType())
                    .content(message.getContent())
                    .param(message.getParam())
                    .createdAt(toUtc(message.getCreatedAt()))
                    .build());
        }

        long subtotal = session.getSubtotalCents() == null ? 0L : session.getSubtotalCents();
        List<AgentCheckoutTotal> totals = List.of(new AgentCheckoutTotal("subtotal", subtotal));

        List<AgentCheckoutLink> links = new ArrayList<>();
        String self = baseUrl() + "/checkout_sessions/" + session.getId();
        links.add(new AgentCheckoutLink("self", self));
        if (AgentCheckoutStatus.IN_PROGRESS.equals(session.getStatus())) {
            links.add(new AgentCheckoutLink("complete", self + "/complete"));
        }

        AgentCheckoutBuyer buyer = null;
        if (StringUtils.hasText(session.getBuyerId())
                || StringUtils.hasText(session.getBuyerName())
                || StringUtils.hasText(session.getBuyerEmail())
                || StringUtils.hasText(session.getBuyerPhone())) {
            buyer = new AgentCheckoutBuyer(session.getBuyerId(), session.getBuyerName(),
                    session.getBuyerEmail(), session.getBuyerPhone());
        }

        AgentCheckoutOrder order = null;
        if (StringUtils.hasText(session.getOrderNo())) {
            String permalink = StringUtils.hasText(session.getOrderPermalinkUrl())
                    ? session.getOrderPermalinkUrl()
                    : baseUrl() + "/buyer/orders";
            order = new AgentCheckoutOrder(session.getOrderNo(), session.getId(), permalink);
        }

        return AgentCheckoutSessionResponse.builder()
                .id(session.getId())
                .status(session.getStatus())
                .currency(session.getCurrency() == null ? CURRENCY : session.getCurrency())
                .lineItems(lineItems)
                .totals(totals)
                .messages(messageList)
                .links(links)
                .buyer(buyer)
                .expiresAt(toUtc(session.getExpiresAt()))
                .order(order)
                .build();
    }

    private String baseUrl() {
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    /** ISO 8601 UTC，如 2026-12-18T12:00:00Z */
    private String toUtc(LocalDateTime local) {
        return local == null ? null : local.atOffset(ZONE).toInstant().toString();
    }

    /** 解析后的快照行（写入用） */
    private record ResolvedLine(String skuCode, String skuName, long unitPriceCents,
                                int quantity, long lineTotalCents, int sortNo) {
    }

    /** 买家快照（Wiki 补充澄清：四字段含 phone） */
    private record BuyerSnapshot(String id, String name, String email, String phone) {
    }
}
