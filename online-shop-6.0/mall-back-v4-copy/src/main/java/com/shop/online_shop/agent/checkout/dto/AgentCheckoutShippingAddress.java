package com.shop.online_shop.agent.checkout.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * complete 请求新增的收货地址（Wiki《需求与协议 · 补充澄清》第二节）。
 *
 * 平台智能体在对话中采集后直接传入，顾客无需跳回 Web 补填。
 * 该字段可选：未提供时订单仍可生成为待支付，但发货前必须补齐有效地址。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"recipient", "phone", "address"})
public class AgentCheckoutShippingAddress {

    /** 收货人（≤64 字符） */
    private String recipient;

    /** 收货手机号（≤32 字符） */
    private String phone;

    /** 完整地址文本（≤255 字符） */
    private String address;
}
