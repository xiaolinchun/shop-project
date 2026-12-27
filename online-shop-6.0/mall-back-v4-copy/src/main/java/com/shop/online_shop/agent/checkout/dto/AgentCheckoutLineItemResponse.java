package com.shop.online_shop.agent.checkout.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 结算会话响应行（协议 §4.1）：
 * { "id", "name", "quantity", "unit_price", "line_total" }。
 *
 * id 是变体级 SKU 编码（与 feed 的 id 一致）；
 * unit_price / line_total 为创建（或更新）时点快照，单位整数「分」，GET 不重算。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"id", "name", "quantity", "unit_price", "line_total"})
public class AgentCheckoutLineItemResponse {

    /** 变体级 SKU 编码（= feed 的 id） */
    private String id;

    /** 商品名快照 */
    private String name;

    private Integer quantity;

    /** 单价快照（分，整数） */
    @JsonProperty("unit_price")
    private Long unitPrice;

    /** 行小计（分，整数）= unit_price × quantity */
    @JsonProperty("line_total")
    private Long lineTotal;
}
