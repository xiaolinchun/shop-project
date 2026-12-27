package com.shop.online_shop.agent.cart.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import lombok.Data;

/**
 * 购物车请求行：{ "id": "P-1-256G-BK", "quantity": 1 }。
 */
@Data
public class AgentCartLineItemInput {

    /** 变体级 SKU 编码（= feed 的 id） */
    private String id;

    /** 数量 1~999；缺省按 1 处理；非整数（如 1.5）直接 400，不静默截断 */
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer quantity;
}
