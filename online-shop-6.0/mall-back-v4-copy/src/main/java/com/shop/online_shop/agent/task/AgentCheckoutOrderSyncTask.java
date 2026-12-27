package com.shop.online_shop.agent.task;

import com.shop.online_shop.agent.checkout.AgentCheckoutOrderSyncService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 订单状态反向同步定时任务（C · 阶段四）。
 *
 * 扫描已完成会话，比较 Web 订单状态与会话内最近一条 order_status 消息；
 * 有变化时追加消息并触发 order.status_changed 回调。
 */
@Slf4j
@Component
public class AgentCheckoutOrderSyncTask {

    @Resource
    private AgentCheckoutOrderSyncService orderSyncService;

    @Scheduled(initialDelayString = "${app.agent.order-sync-ms:60000}",
            fixedDelayString = "${app.agent.order-sync-ms:60000}")
    public void sync() {
        try {
            int changed = orderSyncService.syncAll();
            if (changed > 0) {
                log.info("[agent-order-sync] 本轮同步订单状态 {} 条", changed);
            }
        } catch (Exception e) {
            log.warn("[agent-order-sync] 订单状态同步任务异常", e);
        }
    }
}
