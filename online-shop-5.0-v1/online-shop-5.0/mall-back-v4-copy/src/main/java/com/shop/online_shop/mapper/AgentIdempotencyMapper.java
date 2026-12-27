package com.shop.online_shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shop.online_shop.agent.entity.AgentIdempotency;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AgentIdempotencyMapper extends BaseMapper<AgentIdempotency> {
}
