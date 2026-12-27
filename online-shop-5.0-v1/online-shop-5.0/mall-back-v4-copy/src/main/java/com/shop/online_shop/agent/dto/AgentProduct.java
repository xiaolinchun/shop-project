package com.shop.online_shop.agent.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * feed 单条商品（协议字段，行粒度 = SKU / 变体）。
 * 时间字段由 service 层转成 ISO 8601 UTC 字符串（如 2026-11-19T10:00:00Z），
 * 不走全局 Jackson 的 yyyy-MM-dd HH:mm:ss 格式。
 */
@Data
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"id", "sku", "name", "price", "stock", "category",
        "description", "images", "attributes", "created_at", "updated_at"})
public class AgentProduct {

    /** 变体级全局唯一 id（= sku_code） */
    private String id;

    /** 协议可选，本项目输出与 id 同值便于对账 */
    private String sku;

    /** 商品名 + 规格名，如「iPhone 15 256G 黑色钛金属」 */
    private String name;

    /** 适用价（整数分） */
    private Integer price;

    /** 可卖量 ≥ 0；stock=0 仍返回，智能体据此判断缺货 */
    private Integer stock;

    /** 两级分类全名「一级 / 二级」 */
    private String category;

    /** 纯文本描述（已去 HTML 标签） */
    private String description;

    /** 图片 URL 数组，第一条为主图 */
    private List<String> images;

    /** SKU 固定规格对象，如 {"颜色":"黑","容量":"256GB"} */
    private Map<String, Object> attributes;

    private String created_at;

    private String updated_at;
}
