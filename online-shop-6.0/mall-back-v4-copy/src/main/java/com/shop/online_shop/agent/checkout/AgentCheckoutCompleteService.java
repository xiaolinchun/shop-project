package com.shop.online_shop.agent.checkout;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.shop.online_shop.agent.AgentApiException;
import com.shop.online_shop.agent.AgentErrorCode;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutSessionResponse;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutShippingAddress;
import com.shop.online_shop.agent.entity.AgentCheckoutSession;
import com.shop.online_shop.agent.entity.AgentCheckoutSessionItem;
import com.shop.online_shop.agent.entity.AgentSkuStock;
import com.shop.online_shop.entity.BuyerAccount;
import com.shop.online_shop.entity.Order;
import com.shop.online_shop.entity.OrderItem;
import com.shop.online_shop.enums.OrderStatus;
import com.shop.online_shop.mapper.AgentCheckoutSessionItemMapper;
import com.shop.online_shop.mapper.AgentCheckoutSessionMapper;
import com.shop.online_shop.mapper.AgentCheckoutStockMapper;
import com.shop.online_shop.mapper.BuyerAccountMapper;
import com.shop.online_shop.mapper.OrderItemMapper;
import com.shop.online_shop.mapper.OrderMapper;
import com.shop.online_shop.mapper.ProductMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * complete 下单（C · 阶段三核心）。
 *
 * 口径（A2-交付/04 §11.3 + 接入协议 §4.4）：
 * · 以 agent_checkout_session_item 快照为唯一商品/金额来源，不重新取价；
 * · 按 SKU 快照定位商品，原子扣减 product.stock（Wiki 补充澄清：直扣、不用 reserved_stock），
 *   影响行数 0 → 409 STOCK_NOT_ENOUGH，整单失败且会话保持 in_progress；
 * · 手机号已注册则订单归属该账号，未注册则自动建号；shipping_address 写入订单地址；
 * · 生成与 Web 端兼容的 orders + order_item，状态 PENDING_PAYMENT（买家回 Web 支付）；
 * · 回填会话 completed / order_* / completed_at；同一会话重复 complete 直接返回权威状态；
 * · 事务提交后再触发 session.completed 回调，回调失败不影响下单。
 */
@Slf4j
@Service
public class AgentCheckoutCompleteService {

    private static final ZoneOffset ZONE = ZoneOffset.ofHours(8);
    private static final String DEFAULT_ADDRESS_DETAIL = "Agent 结算订单";
    private static final String DEFAULT_PROVIDER = "线上";
    private static final int MAX_PHONE_LENGTH = 64;
    private static final int MAX_RECIPIENT_LENGTH = 64;
    private static final int MAX_ADDRESS_PHONE_LENGTH = 32;
    private static final int MAX_ADDRESS_LENGTH = 255;

    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    @Resource
    private AgentCheckoutSessionMapper sessionMapper;

    @Resource
    private AgentCheckoutSessionItemMapper sessionItemMapper;

    @Resource
    private AgentCheckoutStockMapper stockMapper;

    @Resource
    private ProductMapper productMapper;

    @Resource
    private OrderMapper orderMapper;

    @Resource
    private OrderItemMapper orderItemMapper;

    @Resource
    private BuyerAccountMapper buyerAccountMapper;

    @Resource
    private AgentCheckoutSessionService checkoutSessionService;

    @Resource
    private AgentCheckoutCallbackService callbackService;

    @Value("${app.agent.public-base-url:http://localhost:8080}")
    private String publicBaseUrl;

    /** POST /checkout_sessions/{id}/complete：200 + 权威状态（含 order）。 */
    @Transactional
    public AgentCheckoutSessionResponse complete(String sessionId, AgentCheckoutCompleteRequest request) {
        AgentCheckoutSession session = StringUtils.hasText(sessionId)
                ? sessionMapper.selectById(sessionId.trim()) : null;
        if (session == null || AgentCheckoutStatus.isExpired(session, LocalDateTime.now())) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_FOUND,
                    "结算会话不存在或已过期", "$.id");
        }
        // 不同幂等键重复 complete：已完成的会话直接返回权威状态，不重复建单/扣库存
        if (AgentCheckoutStatus.COMPLETED.equals(session.getStatus())) {
            return checkoutSessionService.buildResponse(session);
        }
        if (!AgentCheckoutStatus.IN_PROGRESS.equals(session.getStatus())) {
            throw AgentApiException.invalidParams("结算会话当前状态不能完成下单", "$.id");
        }

        List<AgentCheckoutSessionItem> items = sessionItemMapper.selectList(
                new LambdaQueryWrapper<AgentCheckoutSessionItem>()
                        .eq(AgentCheckoutSessionItem::getSessionId, session.getId())
                        .orderByAsc(AgentCheckoutSessionItem::getSortNo));
        if (items == null || items.isEmpty()) {
            throw AgentApiException.invalidParams("结算会话没有商品快照，无法完成下单", "$.line_items");
        }

        // A2 会话快照已携带 buyer_phone（Wiki 补充澄清）；优先用快照，complete 请求 phone 仅作兼容回退
        String buyerPhone = trimToNull(session.getBuyerPhone());
        if (!StringUtils.hasText(buyerPhone) && request != null && request.getBuyer() != null) {
            buyerPhone = trimToNull(request.getBuyer().getPhone());
        }
        if (buyerPhone != null && buyerPhone.length() > MAX_PHONE_LENGTH) {
            throw AgentApiException.invalidParams(
                    "buyer.phone 长度不能超过 " + MAX_PHONE_LENGTH, "$.buyer.phone");
        }
        AgentCheckoutShippingAddress shippingAddress = request == null ? null : request.getShippingAddress();
        BuyerAccount buyer = resolveBuyer(buyerPhone, session);
        LocalDateTime now = LocalDateTime.now();

        // 1) 原子扣减库存：任一行失败，事务整体回滚
        for (int i = 0; i < items.size(); i++) {
            AgentCheckoutSessionItem item = items.get(i);
            String skuCode = item.getSkuCode();
            int quantity = item.getQuantity() == null ? 0 : item.getQuantity();
            AgentSkuStock stock = StringUtils.hasText(skuCode) ? stockMapper.selectBySkuCode(skuCode) : null;
            if (stock == null) {
                throw new AgentApiException(AgentErrorCode.PRODUCT_NOT_FOUND,
                        "商品 " + skuCode + " 不存在或已下架", "$.line_items[" + i + "].id");
            }
            int rows = productMapper.deductStock(stock.getProductId(), quantity);
            if (rows == 0) {
                throw new AgentApiException(AgentErrorCode.STOCK_NOT_ENOUGH,
                        "商品 " + skuCode + " 库存不足", "$.line_items[" + i + "].quantity");
            }
        }

        // 2) 生成 Web 订单（金额分转元，明细名将 SKU 快照写入 product_name）
        Order order = new Order();
        order.setOrderNo(generateOrderNo());
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        long totalCents = session.getTotalCents() == null ? 0L : session.getTotalCents();
        order.setTotalAmount(BigDecimal.valueOf(totalCents, 2));
        order.setBuyerAccountId(buyer.getId());
        if (shippingAddress != null) {
            order.setAddressName(requireText(shippingAddress.getRecipient(),
                    "$.shipping_address.recipient", MAX_RECIPIENT_LENGTH));
            order.setAddressPhone(requireText(shippingAddress.getPhone(),
                    "$.shipping_address.phone", MAX_ADDRESS_PHONE_LENGTH));
            order.setAddressProvince(DEFAULT_PROVIDER);
            order.setAddressCity(DEFAULT_PROVIDER);
            order.setAddressDistrict(DEFAULT_PROVIDER);
            order.setAddressDetail(requireText(shippingAddress.getAddress(),
                    "$.shipping_address.address", MAX_ADDRESS_LENGTH));
        } else {
            order.setAddressName(StringUtils.hasText(session.getBuyerName())
                    ? session.getBuyerName() : buyer.getUsername());
            order.setAddressPhone(StringUtils.hasText(buyer.getPhone())
                    ? buyer.getPhone() : "00000000000");
            order.setAddressProvince(DEFAULT_PROVIDER);
            order.setAddressCity(DEFAULT_PROVIDER);
            order.setAddressDistrict(DEFAULT_PROVIDER);
            order.setAddressDetail(StringUtils.hasText(buyer.getDefaultTradeLocation())
                    ? buyer.getDefaultTradeLocation() : DEFAULT_ADDRESS_DETAIL);
        }
        order.setCreatedAt(now);
        order.setUpdatedAt(now);
        orderMapper.insert(order);

        for (AgentCheckoutSessionItem item : items) {
            AgentSkuStock stock = stockMapper.selectBySkuCode(item.getSkuCode());
            OrderItem orderItem = new OrderItem();
            orderItem.setOrderId(order.getId());
            orderItem.setProductId(stock.getProductId());
            orderItem.setProductName(item.getSkuName());
            long unitCents = item.getUnitPriceCents() == null ? 0L : item.getUnitPriceCents();
            orderItem.setUnitPrice(BigDecimal.valueOf(unitCents, 2));
            orderItem.setQuantity(item.getQuantity());
            orderItemMapper.insert(orderItem);
        }

        // 3) 回填会话权威状态
        session.setStatus(AgentCheckoutStatus.COMPLETED);
        session.setOrderId(order.getId());
        session.setOrderNo(order.getOrderNo());
        session.setOrderPermalinkUrl(baseUrl() + "/buyer/orders/" + order.getOrderNo());
        session.setCompletedAt(now);
        session.setUpdatedAt(now);
        sessionMapper.updateById(session);

        AgentCheckoutSessionResponse response = checkoutSessionService.buildResponse(session);

        // 4) 提交后回调：失败只记日志，不回滚 complete
        Map<String, Object> callbackData = new LinkedHashMap<>();
        callbackData.put("session", response);
        Map<String, Object> orderInfo = new LinkedHashMap<>();
        orderInfo.put("id", order.getOrderNo());
        orderInfo.put("status", order.getStatus().getCode());
        callbackData.put("order", orderInfo);
        afterCommit(() -> callbackService.enqueue(session.getId(), "session.completed", callbackData));

        return response;
    }

    private BuyerAccount resolveBuyer(String phone, AgentCheckoutSession session) {
        if (StringUtils.hasText(phone)) {
            BuyerAccount matched = selectByPhone(phone);
            if (matched != null) {
                return matched;
            }
            BuyerAccount created = new BuyerAccount();
            created.setUsername(phone);
            created.setPhone(phone);
            created.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
            created.setCreatedAt(LocalDateTime.now());
            try {
                buyerAccountMapper.insert(created);
                return created;
            } catch (DuplicateKeyException e) {
                matched = selectByPhone(phone);
                if (matched != null) {
                    return matched;
                }
                throw AgentApiException.invalidParams("手机号对应的买家账号冲突", "$.buyer.phone");
            }
        }

        LambdaQueryWrapper<BuyerAccount> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(session.getBuyerEmail())) {
            String email = session.getBuyerEmail().trim();
            wrapper.eq(BuyerAccount::getUsername, email);
            BuyerAccount matched = buyerAccountMapper.selectOne(wrapper);
            if (matched != null) {
                return matched;
            }
            String localPart = email.contains("@") ? email.substring(0, email.indexOf('@')) : email;
            if (StringUtils.hasText(localPart)) {
                wrapper.clear();
                wrapper.eq(BuyerAccount::getUsername, localPart);
                matched = buyerAccountMapper.selectOne(wrapper);
                if (matched != null) {
                    return matched;
                }
            }
        }
        if (StringUtils.hasText(session.getBuyerId())) {
            try {
                BuyerAccount matched = buyerAccountMapper.selectById(Integer.parseInt(session.getBuyerId().trim()));
                if (matched != null) {
                    return matched;
                }
            } catch (NumberFormatException ignored) {
                // 非数字 buyer.id 不参与匹配
            }
        }
        throw AgentApiException.invalidParams("未找到可关联的商城买家账户", "$.buyer");
    }

    private BuyerAccount selectByPhone(String phone) {
        LambdaQueryWrapper<BuyerAccount> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(BuyerAccount::getPhone, phone);
        return buyerAccountMapper.selectOne(wrapper);
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String requireText(String value, String param, int maxLength) {
        String text = trimToNull(value);
        if (text == null || text.length() > maxLength) {
            throw AgentApiException.invalidParams(param + " 不能为空且长度不能超过 " + maxLength, param);
        }
        return text;
    }

    private String generateOrderNo() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        return LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + "-" + suffix;
    }

    private String baseUrl() {
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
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
}
