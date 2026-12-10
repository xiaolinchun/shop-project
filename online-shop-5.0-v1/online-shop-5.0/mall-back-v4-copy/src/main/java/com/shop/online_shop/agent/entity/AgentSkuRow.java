package com.shop.online_shop.agent.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 只读视图行：v_agent_sku_sellable（A 交付的 Agent 商品数据视图）。
 * 仅映射协议需要输出的列 + 排序列；book_stock / spu_status 等
 * 内部列不映射、不下发（见 A-交付/02-ACP字段对照表.md 第 3 节）。
 */
@Data
@TableName("v_agent_sku_sellable")
public class AgentSkuRow {

    /** 变体级全局唯一 id（= sku_code），如 P-1-256G-BK */
    @TableId
    private String id;

    private String name;

    /** 适用价（分）：活动期内取活动价，否则发布价（视图列 current_price_cents） */
    @TableField("current_price_cents")
    private Integer price;

    /** 可卖量 = 账面库存 − 预占量，视图内已算好，下限 0 */
    private Integer stock;

    /** 两级分类全名「一级 / 二级」 */
    private String category;

    private String description;

    /** JSON 数组字符串：图片 URL 列表 */
    private String images;

    /** JSON 对象字符串：SKU 固定规格 */
    private String attributes;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;

    private LocalDateTime publishedAt;
}
