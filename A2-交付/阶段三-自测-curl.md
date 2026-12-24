# A2-交付 · 阶段三自测（curl）——结算会话创建 / 查询

> 适用：`POST /checkout_sessions`（创建）、`GET /checkout_sessions/{id}`（查询）。
> 以下示例假设：服务地址 `http://localhost:8080`，Agent Key `grp13-local-dev-key`（`application.yml` 默认值，可由 `AGENT_API_KEYS` 覆盖），版本 `2026-11-19`。
> Windows cmd 用 `^` 续行；PowerShell 请用 `curl.exe`（`curl` 是 `Invoke-WebRequest` 别名）并把 `^` 换成反引号或合并成一行。
> 同一 `Idempotency-Key` 的“同体重放”要求**请求体字节级一致**（空格、字段顺序），中间件按原始 body 计算指纹。

公共头：

```
Authorization: Bearer grp13-local-dev-key
API-Version: 2026-11-19
```

---

## 0. 启动与准备

```powershell
# 在 mall-back-v4-copy 目录启动后端（默认连接本机 MySQL online_shop_v4）
mvn spring-boot:run
```

数据库需已按顺序执行：`A-交付/sql/01`、`A-交付/sql/02`、`B-交付/sql/01`、`C-交付/sql/01`、`A2-交付/sql/03-agent-checkout-tables.sql`。

---

## 1. 创建结算会话 · line_items 模式（201）

```bash
curl.exe -i -X POST http://localhost:8080/checkout_sessions ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: 8f3c1d2e-4a5b-4c6d-9e7f-1234567890ab" ^
  -H "Content-Type: application/json" ^
  -d "{\"buyer\":{\"id\":\"buyer-01\",\"name\":\"顾客\",\"email\":\"buyer@example.com\"},\"line_items\":[{\"id\":\"P-1-256G-BK\",\"quantity\":2},{\"id\":\"P-6-SALE\",\"quantity\":1}],\"currency\":\"CNY\"}"
```

响应要点（201 Created）：

```json
{
  "id": "cs_7f2a9c1e4b8d4f6a9c0e2b5d1a3f7c90",
  "status": "in_progress",
  "currency": "CNY",
  "line_items": [
    { "id": "P-1-256G-BK", "name": "iPhone 15 256GB 黑色钛金属", "quantity": 2, "unit_price": 599900, "line_total": 1199800 },
    { "id": "P-6-SALE", "name": "AirPods Pro 2 活动款", "quantity": 1, "unit_price": 129900, "line_total": 129900 }
  ],
  "totals": [ { "label": "subtotal", "amount": 1329700 } ],
  "messages": [],
  "links": [
    { "rel": "self", "href": "http://localhost:8080/checkout_sessions/cs_7f2a9c1e4b8d4f6a9c0e2b5d1a3f7c90" },
    { "rel": "complete", "href": "http://localhost:8080/checkout_sessions/cs_7f2a9c1e4b8d4f6a9c0e2b5d1a3f7c90/complete" }
  ],
  "buyer": { "id": "buyer-01", "name": "顾客", "email": "buyer@example.com" },
  "expires_at": "2026-12-18T10:00:00Z"
}
```

验证点：

- `unit_price` / `line_total` / `totals[0].amount` 均为整数「分」：`599900`、`1199800`、`129900`（`P-6-SALE` 活动价）、`1329700`；
- `totals` 用 `label=subtotal`（购物车是 `type`）；
- `messages` 为 `[]`；`links` 含 `self` 与 `complete`；
- `quantity` 省略按 1；`buyer` 省略时响应不输出 `buyer`；`expires_at` 为 ISO 8601 UTC。

最小请求：

```bash
curl.exe -i -X POST http://localhost:8080/checkout_sessions ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: 6c2b8a4f-1d3e-4f5a-9b7c-0e2d4c6a8b10" ^
  -H "Content-Type: application/json" ^
  -d "{\"line_items\":[{\"id\":\"P-5-STD\"}]}"
```

---

## 2. 创建结算会话 · cart_id 模式（201，扩展）

先用 C 的购物车接口建一个有效购物车（或使用已存在的 ACTIVE 购物车 id）：

```bash
curl.exe -i -X POST http://localhost:8080/carts ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: 1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d" ^
  -H "Content-Type: application/json" ^
  -d "{\"line_items\":[{\"id\":\"P-1-256G-BK\",\"quantity\":1},{\"id\":\"P-6-SALE\",\"quantity\":1}],\"buyer\":{\"email\":\"buyer@example.com\"}}"
```

用返回的 `cart_xxx` 创建结算会话：

```bash
curl.exe -i -X POST http://localhost:8080/checkout_sessions ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: 9a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d" ^
  -H "Content-Type: application/json" ^
  -d "{\"cart_id\":\"cart_xxx\",\"buyer\":{\"name\":\"小王\"}}"
```

验证点：

- `line_items` 取自购物车；单价按创建时点 `v_agent_sku_sellable` 当前适用价（活动价 `129900`），**不采信购物车里的估算单价**；
- 请求未传 `buyer.email` 时，响应 `buyer.email` 继承购物车归属邮箱；
- `cart_id` 与 `line_items` 只能二选一，同时提供 → 400 `INVALID_PARAMS`（`param=$.line_items`）；
- 购物车不存在 / 已取消 / 已过期 → 404 `CART_NOT_FOUND`（`param=$.cart_id`）；空车 → 400（`param=$.cart_id`）；行 SKU 已下架 → 404 `PRODUCT_NOT_FOUND`（`param=$.cart_id`）。

---

## 3. 查询结算会话（200）

把上面返回的 `cs_xxx` 代入：

```bash
curl.exe -i http://localhost:8080/checkout_sessions/cs_xxx ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19"
```

- 返回完整权威状态（结构同创建响应）；`GET` 不需要 `Idempotency-Key`；
- 行单价/小计/合计为**创建时点快照**：即使 `product_sku` 改价，GET 也不变；
- `expires_at` 过期后（`in_progress` 且 `expires_at <= now`）返回 404；
- 若 B/C 已把状态推进为 `canceled` / `completed`，GET 仍返回 200（`status` 体现终态；`completed` 且回填 `order_no` 时带 `order`，`links` 仅 `self`）。

### 3.1 模拟过期会话（自测 404）

```sql
-- MySQL：把该会话过期时间调到 1 分钟前
UPDATE agent_checkout_session
SET expires_at = DATE_SUB(NOW(), INTERVAL 1 MINUTE)
WHERE id = 'cs_xxx';
```

再执行 §3 的 GET：

```json
{ "type": "invalid_request", "code": "SESSION_NOT_FOUND", "message": "结算会话不存在或已过期", "param": "$.id" }
```

### 3.2 不存在

```bash
curl.exe -i http://localhost:8080/checkout_sessions/cs_not_exist ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19"
```

```json
{ "type": "invalid_request", "code": "SESSION_NOT_FOUND", "message": "结算会话不存在", "param": "$.id" }
```

---

## 4. 幂等重放（同键同体 → 201 + `Idempotent-Replayed: true`）

用 §1 的**同一个** `Idempotency-Key` 与**完全相同的 body** 再发一次：

```bash
curl.exe -i -X POST http://localhost:8080/checkout_sessions ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: 8f3c1d2e-4a5b-4c6d-9e7f-1234567890ab" ^
  -H "Content-Type: application/json" ^
  -d "{\"buyer\":{\"id\":\"buyer-01\",\"name\":\"顾客\",\"email\":\"buyer@example.com\"},\"line_items\":[{\"id\":\"P-1-256G-BK\",\"quantity\":2},{\"id\":\"P-6-SALE\",\"quantity\":1}],\"currency\":\"CNY\"}"
```

响应与首次逐字节一致，并多出响应头：

```
Idempotent-Replayed: true
```

数据库仍只有 1 个会话（`SELECT COUNT(*) FROM agent_checkout_session WHERE idempotency_key = '8f3c1d2e-...'` 为 1）。

---

## 5. 同键异体（409 `ORDER_ALREADY_EXISTS`）

复用 §1 的 key，但把 `quantity` 改为 1：

```bash
curl.exe -i -X POST http://localhost:8080/checkout_sessions ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: 8f3c1d2e-4a5b-4c6d-9e7f-1234567890ab" ^
  -H "Content-Type: application/json" ^
  -d "{\"buyer\":{\"id\":\"buyer-01\",\"name\":\"顾客\",\"email\":\"buyer@example.com\"},\"line_items\":[{\"id\":\"P-1-256G-BK\",\"quantity\":1},{\"id\":\"P-6-SALE\",\"quantity\":1}],\"currency\":\"CNY\"}"
```

```json
{ "type": "request_not_idempotent", "code": "ORDER_ALREADY_EXISTS", "message": "同一 Idempotency-Key 已用于不同的请求内容", "param": "@header.Idempotency-Key" }
```

> 说明：中间件缓存被清理（>24h）后，同一幂等键仍由会话表 `idempotency_key` 唯一索引兜底：同体返回原会话（同一 `cs_` id），异体仍 409。

---

## 6. 常见错误对照

| 请求 | 结果 |
|---|---|
| 无 `Authorization`（创建/查询） | 401 `UNAUTHORIZED`（`param=@header.Authorization`） |
| 无 / 错误 `API-Version` | 400 `INVALID_PARAMS`（`param=@header.API-Version`） |
| POST 无 `Idempotency-Key` | 400 `INVALID_PARAMS`（`param=@header.Idempotency-Key`） |
| `{}` 或 `line_items: []` 且无 `cart_id` | 400 `INVALID_PARAMS`（`param=$.line_items`） |
| `quantity: 0` / `1000` | 400 `INVALID_PARAMS`（`param=$.line_items[0].quantity`） |
| `quantity: 1.5` | 400 `INVALID_PARAMS`（`param=$.body`） |
| 行缺 `id` | 400 `INVALID_PARAMS`（`param=$.line_items[0].id`） |
| 同一 SKU 出现两次 | 400 `INVALID_PARAMS`（`param=$.line_items[1].id`） |
| SKU 不存在或已下架（`line_items` 模式） | 404 `PRODUCT_NOT_FOUND`（`param=$.line_items[0].id`） |
| `currency` 非 `CNY` | 400 `INVALID_PARAMS`（`param=$.currency`） |
| `buyer.email` 非法 / `buyer.id` 超 128 字符 | 400 `INVALID_PARAMS`（`param=$.buyer.email` / `$.buyer.id`） |
| `callback_url` 非 http(s) | 400 `INVALID_PARAMS`（`param=$.callback_url`） |
| `cart_id` 不存在/取消/过期 | 404 `CART_NOT_FOUND`（`param=$.cart_id`） |
| 空请求体 / 非法 JSON | 400 `INVALID_PARAMS`（`param=$.body`） |
| GET 不存在 / 已过期 | 404 `SESSION_NOT_FOUND`（`param=$.id`） |

示例（SKU 不存在）：

```bash
curl.exe -i -X POST http://localhost:8080/checkout_sessions ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: c7d8e9f0-1234-4abc-9def-0123456789ab" ^
  -H "Content-Type: application/json" ^
  -d "{\"line_items\":[{\"id\":\"P-999-NO\",\"quantity\":1}]}"
```

```json
{ "type": "invalid_request", "code": "PRODUCT_NOT_FOUND", "message": "商品不存在或已下架：P-999-NO", "param": "$.line_items[0].id" }
```

示例（活动价为当前适用价）：

```bash
curl.exe -i -X POST http://localhost:8080/checkout_sessions ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: 7c1d2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f" ^
  -H "Content-Type: application/json" ^
  -d "{\"line_items\":[{\"id\":\"P-6-SALE\",\"quantity\":2}]}"
```

`P-6-SALE` 活动期（2020-01-01 ~ 2030-01-01）内 `unit_price=129900`，两件 `line_total=259800`，`totals[0].amount=259800`。

---

## 7. 自查 SQL（MySQL）

```sql
-- 7.1 查看会话主表（状态 / 金额 / 过期 / 幂等键 / 回调 / 订单回填）
SELECT id, status, currency, cart_id, idempotency_key, subtotal_cents, total_cents,
       expires_at, callback_url, callback_status, callback_attempts,
       order_id, order_no, completed_at, canceled_at, created_at
FROM agent_checkout_session
ORDER BY created_at DESC
LIMIT 10;

-- 7.2 查看行快照
SELECT session_id, sort_no, sku_code, sku_name, unit_price_cents, quantity, line_total_cents
FROM agent_checkout_session_item
WHERE session_id = 'cs_xxx'
ORDER BY sort_no;

-- 7.3 金额一致性（应返回空）
SELECT s.id, s.subtotal_cents, COALESCE(SUM(i.line_total_cents), 0) AS item_sum
FROM agent_checkout_session s
LEFT JOIN agent_checkout_session_item i ON i.session_id = s.id
GROUP BY s.id, s.subtotal_cents
HAVING s.subtotal_cents <> COALESCE(SUM(i.line_total_cents), 0);

-- 7.4 模拟 completed 后 GET 带 order（联调前验证 A 的查询：无需等 C 实现）
UPDATE agent_checkout_session
SET status = 'completed', order_id = 1, order_no = '20261218-0001', completed_at = NOW()
WHERE id = 'cs_xxx';
-- 之后 GET /checkout_sessions/cs_xxx → status=completed、links 仅 self、
-- order = { id: "20261218-0001", checkout_session_id: "cs_xxx", permalink_url: "http://localhost:8080/buyer/orders" }
-- 恢复：UPDATE agent_checkout_session SET status='in_progress', order_id=NULL, order_no=NULL, completed_at=NULL WHERE id='cs_xxx';
```

> 若用 `UPDATE` 直接改了会话表，仅影响下一次 HTTP 请求（新的数据库会话），无需额外清缓存；集成测试中因同一事务共享 SqlSession，已用 `flushMybatisCache` 处理。
