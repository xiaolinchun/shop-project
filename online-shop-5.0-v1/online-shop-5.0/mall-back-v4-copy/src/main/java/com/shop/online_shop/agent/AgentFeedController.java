package com.shop.online_shop.agent;

import com.shop.online_shop.agent.dto.AgentFeedResponse;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 阶段一 · 商品 FEED 接口（B）。
 *
 * GET /api/agent/feed?page=1&size=50
 * 鉴权与版本头由 AgentAuthInterceptor 统一校验；
 * 本接口为 GET，不做幂等校验。
 */
@RestController
@RequestMapping("/api/agent")
public class AgentFeedController {

    private static final int DEFAULT_PAGE = 1;
    private static final int DEFAULT_SIZE = 50;
    private static final int MAX_SIZE = 100; // 协议规定上限 100（不是 200）

    @Resource
    private AgentFeedService feedService;

    @GetMapping("/feed")
    public AgentFeedResponse feed(
            @RequestParam(value = "page", defaultValue = "" + DEFAULT_PAGE) int page,
            @RequestParam(value = "size", defaultValue = "" + DEFAULT_SIZE) int size) {
        if (page < 1) {
            throw AgentApiException.invalidParams("page 必须 ≥ 1", "$.page");
        }
        if (size < 1 || size > MAX_SIZE) {
            throw AgentApiException.invalidParams("size 必须在 1~" + MAX_SIZE + " 之间", "$.size");
        }
        return feedService.feed(page, size);
    }
}
