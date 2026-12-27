package com.shop.online_shop.agent.cart.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 金额条目：{ "type": "subtotal" | "total", "amount": 599900 }，amount 为整数「分」。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AgentCartAmount {

    private String type;

    /** 整数「分」，禁止浮点 */
    private Long amount;
}
