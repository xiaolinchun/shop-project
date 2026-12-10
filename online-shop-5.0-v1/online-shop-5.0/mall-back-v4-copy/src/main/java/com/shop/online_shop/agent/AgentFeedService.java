package com.shop.online_shop.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.online_shop.agent.dto.AgentFeedResponse;
import com.shop.online_shop.agent.dto.AgentProduct;
import com.shop.online_shop.agent.entity.AgentSkuRow;
import com.shop.online_shop.mapper.AgentSkuMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 商品 feed 服务（B · 阶段一）。
 *
 * 口径（A-交付/02-ACP字段对照表.md 第 3 节）：
 * · 只查 v_agent_sku_sellable（SPU 与 SKU 均为 ONLINE）
 * · stock = 0 仍返回（智能体据此判断缺货）
 * · 排序稳定：published_at DESC, id ASC —— 防翻页重复/遗漏
 * · price 为整数「分」（视图已算好适用价：活动期内活动价，否则发布价）
 * · description 纯文本化（去 HTML 标签）；images 解析为数组；attributes 解析为对象
 * · 时间输出 ISO 8601 UTC（库内为 Asia/Shanghai 本地时间）
 */
@Slf4j
@Service
public class AgentFeedService {

    private static final ZoneOffset ZONE = ZoneOffset.ofHours(8); // 库内本地时间 = Asia/Shanghai

    @Resource
    private AgentSkuMapper agentSkuMapper;

    @Resource
    private ObjectMapper objectMapper;

    public AgentFeedResponse feed(int page, int size) {
        Page<AgentSkuRow> result = agentSkuMapper.selectPage(
                new Page<>(page, size),
                new LambdaQueryWrapper<AgentSkuRow>()
                        .orderByDesc(AgentSkuRow::getPublishedAt)
                        .orderByAsc(AgentSkuRow::getId));

        List<AgentProduct> products = new ArrayList<>();
        for (AgentSkuRow row : result.getRecords()) {
            products.add(toProduct(row));
        }
        return new AgentFeedResponse(page, size, result.getTotal(), products);
    }

    private AgentProduct toProduct(AgentSkuRow row) {
        return AgentProduct.builder()
                .id(row.getId())
                .sku(row.getId()) // 协议可选，输出同值便于对账
                .name(row.getName())
                .price(row.getPrice())
                .stock(row.getStock() == null ? 0 : Math.max(row.getStock(), 0))
                .category(row.getCategory())
                .description(stripHtml(row.getDescription()))
                .images(parseImages(row.getImages()))
                .attributes(parseAttributes(row.getAttributes()))
                .created_at(toUtc(row.getCreatedAt()))
                .updated_at(toUtc(row.getUpdatedAt()))
                .build();
    }

    /** ISO 8601 UTC，如 2026-11-19T10:00:00Z */
    private String toUtc(LocalDateTime local) {
        return local == null ? null : local.atOffset(ZONE).toInstant().toString();
    }

    /** 去掉 HTML 标签，仅保留纯文本（协议要求信息结构化、可被智能体理解） */
    private String stripHtml(String text) {
        if (text == null) {
            return null;
        }
        return text.replaceAll("(?s)<[^>]*>", "").trim();
    }

    private List<String> parseImages(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            List<String> list = objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
            return list == null ? Collections.emptyList() : list;
        } catch (Exception e) {
            log.warn("feed images 解析失败，降级为空数组：{}", e.getMessage());
            return Collections.emptyList();
        }
    }

    private Map<String, Object> parseAttributes(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            Map<String, Object> map = objectMapper.readValue(json,
                    new TypeReference<LinkedHashMap<String, Object>>() {
                    });
            return map == null ? Collections.emptyMap() : map;
        } catch (Exception e) {
            log.warn("feed attributes 解析失败，降级为空对象：{}", e.getMessage());
            return Collections.emptyMap();
        }
    }
}
