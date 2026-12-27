package com.shop.online_shop.agent.checkout.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 结算完成后生成的订单信息（协议 §4.4，C 的 complete 响应复用本 DTO）：
 * { "id", "checkout_session_id", "permalink_url" }。
 *
 * 会话完成且 C 回填 order_no 后，GET 会话也会带出 order 字段。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"id", "checkout_session_id", "permalink_url"})
public class AgentCheckoutOrder {

    /** Web 商城订单号（orders.order_no） */
    private String id;

    /** 对应结算会话 id */
    @JsonProperty("checkout_session_id")
    private String checkoutSessionId;

    /** 买家回 Web 商城查看订单/支付/物流的地址 */
    @JsonProperty("permalink_url")
    private String permalinkUrl;
}
