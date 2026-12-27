package com.shop.online_shop.agent.cart;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.shop.online_shop.agent.AgentApiException;
import com.shop.online_shop.agent.AgentErrorCode;
import com.shop.online_shop.agent.cart.dto.AgentCartAmount;
import com.shop.online_shop.agent.cart.dto.AgentCartBuyer;
import com.shop.online_shop.agent.cart.dto.AgentCartItemInfo;
import com.shop.online_shop.agent.cart.dto.AgentCartLineItemInput;
import com.shop.online_shop.agent.cart.dto.AgentCartLineItemResponse;
import com.shop.online_shop.agent.cart.dto.AgentCartRequest;
import com.shop.online_shop.agent.cart.dto.AgentCartResponse;
import com.shop.online_shop.agent.entity.AgentCart;
import com.shop.online_shop.agent.entity.AgentCartItem;
import com.shop.online_shop.agent.entity.AgentSkuRow;
import com.shop.online_shop.mapper.AgentCartItemMapper;
import com.shop.online_shop.mapper.AgentCartMapper;
import com.shop.online_shop.mapper.AgentSkuMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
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
 * Agent 购物车服务（C · 阶段二）。
 *
 * 口径（A-交付/02-ACP字段对照表.md 第 4 节、03-库存与价格统一口径.md）：
 * · 商品数据一律经 AgentSkuMapper 查 v_agent_sku_sellable，禁止直查 product / 自算价格；
 * · unit_amount 是估算价（实时适用价，分），随查询时点变化，不代表成交价；
 * · Cart 不扣库存、不预占、不触发支付、无状态机；
 * · PUT 全量替换 line_items，任一 SKU 不可售则整单失败，原购物车不变；
 * · 取消后该 id 再访问返回 404 CART_NOT_FOUND。
 */
@Slf4j
@Service
public class AgentCartService {

    private static final ZoneOffset ZONE = ZoneOffset.ofHours(8); // 库内本地时间 = Asia/Shanghai
    private static final String CURRENCY = "CNY";
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_CANCELED = "CANCELED";
    private static final int MIN_QUANTITY = 1;
    private static final int MAX_QUANTITY = 999;
    private static final int MAX_EMAIL_LENGTH = 255;
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    @Resource
    private AgentCartMapper agentCartMapper;

    @Resource
    private AgentCartItemMapper agentCartItemMapper;

    @Resource
    private AgentSkuMapper skuMapper;

    @Value("${app.agent.public-base-url:http://localhost:8080}")
    private String publicBaseUrl;

    @Value("${app.agent.cart-ttl-days:7}")
    private int cartTtlDays;

    /** 创建购物车：line_items 可为空；返回 201 + 完整购物车 */
    @Transactional
    public AgentCartResponse create(AgentCartRequest request) {
        List<AgentCartLineItemInput> inputs = request == null ? null : request.getLineItems();
        String email = request == null || request.getBuyer() == null
                ? null : normalizeEmail(request.getBuyer().getEmail());
        List<ResolvedLine> lines = resolveLines(inputs);

        LocalDateTime now = LocalDateTime.now();
        AgentCart cart = new AgentCart();
        cart.setId("cart_" + UUID.randomUUID().toString().replace("-", ""));
        cart.setBuyerEmail(email);
        cart.setCurrency(CURRENCY);
        cart.setStatus(STATUS_ACTIVE);
        cart.setExpiresAt(now.plusDays(cartTtlDays));
        cart.setCreatedAt(now);
        cart.setUpdatedAt(now);
        agentCartMapper.insert(cart);

        insertLines(cart.getId(), lines, now);
        return buildResponse(cart);
    }

    /** 查询购物车：不存在 / 已取消 / 已过期 → 404 CART_NOT_FOUND */
    public AgentCartResponse get(String cartId) {
        return buildResponse(requireActiveCart(cartId));
    }

    /** 全量替换 line_items（对应 ACP 的「更新购物车」） */
    @Transactional
    public AgentCartResponse replace(String cartId, AgentCartRequest request) {
        if (request == null) {
            throw AgentApiException.invalidParams("请求体不能为空", "$.body");
        }
        AgentCart cart = requireActiveCart(cartId);
        // 先校验邮箱，再做任何写操作：校验失败时无副作用，不依赖事务回滚
        String email = request.getBuyer() == null
                ? cart.getBuyerEmail()
                : normalizeEmail(request.getBuyer().getEmail());
        List<ResolvedLine> lines = resolveLines(request.getLineItems());

        LocalDateTime now = LocalDateTime.now();
        agentCartItemMapper.delete(new LambdaQueryWrapper<AgentCartItem>()
                .eq(AgentCartItem::getCartId, cartId));
        insertLines(cartId, lines, now);

        cart.setBuyerEmail(email);
        cart.setUpdatedAt(now);
        // updateById 默认忽略 null 字段，无法用 email="" 清空买家；改用显式 SET
        agentCartMapper.update(null, new LambdaUpdateWrapper<AgentCart>()
                .eq(AgentCart::getId, cartId)
                .set(AgentCart::getBuyerEmail, email)
                .set(AgentCart::getUpdatedAt, now));

        return buildResponse(cart);
    }

    /** 取消购物车：返回取消前的最终状态；之后该 id 再访问返回 404 */
    @Transactional
    public AgentCartResponse cancel(String cartId) {
        AgentCart cart = requireActiveCart(cartId);
        LocalDateTime now = LocalDateTime.now();
        cart.setStatus(STATUS_CANCELED);
        cart.setUpdatedAt(now);
        agentCartMapper.updateById(cart);
        return buildResponse(cart);
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    private AgentCart requireActiveCart(String cartId) {
        AgentCart cart = cartId == null ? null : agentCartMapper.selectById(cartId);
        if (cart == null
                || !STATUS_ACTIVE.equals(cart.getStatus())
                || cart.getExpiresAt() == null
                || !cart.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw new AgentApiException(AgentErrorCode.CART_NOT_FOUND,
                    "购物车不存在或已过期", "$.id");
        }
        return cart;
    }

    /**
     * 校验请求行并解析出可售 SKU 快照。
     * 任一 SKU 不存在 / 已下架 → PRODUCT_NOT_FOUND，且不写库（由事务保证）。
     */
    private List<ResolvedLine> resolveLines(List<AgentCartLineItemInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> skuCodes = new ArrayList<>(inputs.size());
        List<Integer> quantities = new ArrayList<>(inputs.size());
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < inputs.size(); i++) {
            AgentCartLineItemInput input = inputs.get(i);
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

        Map<String, AgentSkuRow> skuMap = loadSellableSkus(skuCodes);
        List<ResolvedLine> lines = new ArrayList<>(skuCodes.size());
        for (int i = 0; i < skuCodes.size(); i++) {
            String skuCode = skuCodes.get(i);
            AgentSkuRow row = skuMap.get(skuCode);
            if (row == null) {
                throw new AgentApiException(AgentErrorCode.PRODUCT_NOT_FOUND,
                        "商品不存在或已下架：" + skuCode, "$.line_items[" + i + "].id");
            }
            lines.add(new ResolvedLine(skuCode, row.getName(),
                    Math.max(row.getPrice() == null ? 0 : row.getPrice(), 0),
                    quantities.get(i), i));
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

    private void insertLines(String cartId, List<ResolvedLine> lines, LocalDateTime now) {
        for (ResolvedLine line : lines) {
            AgentCartItem item = new AgentCartItem();
            item.setId("li_" + UUID.randomUUID().toString().replace("-", ""));
            item.setCartId(cartId);
            item.setSkuCode(line.skuCode());
            item.setSkuName(line.skuName());
            item.setUnitPriceCents(line.unitPriceCents());
            item.setQuantity(line.quantity());
            item.setSortNo(line.sortNo());
            item.setCreatedAt(now);
            item.setUpdatedAt(now);
            agentCartItemMapper.insert(item);
        }
    }

    /**
     * 组装响应：可售行用实时适用价重新估算；不可售行保留写入时点快照并标记 available=false。
     */
    private AgentCartResponse buildResponse(AgentCart cart) {
        List<AgentCartItem> items = agentCartItemMapper.selectList(
                new LambdaQueryWrapper<AgentCartItem>()
                        .eq(AgentCartItem::getCartId, cart.getId())
                        .orderByAsc(AgentCartItem::getSortNo));

        List<String> skuCodes = new ArrayList<>(items.size());
        for (AgentCartItem item : items) {
            skuCodes.add(item.getSkuCode());
        }
        Map<String, AgentSkuRow> skuMap = loadSellableSkus(skuCodes);

        List<AgentCartLineItemResponse> lineItems = new ArrayList<>(items.size());
        long subtotal = 0L;
        for (AgentCartItem item : items) {
            AgentSkuRow row = skuMap.get(item.getSkuCode());
            boolean available = row != null;
            String name = available ? row.getName() : item.getSkuName();
            long unitAmount = available
                    ? Math.max(row.getPrice() == null ? 0 : row.getPrice(), 0)
                    : Math.max(item.getUnitPriceCents() == null ? 0 : item.getUnitPriceCents(), 0);
            int quantity = item.getQuantity() == null ? 0 : item.getQuantity();
            long lineAmount = unitAmount * quantity;
            subtotal += lineAmount;

            lineItems.add(AgentCartLineItemResponse.builder()
                    .id(item.getId())
                    .item(AgentCartItemInfo.builder()
                            .id(item.getSkuCode())
                            .name(name)
                            .unitAmount(unitAmount)
                            .build())
                    .quantity(quantity)
                    .totals(List.of(new AgentCartAmount("subtotal", lineAmount)))
                    .available(available)
                    .build());
        }

        List<AgentCartAmount> totals = List.of(
                new AgentCartAmount("subtotal", subtotal),
                new AgentCartAmount("total", subtotal));

        return AgentCartResponse.builder()
                .id(cart.getId())
                .lineItems(lineItems)
                .buyer(StringUtils.hasText(cart.getBuyerEmail())
                        ? new AgentCartBuyer(cart.getBuyerEmail()) : null)
                .currency(cart.getCurrency() == null ? CURRENCY : cart.getCurrency())
                .totals(totals)
                .continueUrl(continueUrl(cart.getId()))
                .expiresAt(toUtc(cart.getExpiresAt()))
                .build();
    }

    private String continueUrl(String cartId) {
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/cart/" + cartId;
    }

    private String normalizeEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return null;
        }
        String trimmed = email.trim();
        if (trimmed.length() > MAX_EMAIL_LENGTH || !EMAIL_PATTERN.matcher(trimmed).matches()) {
            throw AgentApiException.invalidParams("buyer.email 格式不正确", "$.buyer.email");
        }
        return trimmed;
    }

    /** ISO 8601 UTC，如 2026-12-14T12:00:00Z */
    private String toUtc(LocalDateTime local) {
        return local == null ? null : local.atOffset(ZONE).toInstant().toString();
    }

    /** 解析后的请求行（写入用） */
    private record ResolvedLine(String skuCode, String skuName, int unitPriceCents,
                                int quantity, int sortNo) {
    }
}
