package com.shop.online_shop.agent.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.shop.online_shop.agent.entity.AgentIdempotency;
import com.shop.online_shop.mapper.AgentIdempotencyMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 幂等缓存清理：协议要求缓存保留 ≥ 24h；
 * 本任务每小时删除超过 24h 的记录，防止表无限增长。
 * （主类已开 @EnableScheduling，调度风格与既有 task 包一致。）
 */
@Slf4j
@Component
public class AgentIdempotencyCleanupTask {

    @Resource
    private AgentIdempotencyMapper mapper;

    @Scheduled(fixedDelayString = "${app.task-interval-ms:300000}")
    public void cleanup() {
        int deleted = mapper.delete(new LambdaQueryWrapper<AgentIdempotency>()
                .lt(AgentIdempotency::getCreatedAt, LocalDateTime.now().minusHours(24)));
        if (deleted > 0) {
            log.info("agent_idempotency 清理过期记录 {} 条", deleted);
        }
    }
}
