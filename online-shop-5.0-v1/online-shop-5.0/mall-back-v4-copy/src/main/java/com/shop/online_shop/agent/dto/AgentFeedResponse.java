package com.shop.online_shop.agent.dto;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/**
 * feed 响应外层（协议规定）：{ "page", "size", "total", "products" } —— 不是 list。
 */
@Data
@AllArgsConstructor
@JsonPropertyOrder({"page", "size", "total", "products"})
public class AgentFeedResponse {

    private int page;
    private int size;
    private long total;
    private List<AgentProduct> products;
}
