# 阶段四 · C 部分自测 curl（回调与订单状态同步）

> 创建会话是 A 的端点，`complete` 是阶段三端点；本文只把它们作为阶段四事件的触发器。
> 先启动后端，替换 `BASE`、`IDEM_KEY`；`CS_ID` 取创建会话响应中的 `id`，`ORDER_NO` 取 complete 响应中的 `order.order_no`。
> 所有 POST 必须带 `Authorization`、`API-Version`、`Idempotency-Key`。
> 阶段三的 complete 自测见 [`阶段三-自测-curl.md`](./阶段三-自测-curl.md)。

---

## 1. 创建会话（带 callback_url）

```bash
curl -s -X POST "http://localhost:8080/checkout_sessions" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19" \
  -H "Idempotency-Key: 61111111-1111-4111-8111-111111111111" \
  -H "Content-Type: application/json" \
  -d '{
    "buyer": {"id":"buyer-01","name":"测试买家","email":"buyer01@example.com"},
    "line_items": [{"id":"P-6-STD","quantity":1}],
    "currency": "CNY",
    "callback_url": "http://127.0.0.1:9001/hook"
  }'
```

> `9001` 端口请替换为本地任意可记录 POST 的 HTTP 接收端；仅验证失败重试时可用 `http://127.0.0.1:1/hook`。

## 2. complete 触发 `session.completed`

```bash
curl -s -X POST "http://localhost:8080/checkout_sessions/${CS_ID}/complete" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19" \
  -H "Idempotency-Key: 62222222-2222-4222-8222-222222222222" \
  -H "Content-Type: application/json" \
  -d '{}'
```

预期：200，`status=completed`。即使回调地址不可达，也应正常返回订单（回调失败不回滚）。

## 3. 检查 `session.completed` 回调落库

```sql
SELECT id, event_type, target_url, status, attempts, max_attempts,
       next_retry_at, last_error, payload
FROM agent_checkout_callback_log
WHERE session_id = '${CS_ID}' AND event_type = 'session.completed';

SELECT callback_status, callback_attempts, last_callback_at, last_callback_error
FROM agent_checkout_session WHERE id = '${CS_ID}';
```

预期：至少 1 行日志；`payload` 含 `event_type`、`session_id`、`data.session`、`data.order`。接收端成功时 `status=SUCCESS`；不可达时 `status=PENDING`，`attempts` 递增，达到 5 次后置 `FAILED`。

## 4. 验证失败重试（可选）

用不可达地址 `http://127.0.0.1:1/hook` 新建会话并 complete，然后观察：

```sql
SELECT id, status, attempts, max_attempts, next_retry_at, last_error
FROM agent_checkout_callback_log
WHERE session_id = '${CS_ID_FAIL}' AND event_type = 'session.completed';
```

等待 `app.agent.callback-retry-ms`（默认 60 秒）调度后再次查询，预期 `attempts` 增加；第 5 次失败后 `status=FAILED`。

## 5. 触发订单状态变化与 `order.status_changed`

```sql
-- 将订单从 PENDING_PAYMENT 推进到 PAID（本例用 SQL 模拟 Web 端支付成功）
UPDATE orders SET status = 'PAID' WHERE order_no = '${ORDER_NO}';
```

等待 `AgentCheckoutOrderSyncTask`（默认 60 秒，`app.agent.order-sync-ms` 可配）扫描后检查：

```sql
SELECT id, seq, message_role, message_type, content, param_path
FROM agent_checkout_message
WHERE session_id = '${CS_ID}' AND message_type = 'order_status'
ORDER BY seq;

SELECT id, event_type, status, attempts, payload
FROM agent_checkout_callback_log
WHERE session_id = '${CS_ID}' AND event_type = 'order.status_changed';

SELECT status, callback_status FROM agent_checkout_session WHERE id = '${CS_ID}';
```

预期：追加一条 `system/order_status` 消息，内容为 `PAID`，`param_path=$.order.status`；新增一条 `order.status_changed` 回调日志；会话 `status` 仍为 `completed`，不被订单状态覆盖。

## 6. 阶段四对账 SQL

```sql
SELECT id, status, order_id, order_no,
       callback_status, callback_attempts, last_callback_at, last_callback_error
FROM agent_checkout_session WHERE id = '${CS_ID}';

SELECT event_type, status, attempts, max_attempts, target_url
FROM agent_checkout_callback_log WHERE session_id = '${CS_ID}' ORDER BY created_at;

SELECT message_role, message_type, content, param_path
FROM agent_checkout_message WHERE session_id = '${CS_ID}' ORDER BY seq;
```
