package com.shop.online_shop.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 购物车主记录（C · 阶段二）。
 *
 * 与 Web 端 cart_item（按买家账号归属）相互独立：
 * Cart 是「结算前的购物篮」，不扣库存、不预占、不触发支付、无状态机，
 * 仅记录归属邮箱与过期时间（A-交付/02-ACP字段对照表.md 第 4 节）。
 */
@Data
@TableName("agent_cart")
public class AgentCart {

    /** 对外 id：cart_xxx（不暴露数据库自增 id） */
    @TableId(type = IdType.INPUT)
    private String id;

    /** 买家邮箱（可选，原样保存，仅用于关联，不做登录） */
    private String buyerEmail;

    /** 固定 CNY */
    private String currency;

    /** ACTIVE / CANCELED */
    private String status;

    /** 过期时间（创建时间 + TTL，默认 7 天）；过期后按 404 处理 */
    private LocalDateTime expiresAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
