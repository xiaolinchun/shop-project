package com.shop.online_shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shop.online_shop.agent.entity.AgentCart;
import org.apache.ibatis.annotations.Mapper;

/**
 * Agent 购物车主表数据访问（C · 阶段二）。
 */
@Mapper
public interface AgentCartMapper extends BaseMapper<AgentCart> {
}
