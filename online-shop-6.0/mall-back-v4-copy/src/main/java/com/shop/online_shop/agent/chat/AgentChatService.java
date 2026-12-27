package com.shop.online_shop.agent.chat;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shop.online_shop.agent.AgentApiException;
import com.shop.online_shop.agent.chat.dto.AgentChatContext;
import com.shop.online_shop.agent.chat.dto.AgentChatHistoryMessage;
import com.shop.online_shop.agent.chat.dto.AgentChatRequest;
import com.shop.online_shop.agent.chat.dto.AgentChatResponse;
import com.shop.online_shop.agent.entity.AgentChatMessage;
import com.shop.online_shop.agent.entity.AgentSkuRow;
import com.shop.online_shop.mapper.AgentChatMessageMapper;
import com.shop.online_shop.mapper.AgentSkuMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 商家智能体服务（B · 阶段四）：POST /api/agent/chat。
 *
 * · 商品语料来自 v_agent_sku_sellable（与 feed/购物车/结算同一取数源），按 context.product_id
 *   与问题关键词筛选后拼入系统提示词（LLM + 轻量 RAG）；
 * · 大模型通过 {@link AgentChatModelClient} 调用 DeepSeek（必须配置国产大模型，纯规则不满足验收）；
 * · 对话消息持久化到 agent_chat_message：user 提问与 assistant 回答各一条，seq 从 1 递增，
 *   字段结构与结算会话消息统一（id/seq/role/type/content/param/created_at + product_ids）；
 * · 商家智能体只答疑，不直接下单；下单仍由平台智能体调结算接口完成。
 */
@Slf4j
@Service
public class AgentChatService {

    private static final int MAX_SESSION_ID_LENGTH = 128;
    private static final int MAX_QUESTION_LENGTH = 2000;
    private static final int MAX_CONTENT_LENGTH = 8000;
    private static final int MAX_HISTORY_ITEMS = 12;
    private static final int MAX_CONTEXT_PRODUCTS = 6;
    private static final int MAX_CATALOG_SCAN = 80;
    private static final int MAX_DESCRIPTION_LENGTH = 300;
    private static final String DEFAULT_QUESTION = "你好，请介绍一下你们的商品";

    @Resource
    private AgentSkuMapper skuMapper;

    @Resource
    private AgentChatMessageMapper chatMessageMapper;

    @Resource
    private AgentChatModelClient chatModelClient;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private PlatformTransactionManager transactionManager;

    @Value("${app.agent.merchant-name:第13组·在线商城}")
    private String merchantName;

    /** 问答主流程：校验 → 取历史 → 检索商品 → 调大模型 → 持久化 → 返回 answer/products。 */
    public AgentChatResponse chat(AgentChatRequest request) {
        if (request == null) {
            throw AgentApiException.invalidParams("请求体不能为空", "$.body");
        }
        String sessionId = normalizeSessionId(request.getSessionId());
        String question = normalizeQuestion(request.getQuestion());
        AgentChatContext context = request.getContext();
        String contextProductId = context == null || !StringUtils.hasText(context.getProductId())
                ? null : context.getProductId().trim();
        if (contextProductId != null && contextProductId.length() > 64) {
            log.warn("[agent-chat] context.product_id 超长已截断：{}", contextProductId.length());
            contextProductId = contextProductId.substring(0, 64);
        }

        List<AgentChatMessage> persisted = chatMessageMapper.selectList(
                new LambdaQueryWrapper<AgentChatMessage>()
                        .eq(AgentChatMessage::getChatSessionId, sessionId)
                        .orderByAsc(AgentChatMessage::getSeq));

        // 多轮衔接：上一轮回答涉及的商品（product_ids）作为本轮隐式商品上下文
        List<String> carryProductIds = extractCarryProductIds(persisted);
        List<ResolvedProduct> relevantProducts = resolveProducts(question, contextProductId, carryProductIds);
        String systemPrompt = buildSystemPrompt(relevantProducts);

        List<AgentChatModelMessage> modelMessages = new ArrayList<>();
        modelMessages.add(new AgentChatModelMessage("system", systemPrompt));
        appendHistory(modelMessages, persisted, context);
        modelMessages.add(new AgentChatModelMessage("user", question));

        // 先调用大模型（不占用数据库事务），成功后再成对落库用户提问与助手回答：模型失败时不留下半截对话
        String rawAnswer = chatModelClient.complete(modelMessages);
        if (!StringUtils.hasText(rawAnswer)) {
            throw new AgentApiException(com.shop.online_shop.agent.AgentErrorCode.INTERNAL_ERROR,
                    "商家智能体未返回有效回答", null);
        }
        String trimmedAnswer = rawAnswer.trim();
        final String answer = trimmedAnswer.length() > MAX_CONTENT_LENGTH
                ? trimmedAnswer.substring(0, MAX_CONTENT_LENGTH) : trimmedAnswer;

        List<String> products = resolveAnswerProducts(answer, question, relevantProducts);
        final String productIds = toJson(products);
        final LocalDateTime now = LocalDateTime.now();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            appendChatMessage(sessionId, "user", "info", question, null, now);
            appendChatMessage(sessionId, "assistant", "info", answer, productIds, now);
        });
        return new AgentChatResponse(answer, products);
    }

    private String normalizeSessionId(String sessionId) {
        if (!StringUtils.hasText(sessionId)) {
            // 平台"测试连接"等探测请求可能不带 session_id：自动生成，避免 400 导致连通性检查失败
            String generated = "s-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            log.warn("[agent-chat] 请求未携带 session_id，自动生成 {}", generated);
            return generated;
        }
        String trimmed = sessionId.trim();
        if (trimmed.length() > MAX_SESSION_ID_LENGTH) {
            log.warn("[agent-chat] session_id 超长已截断：{}", trimmed.length());
            return trimmed.substring(0, MAX_SESSION_ID_LENGTH);
        }
        return trimmed;
    }

    private String normalizeQuestion(String question) {
        if (!StringUtils.hasText(question)) {
            // 同上：缺 question 时给默认问候，保证探测器拿到 200 + answer
            log.warn("[agent-chat] 请求未携带 question，使用默认问题");
            return DEFAULT_QUESTION;
        }
        String trimmed = question.trim();
        if (trimmed.length() > MAX_QUESTION_LENGTH) {
            log.warn("[agent-chat] question 超长已截断：{}", trimmed.length());
            return trimmed.substring(0, MAX_QUESTION_LENGTH);
        }
        return trimmed;
    }

    private void appendHistory(List<AgentChatModelMessage> modelMessages,
                               List<AgentChatMessage> persisted,
                               AgentChatContext context) {
        List<AgentChatModelMessage> history = new ArrayList<>();
        if (!persisted.isEmpty()) {
            for (AgentChatMessage message : persisted) {
                if ("user".equals(message.getRole()) || "assistant".equals(message.getRole())) {
                    history.add(new AgentChatModelMessage(message.getRole(), message.getContent()));
                }
            }
        } else if (context != null && context.getHistory() != null) {
            List<AgentChatHistoryMessage> supplied = context.getHistory();
            for (int i = 0; i < supplied.size(); i++) {
                AgentChatHistoryMessage item = supplied.get(i);
                // 历史仅作上下文增强，非法条目跳过而不是整单 400，避免探测器/第三方格式差异导致接口不可用
                if (item == null || !StringUtils.hasText(item.getContent())) {
                    log.warn("[agent-chat] 跳过 context.history[{}]：content 为空", i);
                    continue;
                }
                String role = StringUtils.hasText(item.getRole()) ? item.getRole().trim() : "user";
                if (!"user".equals(role) && !"assistant".equals(role) && !"system".equals(role)) {
                    log.warn("[agent-chat] 跳过 context.history[{}]：role 非法（{}）", i, role);
                    continue;
                }
                String content = item.getContent().trim();
                history.add(new AgentChatModelMessage(role,
                        content.length() > MAX_CONTENT_LENGTH ? content.substring(0, MAX_CONTENT_LENGTH) : content));
            }
        }
        if (history.size() > MAX_HISTORY_ITEMS) {
            history = new ArrayList<>(history.subList(history.size() - MAX_HISTORY_ITEMS, history.size()));
        }
        modelMessages.addAll(history);
    }

    /** 上一轮 assistant 回答涉及的商品 id（JSON 数组），用于续聊时延续商品上下文。 */
    private List<String> extractCarryProductIds(List<AgentChatMessage> persisted) {
        for (int i = persisted.size() - 1; i >= 0; i--) {
            AgentChatMessage message = persisted.get(i);
            if (!"assistant".equals(message.getRole()) || !StringUtils.hasText(message.getProductIds())) {
                continue;
            }
            try {
                JsonNode array = objectMapper.readTree(message.getProductIds());
                if (!array.isArray()) {
                    continue;
                }
                List<String> ids = new ArrayList<>();
                for (JsonNode node : array) {
                    String id = node.asText("");
                    if (StringUtils.hasText(id) && !ids.contains(id) && ids.size() < MAX_CONTEXT_PRODUCTS) {
                        ids.add(id);
                    }
                }
                if (!ids.isEmpty()) {
                    return ids;
                }
            } catch (Exception e) {
                log.warn("[agent-chat] 解析上一轮 product_ids 失败：{}", message.getProductIds());
            }
        }
        return List.of();
    }

    private List<ResolvedProduct> resolveProducts(String question, String contextProductId,
                                                  List<String> carryProductIds) {
        List<AgentSkuRow> catalog = skuMapper.selectList(new LambdaQueryWrapper<AgentSkuRow>()
                .last("LIMIT " + MAX_CATALOG_SCAN));
        Map<String, AgentSkuRow> byId = new LinkedHashMap<>();
        for (AgentSkuRow row : catalog) {
            byId.put(row.getId(), row);
        }
        Set<String> pinnedIds = new LinkedHashSet<>();
        if (contextProductId != null) {
            pinnedIds.add(contextProductId);
        }
        for (String carryId : carryProductIds) {
            if (StringUtils.hasText(carryId)) {
                pinnedIds.add(carryId);
            }
        }
        List<ResolvedProduct> result = new ArrayList<>();
        for (String pinnedId : pinnedIds) {
            if (result.size() >= MAX_CONTEXT_PRODUCTS) {
                break;
            }
            AgentSkuRow row = byId.get(pinnedId);
            if (row == null) {
                row = skuMapper.selectById(pinnedId);
                if (row != null) {
                    byId.putIfAbsent(row.getId(), row);
                }
            }
            if (row != null) {
                result.add(new ResolvedProduct(row, Integer.MAX_VALUE, true));
            }
        }
        List<ResolvedProduct> scored = new ArrayList<>();
        for (AgentSkuRow row : byId.values()) {
            if (pinnedIds.contains(row.getId())) {
                continue;
            }
            int score = scoreProduct(row, question);
            if (score > 0) {
                scored.add(new ResolvedProduct(row, score, false));
            }
        }
        scored.sort(Comparator.comparingInt(ResolvedProduct::score).reversed());
        for (ResolvedProduct product : scored) {
            if (result.size() >= MAX_CONTEXT_PRODUCTS) {
                break;
            }
            result.add(product);
        }
        return result;
    }

    /** 轻量检索：问题字符二元组 + ASCII 词命中商品名/描述/属性/分类即加分。 */
    private int scoreProduct(AgentSkuRow row, String question) {
        String haystack = String.join(" ",
                nullToEmpty(row.getId()), nullToEmpty(row.getName()), nullToEmpty(row.getCategory()),
                nullToEmpty(row.getDescription()), nullToEmpty(row.getAttributes())).toLowerCase(Locale.ROOT);
        String q = question.toLowerCase(Locale.ROOT);
        int score = 0;
        for (int i = 0; i + 2 <= q.length(); i++) {
            String bigram = q.substring(i, i + 2);
            if (bigram.trim().length() < 2) {
                continue;
            }
            if (haystack.contains(bigram)) {
                score++;
            }
        }
        for (String token : q.split("[^a-z0-9]+")) {
            if (token.length() >= 2 && haystack.contains(token)) {
                score += 3;
            }
        }
        return score;
    }

    private String buildSystemPrompt(List<ResolvedProduct> products) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("你是「").append(merchantName).append("」的商家智能体（AI 导购）。\n")
                .append("要求：1) 只依据下面的商品资料与常识回答定制、售后、规格细节等咨询，资料未覆盖时明确说明不确定，不要编造；")
                .append("2) 不直接承诺下单，告知顾客由购物智能体完成结算；3) 回答简洁准确，使用中文。\n");
        if (products.isEmpty()) {
            prompt.append("当前没有检索到相关商品资料。\n");
            return prompt.toString();
        }
        prompt.append("相关商品资料（价格单位：分；1 元 = 100 分）：\n");
        for (ResolvedProduct resolved : products) {
            AgentSkuRow row = resolved.row();
            prompt.append("- id=").append(nullToEmpty(row.getId()))
                    .append(" | 名称=").append(nullToEmpty(row.getName()))
                    .append(" | 价格(分)=").append(row.getPrice() == null ? 0 : row.getPrice())
                    .append(" | 可卖库存=").append(row.getStock() == null ? 0 : row.getStock())
                    .append(" | 分类=").append(nullToEmpty(row.getCategory()))
                    .append(" | 属性=").append(nullToEmpty(row.getAttributes()));
            String description = stripHtml(row.getDescription());
            if (StringUtils.hasText(description)) {
                prompt.append(" | 描述=").append(description.length() > MAX_DESCRIPTION_LENGTH
                        ? description.substring(0, MAX_DESCRIPTION_LENGTH) : description);
            }
            prompt.append('\n');
        }
        return prompt.toString();
    }

    private List<String> resolveAnswerProducts(String answer, String question,
                                               List<ResolvedProduct> relevantProducts) {
        Set<String> result = new LinkedHashSet<>();
        for (ResolvedProduct product : relevantProducts) {
            AgentSkuRow row = product.row();
            String id = row.getId();
            if (!StringUtils.hasText(id)) {
                continue;
            }
            boolean mentioned = product.pinned()
                    || answer.contains(id)
                    || (StringUtils.hasText(row.getName())
                        && (answer.contains(row.getName()) || question.contains(row.getName())));
            if (mentioned) {
                result.add(id);
            }
        }
        return new ArrayList<>(result);
    }

    private void appendChatMessage(String sessionId, String role, String type,
                                   String content, String productIds, LocalDateTime now) {
        AgentChatMessage latest = chatMessageMapper.selectOne(new LambdaQueryWrapper<AgentChatMessage>()
                .eq(AgentChatMessage::getChatSessionId, sessionId)
                .orderByDesc(AgentChatMessage::getSeq)
                .last("LIMIT 1"));
        int nextSeq = latest == null || latest.getSeq() == null ? 1 : latest.getSeq() + 1;
        AgentChatMessage message = new AgentChatMessage();
        message.setId("cmsg_" + UUID.randomUUID().toString().replace("-", ""));
        message.setChatSessionId(sessionId);
        message.setSeq(nextSeq);
        message.setRole(role);
        message.setType(type);
        message.setContent(content);
        message.setProductIds(productIds);
        message.setCreatedAt(now);
        message.setUpdatedAt(now);
        chatMessageMapper.insert(message);
    }

    private String toJson(List<String> products) {
        if (products == null || products.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(products);
        } catch (Exception e) {
            log.warn("[agent-chat] product_ids 序列化失败", e);
            return null;
        }
    }

    private String stripHtml(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        return value.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record ResolvedProduct(AgentSkuRow row, int score, boolean pinned) {
    }
}
