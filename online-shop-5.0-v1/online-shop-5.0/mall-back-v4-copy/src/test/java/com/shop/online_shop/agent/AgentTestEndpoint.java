package com.shop.online_shop.agent;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 仅测试期存在的 Agent POST 端点：用于验证鉴权 / 版本头 / 幂等三项中间件。
 * 位于 src/test 下，不会打进生产包；包名与生产 Agent 代码一致，
 * 以便命中 AgentIdempotencyAdvice 的 basePackages 与 AgentWebConfig 的 /api/agent/**。
 *
 * 阶段二 C 的 POST /carts 上线后，可在真实业务端点上复跑同样断言。
 */
@RestController
public class AgentTestEndpoint {

    @PostMapping("/api/agent/echo")
    public Map<String, Object> echo(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("echo", body == null ? Map.of() : body);
        result.put("servedAt", System.nanoTime()); // 每次真实执行都会变，用于识别"是否被重放"
        return result;
    }
}
