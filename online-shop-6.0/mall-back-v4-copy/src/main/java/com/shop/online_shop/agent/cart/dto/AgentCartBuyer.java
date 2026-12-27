package com.shop.online_shop.agent.cart.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 购物车归属信息：{ "email": "buyer@example.com" }。
 * 只做关联与落库，不做登录鉴权。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AgentCartBuyer {

    private String email;
}
