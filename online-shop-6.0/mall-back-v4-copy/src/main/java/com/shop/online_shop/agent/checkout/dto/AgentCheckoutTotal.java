package com.shop.online_shop.agent.checkout.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 结算金额条目（协议 §4.1）：{ "label": "subtotal", "amount": 8900 }。
 * 注意：结算会话用 label（购物车用 type）；amount 为整数「分」。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AgentCheckoutTotal {

    /** 金额标签，当前输出 subtotal（无运费/税/折扣） */
    private String label;

    /** 整数「分」，禁止浮点 */
    private Long amount;
}
