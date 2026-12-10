package com.shop.online_shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shop.online_shop.agent.entity.AgentCartItem;
import org.apache.ibatis.annotations.Mapper;

/**
 * Agent 购物车行数据访问（C · 阶段二）。
 */
@Mapper
public interface AgentCartItemMapper extends BaseMapper<AgentCartItem> {
}
