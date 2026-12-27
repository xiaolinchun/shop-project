package com.shop.online_shop.agent.cart.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 购物车响应（创建 201 / 查询 200 / 更新 200 / 取消 200）。
 *
 * 无 status 字段（协议约定）；取消后再访问该 id 返回 404 CART_NOT_FOUND。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"id", "line_items", "buyer", "currency", "totals", "continue_url", "expires_at"})
public class AgentCartResponse {

    private String id;

    @JsonProperty("line_items")
    private List<AgentCartLineItemResponse> lineItems;

    private AgentCartBuyer buyer;

    /** 固定 CNY */
    private String currency;

    private List<AgentCartAmount> totals;

    @JsonProperty("continue_url")
    private String continueUrl;

    /** ISO 8601 UTC */
    @JsonProperty("expires_at")
    private String expiresAt;
}
