package com.shop.online_shop.agent.cart.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 购物车行的商品快照：{ "id", "name", "unit_amount" }。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentCartItemInfo {

    @JsonProperty("id")
    private String id;

    private String name;

    /** 估算单价（分）：可售时取实时适用价，不可售时回退写入时点快照 */
    @JsonProperty("unit_amount")
    private Long unitAmount;
}
