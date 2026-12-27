package com.shop.online_shop.agent.checkout;

import com.shop.online_shop.agent.checkout.dto.AgentCheckoutMessageRequest;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutMessageResponse;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutMessageUpdateRequest;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutSessionRequest;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutSessionResponse;
import com.shop.online_shop.agent.checkout.dto.AgentCheckoutSessionUpdateRequest;
import com.shop.online_shop.agent.middleware.AgentConstants;
import jakarta.annotation.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 阶段三 · 结算会话基础端点（A）。
 *
 * POST /checkout_sessions        创建（201，返回完整 ACP 权威状态）
 * GET  /checkout_sessions/{id}   查询（200；不存在/已过期 404 SESSION_NOT_FOUND）
 *
 * 鉴权（Bearer Key）、版本头（API-Version）、幂等（POST 必带 Idempotency-Key + 重放缓存）
 * 全部由 B 的 AgentWebConfig + 中间件统一处理（/checkout_sessions/** 已预注册），
 * 本类不重复校验；仅从 request attribute 读取幂等键与请求指纹做业务层兜底幂等。
 * 更新（POST /{id}）、取消（POST /{id}/cancel）由 B 实现，
 * complete（POST /{id}/complete）由 C 实现，均复用本包 DTO 与 AgentCheckoutStatus。
 * C 的 complete 已接入本控制器：校验会话、快照扣库存、生成 Web 订单、回填 order 与回调。
 */
@RestController
@RequestMapping("/checkout_sessions")
public class AgentCheckoutSessionController {

    @Resource
    private AgentCheckoutSessionService checkoutSessionService;

    @Resource
    private AgentCheckoutCompleteService checkoutCompleteService;

    @Resource
    private AgentCheckoutSessionUpdateService sessionUpdateService;

    @Resource
    private AgentCheckoutMessageService messageService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AgentCheckoutSessionResponse create(
            @RequestBody(required = false) AgentCheckoutSessionRequest request,
            @RequestAttribute(name = AgentConstants.ATTR_IDEM_KEY, required = false) String idempotencyKey,
            @RequestAttribute(name = AgentConstants.ATTR_IDEM_HASH, required = false) String requestHash) {
        return checkoutSessionService.create(request, idempotencyKey, requestHash);
    }

    @GetMapping("/{id}")
    public AgentCheckoutSessionResponse get(@PathVariable("id") String id) {
        return checkoutSessionService.get(id);
    }

    /** B · 阶段三更新：全量替换 line_items、重算金额（终态禁止更新）。 */
    @PostMapping("/{id}")
    public AgentCheckoutSessionResponse update(
            @PathVariable("id") String id,
            @RequestBody(required = false) AgentCheckoutSessionUpdateRequest request) {
        return sessionUpdateService.update(id, request);
    }

    /** B · 阶段三取消：in_progress → canceled，不扣库存；已结束 → 405 SESSION_NOT_CANCELABLE。 */
    @PostMapping("/{id}/cancel")
    public AgentCheckoutSessionResponse cancel(@PathVariable("id") String id) {
        return sessionUpdateService.cancel(id);
    }

    /** C · 阶段三核心：完成下单，生成 Web 订单并回填会话权威状态。 */
    @PostMapping("/{id}/complete")
    public AgentCheckoutSessionResponse complete(
            @PathVariable("id") String id,
            @RequestBody(required = false) AgentCheckoutCompleteRequest request) {
        return checkoutCompleteService.complete(id, request);
    }

    /** B · 消息流扩展：查询会话 messages（按 seq 升序）。 */
    @GetMapping("/{id}/messages")
    public List<AgentCheckoutMessageResponse> listMessages(@PathVariable("id") String id) {
        return messageService.list(id);
    }

    /** B · 消息流扩展：追加一条会话消息（201）。 */
    @PostMapping("/{id}/messages")
    @ResponseStatus(HttpStatus.CREATED)
    public AgentCheckoutMessageResponse appendMessage(
            @PathVariable("id") String id,
            @RequestBody(required = false) AgentCheckoutMessageRequest request) {
        return messageService.append(id, request);
    }

    /** B · 消息流扩展：更新会话消息的 content / type / param。 */
    @PatchMapping("/{id}/messages/{messageId}")
    public AgentCheckoutMessageResponse updateMessage(
            @PathVariable("id") String id,
            @PathVariable("messageId") String messageId,
            @RequestBody(required = false) AgentCheckoutMessageUpdateRequest request) {
        return messageService.update(id, messageId, request);
    }
}
