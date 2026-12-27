package com.shop.online_shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shop.online_shop.agent.entity.AgentCheckoutCallbackLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * 结算会话回调日志数据访问（A 提供基础模型，C 的 webhook 模块使用）。
 */
@Mapper
public interface AgentCheckoutCallbackLogMapper extends BaseMapper<AgentCheckoutCallbackLog> {
}
