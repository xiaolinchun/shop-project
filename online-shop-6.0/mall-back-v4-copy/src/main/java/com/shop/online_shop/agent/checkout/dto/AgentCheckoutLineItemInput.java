package com.shop.online_shop.agent.checkout.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.shop.online_shop.agent.cart.dto.StrictIntegerDeserializer;
import lombok.Data;

/**
 * 结算会话请求行：{ "id": "P-1-256G-BK", "quantity": 1 }。
 * 行标识字段名是 id（变体级 SKU 编码 = feed 的 id），不是 sku / product_id。
 */
@Data
public class AgentCheckoutLineItemInput {

    /** 变体级 SKU 编码（= feed 的 id） */
    private String id;

    /** 数量 1~999；缺省按 1 处理；非整数（如 1.5）直接 400，不静默截断 */
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer quantity;
}
