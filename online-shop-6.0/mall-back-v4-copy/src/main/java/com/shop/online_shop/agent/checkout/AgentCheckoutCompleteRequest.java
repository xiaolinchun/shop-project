package com.shop.online_shop.agent.checkout;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutBuyer;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutShippingAddress;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * complete 请求体（协议 §4.4 + Wiki《需求与协议 · 补充澄清》）。
 *
 * buyer 主要用于携带 buyer.phone 作为身份锚点（A 的会话创建 DTO 待协商后再统一携带）；
 * shipping_address 为补充澄清新增的可选字段，由智能体在对话中采集后直接传入。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentCheckoutCompleteRequest {

    private AgentCheckoutBuyer buyer;

    /** 收货地址（可选；Wiki 补充澄清 §2） */
    @JsonProperty("shipping_address")
    private AgentCheckoutShippingAddress shippingAddress;
}
