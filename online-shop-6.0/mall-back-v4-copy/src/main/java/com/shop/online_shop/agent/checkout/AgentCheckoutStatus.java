package com.shop.online_shop.agent.checkout;

import com.shop.online_shop.agent.entity.AgentCheckoutSession;

import java.time.LocalDateTime;

/**
 * 结算会话状态常量与过期判定（A · 阶段三基础模型，供 B/C/D 对齐）。
 *
 * 对外状态（ACP 协议第 5 节，响应 status 字段）：
 *   in_progress ──complete──▶ completed
 *         └────────cancel────▶ canceled
 * expired 是内部过期终态：in_progress 且 expires_at <= now 即视为过期，
 * 读取时惰性判定（与 C 购物车口径一致，不主动改写 status），
 * 对外不返回 expired，过期会话按 404 SESSION_NOT_FOUND 处理。
 */
public final class AgentCheckoutStatus {

    private AgentCheckoutStatus() {
    }

    /** 进行中（ACP 对外状态） */
    public static final String IN_PROGRESS = "in_progress";
    /** 已完成并生成订单（ACP 对外状态，C complete 写入） */
    public static final String COMPLETED = "completed";
    /** 已取消（ACP 对外状态，B cancel 写入；注意是 canceled 单 l，不是 cancelled） */
    public static final String CANCELED = "canceled";
    /** 已过期（内部终态，不对外返回；读取时按 404 SESSION_NOT_FOUND 处理） */
    public static final String EXPIRED = "expired";

    /** 是否终态（已完成 / 已取消 / 已过期） */
    public static boolean isTerminal(String status) {
        return COMPLETED.equals(status) || CANCELED.equals(status) || EXPIRED.equals(status);
    }

    /** 会话是否已过期：status=expired，或 status=in_progress 且 expires_at <= now */
    public static boolean isExpired(AgentCheckoutSession session, LocalDateTime now) {
        if (session == null) {
            return false;
        }
        if (EXPIRED.equals(session.getStatus())) {
            return true;
        }
        return IN_PROGRESS.equals(session.getStatus())
                && session.getExpiresAt() != null
                && !session.getExpiresAt().isAfter(now);
    }
}
