package com.shop.online_shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shop.online_shop.agent.entity.AgentCheckoutSessionItem;
import org.apache.ibatis.annotations.Mapper;

/**
 * 结算会话行快照数据访问（A · 阶段三基础模型，B/C 复用）。
 */
@Mapper
public interface AgentCheckoutSessionItemMapper extends BaseMapper<AgentCheckoutSessionItem> {
}
