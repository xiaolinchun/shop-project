package com.shop.online_shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shop.online_shop.agent.entity.AgentChatMessage;
import org.apache.ibatis.annotations.Mapper;

/**
 * 商家智能体对话消息数据访问（B · 阶段四，表 agent_chat_message）。
 */
@Mapper
public interface AgentChatMessageMapper extends BaseMapper<AgentChatMessage> {
}
