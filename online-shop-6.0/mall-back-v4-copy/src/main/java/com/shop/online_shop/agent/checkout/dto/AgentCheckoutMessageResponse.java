package com.shop.online_shop.agent.checkout.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 结算会话消息（协议 messages[] 元素，A 定义的基础结构，B 的消息流沿用）。
 *
 * { "id", "seq", "role", "type", "content", "param", "created_at" }
 * 创建后 messages 为空数组；消息追加/更新由 B 负责，GET 按 seq 升序返回。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"id", "seq", "role", "type", "content", "param", "created_at"})
public class AgentCheckoutMessageResponse {

    /** 消息 id：msg_xxx */
    private String id;

    /** 会话内递增序号（从 1 开始） */
    private Integer seq;

    /** 消息角色：user / assistant / system */
    private String role;

    /** 消息类型：info / warning / error */
    private String type;

    /** 消息正文（纯文本） */
    private String content;

    /** 关联参数定位（JSONPath，如 $.line_items[0]），无则省略 */
    private String param;

    /** ISO 8601 UTC */
    @JsonProperty("created_at")
    private String createdAt;
}
