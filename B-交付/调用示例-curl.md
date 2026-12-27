# Agent 接口调用示例（阶段一 · 联调直接复制）

> Base URL 默认 `http://localhost:8080`；公网部署后替换为平台登记的域名。
> 下方示例统一使用本地开发占位 Key `grp13-local-dev-key`（`application.yml` 的默认值）。
> 公网部署实例通过环境变量 `AGENT_API_KEYS` 或启动参数
> `--app.agent.api-keys=真实Key` 注入真实 Key，平台「商家接入」页登记同一值。

## 1. 商品 feed（正常调用）

```bash
curl -s "http://localhost:8080/api/agent/feed?page=1&size=10" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19"
```

响应示例：

```json
{
  "page": 1,
  "size": 10,
  "total": 120,
  "products": [
    {
      "id": "P-15-256G-BK",
      "sku": "P-15-256G-BK",
      "name": "iPhone 15 256G 黑色钛金属",
      "price": 599900,
      "stock": 3,
      "category": "数码 / 手机",
      "description": "A级 99新，电池效率100%，无划痕……",
      "images": ["https://.../main.jpg", "https://.../2.jpg"],
      "attributes": { "颜色": "黑色", "容量": "256GB" },
      "created_at": "2026-11-19T02:30:00Z",
      "updated_at": "2026-11-25T09:12:33Z"
    }
  ]
}
```

## 2. 鉴权失败（401）

```bash
curl -s "http://localhost:8080/api/agent/feed?page=1&size=10" \
  -H "API-Version: 2026-11-19"
```

```json
{
  "type": "invalid_request",
  "code": "UNAUTHORIZED",
  "message": "缺少 API Key，请求头需为 Authorization: Bearer <key>",
  "param": "@header.Authorization"
}
```

## 3. 版本头错误（400）

```bash
curl -s "http://localhost:8080/api/agent/feed?page=1&size=10" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2020-01-01"
```

```json
{
  "type": "invalid_request",
  "code": "INVALID_PARAMS",
  "message": "API-Version 必须为 2026-11-19",
  "param": "@header.API-Version"
}
```

## 4. size 超限（400，协议上限 100）

```bash
curl -s "http://localhost:8080/api/agent/feed?page=1&size=200" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19"
```

```json
{
  "type": "invalid_request",
  "code": "INVALID_PARAMS",
  "message": "size 必须在 1~100 之间",
  "param": "$.size"
}
```

## 5. 缺货 SKU 仍可见（stock=0 不过滤）

feed 中 `stock: 0` 的商品会正常返回——智能体据此判断缺货、不再尝试下单；已下架 SKU 不出现在 feed。

## 6. 分页翻页（排序稳定：published_at DESC, id ASC）

```bash
curl -s "http://localhost:8080/api/agent/feed?page=2&size=50" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19"
```

两次请求同一页结果顺序一致；相邻页无重复 id（自测脚本 T18/T19 验证）。

## 7. 发现文档（公开，无需鉴权）

```bash
curl -s "http://localhost:8080/.well-known/acp.json"
```

```json
{
  "name": "第13组·在线商城",
  "protocol": { "name": "acp", "supported_versions": ["2026-11-19"] },
  "transports": ["rest"],
  "capabilities": { "services": ["product_feed"] },
  "endpoints": { "product_feed": "http://localhost:8080/api/agent/feed" }
}
```

阶段二接入后在 `capabilities.services` 追加 `"carts"`、`endpoints` 追加 `"carts"`。

## 8. 幂等（阶段二 POST /carts 起生效，feed 为 GET 无需）

```bash
curl -s -X POST "http://localhost:8080/carts" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19" \
  -H "Idempotency-Key: 6f9619ff-8b86-d011-b42d-00cf4fc964ff" \
  -H "Content-Type: application/json" \
  -d '{"line_items":[{"id":"P-15-256G-BK","quantity":1}]}'
```

- 首次请求：正常响应并落库缓存
- 同 Key 重放：返回**首次缓存响应** + 响应头 `Idempotent-Replayed: true`
- 缺 Key / Key 非 UUID：400 INVALID_PARAMS，param `@header.Idempotency-Key`
