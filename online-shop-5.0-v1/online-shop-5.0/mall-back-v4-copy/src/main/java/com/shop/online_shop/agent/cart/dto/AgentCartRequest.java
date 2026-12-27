package com.shop.online_shop.agent.cart.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

/**
 * 购物车写入请求体（POST /carts、PUT /carts/{id} 共用）。
 *
 * 协议要点：行标识字段名是 `id`（变体 id），不是 `sku`；
 * PUT 为 line_items 全量替换；buyer 可选。
 */
@Data
public class AgentCartRequest {

    @JsonProperty("line_items")
    private List<AgentCartLineItemInput> lineItems;

    private AgentCartBuyer buyer;
}
