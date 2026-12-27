package com.shop.online_shop.agent.checkout.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 结算会话链接（协议 §4.1）：{ "rel": "self" | "complete", "href": "https://..." }。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AgentCheckoutLink {

    /** 链接关系：self（查询本会话）/ complete（完成下单） */
    private String rel;

    /** 绝对地址，基于 app.agent.public-base-url 拼接 */
    private String href;
}
