package com.shop.online_shop.agent.cart;

import com.shop.online_shop.agent.cart.dto.AgentCartRequest;
import com.shop.online_shop.agent.cart.dto.AgentCartResponse;
import jakarta.annotation.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 阶段二 · 购物车 CART 四个端点（C）。
 *
 * POST   /carts               创建（201）
 * GET    /carts/{id}          查询（200）
 * PUT    /carts/{id}          全量替换 line_items（200）
 * POST   /carts/{id}/cancel   取消（200，返回取消前最终状态）
 *
 * 鉴权（Bearer Key）、版本头（API-Version）、幂等（POST 必带 Idempotency-Key）
 * 全部由 B 的 AgentWebConfig + 中间件统一处理（/carts/** 已预注册），本类不重复校验。
 */
@RestController
@RequestMapping("/carts")
public class AgentCartController {

    @Resource
    private AgentCartService cartService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AgentCartResponse create(@RequestBody(required = false) AgentCartRequest request) {
        return cartService.create(request);
    }

    @GetMapping("/{id}")
    public AgentCartResponse get(@PathVariable("id") String id) {
        return cartService.get(id);
    }

    @PutMapping("/{id}")
    public AgentCartResponse replace(@PathVariable("id") String id,
                                     @RequestBody(required = false) AgentCartRequest request) {
        return cartService.replace(id, request);
    }

    @PostMapping("/{id}/cancel")
    public AgentCartResponse cancel(@PathVariable("id") String id) {
        return cartService.cancel(id);
    }
}
