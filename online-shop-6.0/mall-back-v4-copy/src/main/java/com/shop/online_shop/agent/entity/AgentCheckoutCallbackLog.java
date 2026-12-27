package com.shop.online_shop.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 结算会话回调日志（A 提供基础模型，表 agent_checkout_callback_log）。
 *
 * 供 C 的 webhook 推送使用：每次事件一行，payload 留存事件快照供重试原样重发，
 * status + next_retry_at 供定时任务扫描；A 的创建/查询接口只建表不写入。
 */
@Data
@TableName("agent_checkout_callback_log")
public class AgentCheckoutCallbackLog {

    /** 回调记录 id：cb_xxx */
    @TableId(type = IdType.INPUT)
    private String id;

    private String sessionId;

    /** 事件类型：session.created / session.updated / session.completed / session.canceled / order.status_changed */
    private String eventType;

    /** 实际推送地址 */
    private String targetUrl;

    /** 回调请求体 JSON 快照（重试原样重发） */
    private String payload;

    /** PENDING / SUCCESS / FAILED */
    private String status;

    private Integer attempts;

    private Integer maxAttempts;

    private LocalDateTime nextRetryAt;

    private String lastError;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
