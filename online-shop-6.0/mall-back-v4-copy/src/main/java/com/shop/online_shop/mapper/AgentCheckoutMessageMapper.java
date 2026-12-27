package com.shop.online_shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shop.online_shop.agent.entity.AgentCheckoutMessage;
import org.apache.ibatis.annotations.Mapper;

/**
 * 结算会话消息数据访问（A 建表、GET 读取；B 追加/更新）。
 */
@Mapper
public interface AgentCheckoutMessageMapper extends BaseMapper<AgentCheckoutMessage> {
}
