package com.shop.online_shop.agent.checkout.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 结算会话买家信息（请求与响应共用）。
 *
 * 协议 §4.1：buyer = { "id": "buyer-01", "name": "顾客" }；
 * email 为扩展字段（与购物车 buyer.email 对齐，可用于关联 Web 订单买家）。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"id", "name", "email", "phone"})
public class AgentCheckoutBuyer {

    /** 买家标识（≤128 字符） */
    private String id;

    /** 买家姓名（≤128 字符） */
    private String name;

    /** 买家邮箱（扩展字段，合法邮箱且 ≤255 字符；关联购物车时未传则继承购物车邮箱） */
    private String email;

    /** 手机号（Wiki 补充澄清：身份锚点，complete 时用于归属/自动建号，≤64 字符） */
    private String phone;

    /** 兼容 A 会话快照构造（三字段，不含 phone） */
    public AgentCheckoutBuyer(String id, String name, String email) {
        this.id = id;
        this.name = name;
        this.email = email;
    }
}
