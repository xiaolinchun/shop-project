package com.shop.online_shop.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 商家智能体对话消息（B · 阶段四，表 agent_chat_message）。
 *
 * 与结算会话消息 agent_checkout_message 采用同一套消息语义与字段命名：
 * id / seq / role / type / content / param / created_at；
 * 额外用 product_ids 保存该轮回答涉及的商品 id 列表（JSON 数组字符串）。
 */
@Data
@TableName("agent_chat_message")
public class AgentChatMessage {

    /** 消息 id：cmsg_xxx */
    @TableId(type = IdType.INPUT)
    private String id;

    /** 平台对话 session_id（如 s-123） */
    private String chatSessionId;

    /** 对话内递增序号（从 1 开始） */
    private Integer seq;

    /** user / assistant / system */
    @TableField("message_role")
    private String role;

    /** info / warning / error / order_status */
    @TableField("message_type")
    private String type;

    /** 消息正文（纯文本） */
    private String content;

    /** 回答涉及商品 id 列表（JSON 数组字符串，可空） */
    private String productIds;

    /** 关联参数定位（JSONPath，可空） */
    @TableField("param_path")
    private String param;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
