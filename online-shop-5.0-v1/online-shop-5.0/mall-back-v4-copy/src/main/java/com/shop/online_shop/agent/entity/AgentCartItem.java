package com.shop.online_shop.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 购物车行（C · 阶段二）。
 *
 * 行价格不是成交价：unitPriceCents / skuName 只是写入时点的快照，
 * 查询时若 SKU 仍可售，一律用 v_agent_sku_sellable 的实时适用价重新估算；
 * 若 SKU 已下架/删除，则保留快照照常返回该行（不得静默删除）。
 */
@Data
@TableName("agent_cart_item")
public class AgentCartItem {

    /** 对外行 id：li_xxx；PUT 全量替换时重新生成 */
    @TableId(type = IdType.INPUT)
    private String id;

    private String cartId;

    /** 变体级 SKU 编码（= feed 的 id） */
    private String skuCode;

    /** 写入时点的商品名快照（SKU 不可售时兜底展示） */
    private String skuName;

    /** 写入时点的估算单价快照（分）；可售时以实时适用价为准 */
    private Integer unitPriceCents;

    /** 数量 1~999 */
    private Integer quantity;

    /** 展示顺序（= 请求中 line_items 的下标） */
    private Integer sortNo;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
