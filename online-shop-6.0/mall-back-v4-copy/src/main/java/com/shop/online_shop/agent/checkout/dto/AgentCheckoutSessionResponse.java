package com.shop.online_shop.agent.checkout.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 结算会话权威状态响应（POST 创建 201 / GET 查询 200；B 的更新/取消、C 的 complete 复用本 DTO）。
 *
 * 协议 §4.1 字段：id, status, currency, line_items, totals, messages, links；
 * 扩展字段（NON_NULL，有值才输出）：
 *   · buyer      —— 请求提供的买家快照（含关联购物车继承的邮箱）；
 *   · expires_at —— 会话过期时间（ISO 8601 UTC，便于智能体在过期前推进）；
 *   · order      —— 仅 completed 且 C 已回填订单时输出（协议 §4.4）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"id", "status", "currency", "line_items", "totals", "messages", "links",
        "buyer", "expires_at", "order"})
public class AgentCheckoutSessionResponse {

    /** 会话 id：cs_xxx */
    private String id;

    /** ACP 状态：in_progress / completed / canceled */
    private String status;

    /** 固定 CNY */
    private String currency;

    @JsonProperty("line_items")
    private List<AgentCheckoutLineItemResponse> lineItems;

    /** 金额条目：[ { "label": "subtotal", "amount": ... } ]（整数分） */
    private List<AgentCheckoutTotal> totals;

    /** 会话消息（始终输出数组，创建后为 []） */
    private List<AgentCheckoutMessageResponse> messages;

    /** 链接列表：self 始终存在；in_progress 时追加 complete */
    private List<AgentCheckoutLink> links;

    /** 买家快照（扩展字段，可空） */
    private AgentCheckoutBuyer buyer;

    /** 过期时间 ISO 8601 UTC（扩展字段） */
    @JsonProperty("expires_at")
    private String expiresAt;

    /** 订单信息（扩展字段，completed 且 C 回填后存在） */
    private AgentCheckoutOrder order;
}
