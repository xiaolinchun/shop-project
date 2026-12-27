package com.shop.online_shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shop.online_shop.agent.entity.AgentSkuRow;
import org.apache.ibatis.annotations.Mapper;

/**
 * Agent 商品 feed 数据访问：只读视图 v_agent_sku_sellable。
 * feed 与购物车（阶段二）共用的取数入口 —— C 侧应复用本 Mapper
 * 或 AgentProductDataService，禁止直查 product 表
 * （A-交付/02-ACP字段对照表.md 第 5 节数据支撑契约）。
 */
@Mapper
public interface AgentSkuMapper extends BaseMapper<AgentSkuRow> {
}
