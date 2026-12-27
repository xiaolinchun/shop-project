package com.shop.online_shop.agent.checkout.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

/**
 * 创建结算会话请求体（POST /checkout_sessions）。
 *
 * 协议 §4.1：{ buyer, line_items, currency }；
 * 扩展字段（与 C 购物车/平台回调衔接，均可选）：
 *   · cart_id      —— 来源购物车 id：提供时由服务端读取购物车生成 line_items 快照，
 *                     此时不得再传 line_items（二者只能二选一）；
 *   · callback_url —— 平台回调地址，落库供 C 的 webhook 推送使用。
 */
@Data
public class AgentCheckoutSessionRequest {

    /** 买家信息（可选；提供时各字段按规则校验） */
    private AgentCheckoutBuyer buyer;

    /** 结算行（与 cart_id 二选一；数量缺省 1，范围 1~999，同一 SKU 不可重复） */
    @JsonProperty("line_items")
    private List<AgentCheckoutLineItemInput> lineItems;

    /** 币种，仅支持 CNY（省略默认 CNY） */
    private String currency;

    /** 来源购物车 id（扩展字段，可选）；提供时从 agent_cart 读取行并生成快照 */
    @JsonProperty("cart_id")
    private String cartId;

    /** 平台回调地址（扩展字段，可选；必须是 http(s) 地址且 ≤512 字符） */
    @JsonProperty("callback_url")
    private String callbackUrl;
}
