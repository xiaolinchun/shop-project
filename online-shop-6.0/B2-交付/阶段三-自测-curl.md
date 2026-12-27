# B2-交付 · 阶段三调用示例（更新 / 取消 / 消息）

> 适用：本地或已部署后端联调。除 `GET /.well-known/acp.json` 外，所有请求必须带：
> `Authorization: Bearer <api-key>`、`API-Version: 2026-11-19`；`POST` 还必须带 `Idempotency-Key: <uuid>`。
> 以下金额单位均为整数「分」。

变量准备（bash / Git Bash / WSL）：

```bash
BASE="http://localhost:8080"
KEY="grp13-local-dev-key"
VER="2026-11-19"
```

PowerShell 5.1 可用 `curl.exe`（不要用 `curl` 别名），或直接用 `Invoke-RestMethod`。示例 body 在 Windows 下建议先写入 UTF-8 文件再用 `--data-binary @body.json`，避免中文/引号转义问题。

---

## 0. 创建会话（前置，A）

```bash
curl -sS -X POST "$BASE/checkout_sessions" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"buyer":{"id":"buyer-01","name":"测试买家","email":"buyer01@example.com"},"line_items":[{"id":"P-6-STD","quantity":1}],"currency":"CNY"}'
```

预期：`201`，记下返回的 `id`（`cs_...`），`totals[0].amount = 159900`（P-6-STD 当前价 1599.00 元）。

```bash
SID="cs_xxx"
```

---

## 1. 更新会话（全量替换明细 + 重算）

```bash
curl -sS -X POST "$BASE/checkout_sessions/$SID" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"line_items":[{"id":"P-6-SALE","quantity":2},{"id":"P-5-STD"}]}'
```

预期：`200`，`status=in_progress`；`line_items` 共 2 行：

| id | quantity | unit_price | line_total |
|---|---:|---:|---:|
| P-6-SALE | 2 | 129900 | 259800 |
| P-5-STD | 1 | 19900 | 19900 |

`totals[0]` 为 `{ "label":"subtotal", "amount": 279700 }`；`links` 仍含 `self` 等。`expires_at`、`created_at` 不变。

随后 `GET /checkout_sessions/$SID` 应返回同样的 2 行与 `279700`。

### 1.1 幂等重放与冲突

同一 `Idempotency-Key` 再次发送完全相同请求 → `200` + 响应头 `Idempotent-Replayed: true`，不改数据；同一 Key 换不同 `line_items` → `409`：

```json
{ "type": "request_not_idempotent", "code": "ORDER_ALREADY_EXISTS",
  "message": "同一 Idempotency-Key 已用于不同的请求内容", "param": "@header.Idempotency-Key" }
```

### 1.2 更新错误示例

```bash
# 空明细 -> 400 INVALID_PARAMS, param=$.line_items
curl -sS -X POST "$BASE/checkout_sessions/$SID" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"line_items":[]}'

# 下架/不存在 SKU -> 404 PRODUCT_NOT_FOUND, param=$.line_items[0].id
curl -sS -X POST "$BASE/checkout_sessions/$SID" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"line_items":[{"id":"P-4-STD","quantity":1}]}'

# 数量越界 -> 400 INVALID_PARAMS, param=$.line_items[0].quantity
curl -sS -X POST "$BASE/checkout_sessions/$SID" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"line_items":[{"id":"P-6-STD","quantity":1000}]}'

# 缺 API-Version -> 400 INVALID_PARAMS, param=$.headers.API-Version（Wiki 补充澄清 §五.4）
curl -sS -X POST "$BASE/checkout_sessions/$SID" \
  -H "Authorization: Bearer $KEY" -H "Idempotency-Key: $(uuidgen)" \
  -H "Content-Type: application/json" -d '{"line_items":[{"id":"P-6-STD","quantity":1}]}'
```

---

## 2. 取消会话（不扣库存 + 系统消息）

```bash
curl -sS -X POST "$BASE/checkout_sessions/$SID/cancel" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)"
```

预期：`200`：

```json
{
  "id": "cs_xxx",
  "status": "canceled",
  "canceled_at": "2026-12-20T03:20:00Z",
  "links": [{ "rel": "self", "href": "http://localhost:8080/checkout_sessions/cs_xxx" }],
  "messages": [
    { "id": "msg_xxx", "seq": 1, "role": "system", "type": "info",
      "content": "结算会话已取消", "created_at": "2026-12-20T03:20:00Z" }
  ]
}
```

- `product.stock` 不变、`orders` 不新增；
- 取消后 `GET /checkout_sessions/$SID` 仍 `200` 且 `status=canceled`。

### 2.1 状态拦截

```bash
# 已取消会话再次取消（新幂等键） -> 405 SESSION_NOT_CANCELABLE, param=$.id
curl -i -sS -X POST "$BASE/checkout_sessions/$SID/cancel" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)"

# 已取消会话更新明细 -> 400 INVALID_PARAMS, param=$.id
curl -i -sS -X POST "$BASE/checkout_sessions/$SID" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"line_items":[{"id":"P-6-STD","quantity":1}]}'

# 已 completed 会话取消 -> 405 SESSION_NOT_CANCELABLE
# （先另建会话并 POST /complete，再调用 /cancel）
```

405 响应体：

```json
{ "type": "invalid_request", "code": "SESSION_NOT_CANCELABLE",
  "message": "结算会话不可取消（已 completed / canceled）", "param": "$.id" }
```

### 2.2 取消幂等

同一个 `Idempotency-Key` 重发 `/cancel` → `200` + `Idempotent-Replayed: true`，不会追加第二条「结算会话已取消」消息。

### 2.3 complete 同键异体冲突（补充澄清 §五.5）

```bash
# 另建会话 SID2 后：
# 1) 首次 complete（Key K）-> 200，记录 order.id
curl -sS -X POST "$BASE/checkout_sessions/$SID2/complete" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $K" -H "Content-Type: application/json" -d '{}'

# 2) 同 Key K、不同 body 再 complete -> 409
curl -i -sS -X POST "$BASE/checkout_sessions/$SID2/complete" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $K" -H "Content-Type: application/json" \
  -d '{"buyer":{"phone":"13900001111"}}'
```

第 2 步预期：`409`，响应头 `Idempotent-Replayed: true`，响应体为首次 complete 的原订单对象（含同一 `order.id`，结构同协议 4.4）；库存不重复扣减。

---

## 3. 消息接口（阶段四消息流，快速验证）

```bash
# 查询消息
curl -sS "$BASE/checkout_sessions/$SID/messages" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER"

# 追加消息（201）
curl -sS -X POST "$BASE/checkout_sessions/$SID/messages" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"role":"assistant","type":"warning","content":"库存紧张","param":"$.line_items[0]"}'

# 更新消息（PATCH，content/type/param 至少一个）
curl -sS -X PATCH "$BASE/checkout_sessions/$SID/messages/msg_xxx" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Content-Type: application/json" \
  -d '{"content":"请确认收货地址","type":"info","param":"$.buyer"}'
```

预期：`GET` 返回数组按 `seq` 升序；`POST` 返回单条消息（`seq = 当前最大 + 1`）；`PATCH` 返回更新后的单条消息，`id/seq/role/created_at` 不变。
注意：对已取消的 `SID` 仍可读写消息（终态仅限状态迁移，不阻断订单状态镜像/售后对话）；过期/不存在会话的写操作返回 `404 SESSION_NOT_FOUND`。

---

## 4. 发现文档（B2 起开启 checkout）

```bash
curl -sS "$BASE/.well-known/acp.json"
```

预期 `capabilities.services` 含 `["product_feed","carts","checkout"]`，`endpoints.checkout_sessions` 以 `/checkout_sessions` 结尾。

---

## 5. 黑盒冒烟

```powershell
powershell -ExecutionPolicy Bypass -File .\B2-交付\test-agent-phase3.ps1 `
  -BaseUrl http://localhost:8080 -ApiKey grp13-local-dev-key
```

脚本覆盖：创建 → 基线金额 → 更新换 SKU/改数量/重算 → GET 校验 → 同键重放 → 取消 + 系统消息 → 再取消 405 → 取消后更新 400 → 发现文档 checkout。
