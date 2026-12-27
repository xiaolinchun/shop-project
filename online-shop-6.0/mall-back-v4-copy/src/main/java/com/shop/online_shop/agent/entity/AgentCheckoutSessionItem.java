package com.shop.online_shop.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 结算会话行快照（A · 阶段三基础模型，表 agent_checkout_session_item）。
 *
 * 快照口径：sku_name / unit_price_cents 在创建（或 B 更新）时写入后冻结，
 * GET 会话不重新取价；unit_price_cents / line_total_cents 单位均为「分」。
 */
@Data
@TableName("agent_checkout_session_item")
public class AgentCheckoutSessionItem {

    /** 内部行主键：csi_xxx（不下发；协议 line_items[].id 是 sku_code） */
    @TableId(type = IdType.INPUT)
    private String id;

    private String sessionId;

    /** 变体级 SKU 编码（= feed 的 id = 协议 line_items[].id） */
    private String skuCode;

    /** 商品名快照 */
    private String skuName;

    /** 成交单价快照（分） */
    private Long unitPriceCents;

    /** 数量 1~999 */
    private Integer quantity;

    /** 行小计（分）= unit_price_cents × quantity */
    private Long lineTotalCents;

    /** 展示顺序（= 请求 line_items 下标） */
    private Integer sortNo;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
