package com.shop.online_shop.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 结算会话消息（A · 阶段三基础模型，表 agent_checkout_message）。
 *
 * 协议响应 messages[] 的数据来源：A 的 GET 只读（创建后为空数组），
 * 消息追加/更新由 B 实现（阶段 3 消息流 / 阶段 4 对话持久化）。
 * 约束：(session_id, seq) 唯一，seq 在会话内从 1 递增。
 */
@Data
@TableName("agent_checkout_message")
public class AgentCheckoutMessage {

    /** 消息 id：msg_xxx */
    @TableId(type = IdType.INPUT)
    private String id;

    private String sessionId;

    /** 会话内递增序号（从 1 开始） */
    private Integer seq;

    /** 消息角色：user / assistant / system */
    @TableField("message_role")
    private String role;

    /** 消息类型：info / warning / error */
    @TableField("message_type")
    private String type;

    /** 消息正文（纯文本） */
    private String content;

    /** 关联参数定位（JSONPath，如 $.line_items[0]），可空 */
    @TableField("param_path")
    private String param;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
