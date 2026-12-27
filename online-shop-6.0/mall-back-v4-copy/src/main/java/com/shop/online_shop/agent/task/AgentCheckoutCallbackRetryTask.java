package com.shop.online_shop.agent.task;

import com.shop.online_shop.agent.checkout.AgentCheckoutCallbackService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 回调重试定时任务（C · 阶段四）。
 *
 * 扫描 agent_checkout_callback_log 中 PENDING 且到期的记录，原样重发 payload；
 * 失败次数与下次重试时间由 AgentCheckoutCallbackService 维护。
 */
@Slf4j
@Component
public class AgentCheckoutCallbackRetryTask {

    @Resource
    private AgentCheckoutCallbackService callbackService;

    @Scheduled(initialDelayString = "${app.agent.callback-retry-ms:60000}",
            fixedDelayString = "${app.agent.callback-retry-ms:60000}")
    public void retry() {
        try {
            int count = callbackService.retryPending(20);
            if (count > 0) {
                log.info("[agent-callback] 本轮重试回调 {} 条", count);
            }
        } catch (Exception e) {
            log.warn("[agent-callback] 回调重试任务异常", e);
        }
    }
}
