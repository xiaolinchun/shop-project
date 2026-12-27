package com.shop.online_shop.agent.middleware;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.shop.online_shop.agent.entity.AgentIdempotency;
import com.shop.online_shop.mapper.AgentIdempotencyMapper;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 幂等缓存存取（表 agent_idempotency，保留 ≥ 24h）。
 */
@Service
public class AgentIdempotencyStore {

    @Resource
    private AgentIdempotencyMapper mapper;

    /** 查缓存：命中返回首次响应记录，未命中返回 null */
    public AgentIdempotency find(String idemKey, String endpoint) {
        return mapper.selectOne(new LambdaQueryWrapper<AgentIdempotency>()
                .eq(AgentIdempotency::getIdemKey, idemKey)
                .eq(AgentIdempotency::getEndpoint, endpoint));
    }

    /** 落库首个响应；并发撞键时忽略（首个写入者胜出，与协议语义一致） */
    public void store(String idemKey, String endpoint, String requestHash,
                      int responseCode, String responseBody) {
        AgentIdempotency record = new AgentIdempotency();
        record.setIdemKey(idemKey);
        record.setEndpoint(endpoint);
        record.setRequestHash(requestHash);
        record.setResponseCode(responseCode);
        record.setResponseBody(responseBody);
        record.setCreatedAt(LocalDateTime.now());
        try {
            mapper.insert(record);
        } catch (DuplicateKeyException ignored) {
            // 同 key 并发：首个响应已入库，放弃本次写入
        }
    }
}
