package com.shop.online_shop.agent.checkout.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

/**
 * 结算会话更新请求（协议 §4.2）：全量替换 line_items。
 * { "line_items": [ { "id": "P-1002", "quantity": 2 } ] }
 */
@Data
public class AgentCheckoutSessionUpdateRequest {

    /** 全量替换的结算行；必须非空，行结构复用 {@link AgentCheckoutLineItemInput} */
    @JsonProperty("line_items")
    private List<AgentCheckoutLineItemInput> lineItems;
}
