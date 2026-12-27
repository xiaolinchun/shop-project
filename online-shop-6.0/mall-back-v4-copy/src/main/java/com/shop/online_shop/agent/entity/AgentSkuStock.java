package com.shop.online_shop.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * SKU 库存/归属只读映射（C · 阶段三 complete 使用，表 product_sku）。
 *
 * complete 只读取 sku_code 对应的 product_id，并通过条件更新原子扣减 stock；
 * 不重建商品模型、不修改 Web 端库存规则。
 */
@Data
@TableName("product_sku")
public class AgentSkuStock {

    @TableId(type = IdType.INPUT)
    private Integer id;

    private Integer productId;

    private String skuCode;

    private Integer stock;
}
