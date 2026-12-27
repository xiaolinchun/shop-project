package com.shop.online_shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shop.online_shop.agent.entity.AgentSkuStock;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 阶段三 complete 的 SKU 快照查询（C）。
 *
 * 口径（Wiki《需求与协议 · 补充澄清》）：创建会话不碰库存；complete 按会话行快照的
 * sku_code 定位 product_id，库存校验与直扣由 ProductMapper#deductStock 对 product.stock 完成。
 */
@Mapper
public interface AgentCheckoutStockMapper extends BaseMapper<AgentSkuStock> {

    @Select("SELECT id, product_id, sku_code, stock FROM product_sku WHERE sku_code = #{skuCode}")
    AgentSkuStock selectBySkuCode(@Param("skuCode") String skuCode);
}
