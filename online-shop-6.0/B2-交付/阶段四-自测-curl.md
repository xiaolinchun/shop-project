# B2-交付 · 阶段四调用示例（消息流 / 商家智能体 chat / SQL 对账）

> 适用：本地或已部署后端联调。除 `GET /.well-known/acp.json` 外，所有请求必须带：
> `Authorization: Bearer <api-key>`、`API-Version: 2026-11-19`；`POST` 还必须带 `Idempotency-Key: <uuid>`。
> 阶段四 `POST /api/agent/chat` 需真实 DeepSeek Key：启动前注入环境变量 `DEEPSEEK_API_KEY`（不要写入仓库）。

```bash
BASE="http://localhost:8080"
KEY="grp13-local-dev-key"
VER="2026-11-19"
```

PowerShell 5.1 提示：用 `curl.exe`，中文 body 建议写入 UTF-8 文件后 `--data-binary @chat.json`；或使用 `Invoke-RestMethod`。

---

## 1. 会话消息流（不依赖大模型）

先按 [`阶段三-自测-curl.md`](./阶段三-自测-curl.md) 创建一个会话得到 `SID`。

### 1.1 追加消息（201）

```bash
curl -sS -X POST "$BASE/checkout_sessions/$SID/messages" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"role":"user","content":"帮我看看库存"}'
```

预期 `201`：

```json
{ "id": "msg_xxx", "seq": 1, "role": "user", "type": "info",
  "content": "帮我看看库存", "created_at": "2026-12-20T03:30:00Z" }
```

再追加一条（`type` 缺省为 `info`；`param` 不传则响应中省略该键）：

```bash
curl -sS -X POST "$BASE/checkout_sessions/$SID/messages" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"role":"assistant","type":"warning","content":"库存紧张","param":"$.line_items[0]"}'
```

预期 `seq=2`。`seq` 持续递增；同一 `Idempotency-Key` 重放返回首次 201 + `Idempotent-Replayed: true`，不新增消息。

### 1.2 查询消息

```bash
curl -sS "$BASE/checkout_sessions/$SID/messages" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER"
```

预期 `200`，数组按 `seq` 升序；与 `GET /checkout_sessions/$SID` 的 `messages` 字段一致。

### 1.3 更新消息（200）

```bash
curl -sS -X PATCH "$BASE/checkout_sessions/$SID/messages/msg_xxx" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Content-Type: application/json" \
  -d '{"content":"请确认收货地址","type":"info","param":"$.buyer"}'
```

- 仅 `content/type/param` 可变，`id/seq/role/created_at` 不变；
- `{"param":""}` 清空 `param`（落库 NULL，响应省略该键）；
- `{}` → `400 INVALID_PARAMS`，`param=$.body`；
- 消息不存在或不属于该会话 → `404 MESSAGE_NOT_FOUND`，`param=$.message_id`；
- 非法 `type` / 空白 `content` → `400 INVALID_PARAMS`（`$.type` / `$.content`）。

### 1.4 取消会话自动消息

调用 `POST /checkout_sessions/$SID/cancel`（新幂等键）后，`messages` 末尾自动追加：

```json
{ "id": "msg_xxx", "seq": 3, "role": "system", "type": "info",
  "content": "结算会话已取消", "created_at": "2026-12-20T03:31:00Z" }
```

### 1.5 错误速查

| 场景 | HTTP | code | param |
|---|---:|---|---|
| 缺 Authorization / Key 错误 | 401 | UNAUTHORIZED | `@header.Authorization` |
| 缺/错 API-Version | 400 | INVALID_PARAMS | `$.headers.API-Version` |
| POST 缺/非法 Idempotency-Key | 400 | INVALID_PARAMS | `@header.Idempotency-Key` |
| 会话不存在/已过期 | 404 | SESSION_NOT_FOUND | `$.id` |
| 消息不存在 | 404 | MESSAGE_NOT_FOUND | `$.message_id` |
| role/type/content 非法 | 400 | INVALID_PARAMS | `$.role` / `$.type` / `$.content` |
| content 超 8000 | 400 | INVALID_PARAMS | `$.content` |

---

## 2. 商家智能体 `POST /api/agent/chat`

### 2.1 启动前配置 DeepSeek

```powershell
$env:DEEPSEEK_API_KEY = "sk-你的DeepSeekKey"
# 可选：$env:DEEPSEEK_MODEL = "deepseek-chat"
# 可选：$env:DEEPSEEK_BASE_URL = "https://api.deepseek.com"
```

`application.yml` 默认值：

```yaml
app:
  agent:
    chat:
      base-url: "${DEEPSEEK_BASE_URL:https://api.deepseek.com}"
      api-key: "${DEEPSEEK_API_KEY:}"
      model: "${DEEPSEEK_MODEL:deepseek-chat}"
      timeout-ms: 10000
```

> 未注入 Key 时服务可正常启动，但 `/api/agent/chat` 返回 `500`：

```json
{ "type": "processing_error", "code": "INTERNAL_ERROR",
  "message": "商家智能体未配置大模型 API Key（请注入环境变量 DEEPSEEK_API_KEY）" }
```

不降级为纯规则应答；阶段四验收必须注入真实国产大模型 Key。

### 2.2 首轮问答

```bash
curl -sS -X POST "$BASE/api/agent/chat" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"session_id":"s-demo-01","question":"AirPods Pro 2 有降噪吗？","context":{"product_id":"P-6-STD"}}'
```

预期 `200`：

```json
{
  "answer": "AirPods Pro 2 支持主动降噪……",
  "products": ["P-6-STD"]
}
```

- 系统提示词自动注入 `v_agent_sku_sellable` 中相关商品名称、价格（分）、库存、属性、描述；
- `products` 为回答/问题涉及的商品 id 列表（`context.product_id` 命中时必含），无则 `[]`；
- 响应时间目标 ≤10s（`timeout-ms` 默认 10000）。

### 2.3 多轮续聊（同一 `session_id`）

```bash
curl -sS -X POST "$BASE/api/agent/chat" \
  -H "Authorization: Bearer $KEY" -H "API-Version: $VER" \
  -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d '{"session_id":"s-demo-01","question":"保修多久？"}'
```

第二轮自动带上第一轮持久化的 user/assistant 历史（最多 12 条）；若库内无历史，才使用请求中的 `context.history`。
幂等重放（同 Key 同体）→ `200` + `Idempotent-Replayed: true`，不再调用大模型、不重复落库。

### 2.4 参数校验

| 输入 | HTTP | code | param |
|---|---:|---|---|
| 空请求体 / 非法 JSON | 400 | INVALID_PARAMS | `$.body` |
| 缺 `session_id` / 超 128 | 400 | INVALID_PARAMS | `$.session_id` |
| 缺 `question` / 超 2000 | 400 | INVALID_PARAMS | `$.question` |
| `context.product_id` 超 64 | 400 | INVALID_PARAMS | `$.context.product_id` |
| `context.history[i].content` 空白 | 400 | INVALID_PARAMS | `$.context.history[i].content` |
| `context.history[i].role` 非法 | 400 | INVALID_PARAMS | `$.context.history[i].role` |
| 模型调用失败/超时/空内容 | 500 | INTERNAL_ERROR | — |

> `context.product_id` 不存在/已下架不报错：忽略该商品上下文照常回答，`products` 通常为 `[]`。

---

## 3. SQL 对账

```sql
-- 3.1 结算会话消息（统一结构）
SELECT id, session_id, seq, message_role, message_type, content, param_path, created_at
FROM agent_checkout_message
WHERE session_id = 'cs_xxx'
ORDER BY seq;

-- 3.2 对话消息（阶段四）
SELECT id, chat_session_id, seq, message_role, message_type,
       LEFT(content, 60) AS content_preview, product_ids, created_at
FROM agent_chat_message
WHERE chat_session_id = 's-demo-01'
ORDER BY seq;
-- 预期：每轮成功问答 2 条（seq 1=user / seq 2=assistant），第二轮 seq 3/4

-- 3.3 序号连续性巡检（应返回空）
SELECT chat_session_id
FROM agent_chat_message
GROUP BY chat_session_id
HAVING COUNT(*) <> MAX(seq) OR MIN(seq) <> 1;

-- 3.4 属性/商品涉及核对（assistant 行的 product_ids）
SELECT seq, product_ids FROM agent_chat_message
WHERE chat_session_id = 's-demo-01' AND message_role = 'assistant'
ORDER BY seq;
```

MySQL 建表脚本：`B2-交付/sql/02-agent-chat-message-table.sql`（前置：`A2-交付/sql/03-agent-checkout-tables.sql`、`B-交付/sql/01-agent-idempotency-table.sql` 等已执行）。

---

## 4. 黑盒冒烟

```powershell
# 服务已注入 DEEPSEEK_API_KEY 并启动
powershell -ExecutionPolicy Bypass -File .\B2-交付\test-agent-phase4.ps1 `
  -BaseUrl http://localhost:8080 -ApiKey grp13-local-dev-key

# 未配置大模型 Key 时，只跑消息流部分：
powershell -ExecutionPolicy Bypass -File .\B2-交付\test-agent-phase4.ps1 `
  -BaseUrl http://localhost:8080 -ApiKey grp13-local-dev-key -SkipChat
```

脚本覆盖：会话消息追加/查询/PATCH 更新/会话 messages 同步；`/api/agent/chat` 200 + 非空 answer + products 数组 + 同键幂等重放（chat 部分需真实 Key）。
