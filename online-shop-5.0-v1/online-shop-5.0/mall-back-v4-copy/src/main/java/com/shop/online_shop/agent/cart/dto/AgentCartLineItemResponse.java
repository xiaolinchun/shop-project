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
 * 购物车响应行（A-交付/02-ACP字段对照表.md 4.2）。
 *
 * `available` 是附加的可用性标记（协议无固定字段）：
 * 加购后商品下架/删除时该行为 false，但行本身照常返回，不静默删除。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"id", "item", "quantity", "totals", "available"})
public class AgentCartLineItemResponse {

    /** 行 id：li_xxx */
    private String id;

    private AgentCartItemInfo item;

    private Integer quantity;

    private List<AgentCartAmount> totals;

    /** 商品当前是否仍可售（附加字段） */
    private Boolean available;
}
