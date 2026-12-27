package com.shop.online_shop.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 结算会话主表（A · 阶段三基础模型，表 agent_checkout_session）。
 *
 * 会话是结算的权威状态载体：line_items 为创建/更新时点的快照（名称、单价冻结），
 * 金额统一整数「分」；状态枚举见 {@link com.shop.online_shop.agent.checkout.AgentCheckoutStatus}。
 * B 的更新/取消、C 的 complete/回调均在本表基础上扩展，字段口径见
 * A2-交付/04-结算会话表模型与字段映射.md。
 */
@Data
@TableName("agent_checkout_session")
public class AgentCheckoutSession {

    /** 对外 id：cs_xxx（不暴露自增 id） */
    @TableId(type = IdType.INPUT)
    private String id;

    /** ACP 状态：in_progress / completed / canceled；expired 为内部过期终态 */
    private String status;

    /** 固定 CNY */
    private String currency;

    /** 买家标识快照（请求 buyer.id） */
    private String buyerId;

    /** 买家姓名快照（请求 buyer.name） */
    private String buyerName;

    /** 买家邮箱快照（请求 buyer.email；未提供时继承关联购物车） */
    private String buyerEmail;

    /** 买家手机号快照（Wiki 补充澄清：身份锚点，请求 buyer.phone） */
    private String buyerPhone;

    /** 来源购物车 agent_cart.id（逻辑关联，可空） */
    private String cartId;

    /** 创建会话时使用的 Idempotency-Key（业务层兜底幂等 + 审计追溯） */
    private String idempotencyKey;

    /** 创建请求指纹 MD5（与中间件同算法，用于同键异体判定 409） */
    private String requestHash;

    /** 商品小计（分）= Σ 行小计 */
    private Long subtotalCents;

    /** 应付合计（分）；当前无运费/税/折扣，恒等于 subtotalCents */
    private Long totalCents;

    /** 过期时间 = created_at + TTL（默认 60 分钟） */
    private LocalDateTime expiresAt;

    /** 平台回调地址（创建请求 callback_url 扩展字段，可空；C 使用） */
    private String callbackUrl;

    /** 回调状态：NONE / PENDING / SUCCESS / FAILED（A 只写 NONE） */
    private String callbackStatus;

    /** 回调累计尝试次数 */
    private Integer callbackAttempts;

    private LocalDateTime lastCallbackAt;

    private String lastCallbackError;

    /** complete 生成的 Web 订单 orders.id（C 回填） */
    private Integer orderId;

    /** Web 订单号快照（C 回填） */
    private String orderNo;

    /** 买家回 Web 查看订单的地址（C 回填） */
    private String orderPermalinkUrl;

    /** 完成时间（C complete 回填） */
    private LocalDateTime completedAt;

    /** 取消时间（B cancel 回填） */
    private LocalDateTime canceledAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
