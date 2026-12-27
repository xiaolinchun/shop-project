package com.shop.online_shop.agent.chat.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

/**
 * 商家智能体上下文：商品 id + 历史对话。
 * 平台探测/第三方调用可能用不同字段名，这里放宽别名，避免因字段名差异被判 400。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AgentChatContext {

    @JsonProperty("product_id")
    @JsonAlias({"productId", "sku_id", "skuId", "id"})
    private String productId;

    @JsonAlias({"messages"})
    private List<AgentChatHistoryMessage> history;
}
