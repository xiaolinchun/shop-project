# 阶段三 · C 部分自测 curl（complete 下单）

> 先启动后端，替换 `BASE`、`IDEM_KEY`；`CS_ID` 取创建会话响应中的 `id`。
> 所有 POST 必须带 `Authorization`、`API-Version`、`Idempotency-Key`。
> 本文只覆盖阶段三；回调与订单状态同步见 [`阶段四-自测-curl.md`](../阶段四交付/阶段四-自测-curl.md)。
> 库存口径按 Wiki 补充澄清：直扣 `product.stock`。

---

## 1. 创建结算会话（A 的端点，作为前置条件）

```bash
curl -s -X POST "http://localhost:8080/checkout_sessions" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19" \
  -H "Idempotency-Key: 11111111-1111-4111-8111-111111111111" \
  -H "Content-Type: application/json" \
  -d '{
    "buyer": {"id":"buyer-01","name":"测试买家","email":"buyer01@example.com"},
    "line_items": [{"id":"P-6-STD","quantity":2}],
    "currency": "CNY"
  }'
```

预期：201，记下 `id` 为 `CS_ID`。本步不传 `callback_url`，避免阶段四回调干扰阶段三观察。

## 2. complete 下单（手机号 + 收货地址）

```bash
curl -s -X POST "http://localhost:8080/checkout_sessions/${CS_ID}/complete" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19" \
  -H "Idempotency-Key: 22222222-2222-4222-8222-222222222222" \
  -H "Content-Type: application/json" \
  -d '{
    "buyer": {"phone":"13912345678"},
    "shipping_address": {
      "recipient": "张三",
      "phone": "13912345678",
      "address": "浙江省杭州市西湖区文三路 1 号"
    }
  }'
```

预期：200，`status=completed`，`order.id`、`order.checkout_session_id`、`order.permalink_url` 均有值。`13912345678` 未注册时会自动创建 `buyer_account`（用户名=手机号），订单归属该新账号。

> A2 会话创建已按补充澄清统一 buyer 四字段（含 `phone`）并落库 `buyer_phone`；`complete` 传 `buyer.phone` 时覆盖，不传时优先用会话快照，A/C 口径已对齐。

## 3. 查询权威状态（A 的端点）

```bash
curl -s "http://localhost:8080/checkout_sessions/${CS_ID}" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19"
```

预期：`status=completed`，`links` 仅 `self`，仍带 `order`。

## 4. 重复 complete（不同幂等键）

```bash
curl -s -X POST "http://localhost:8080/checkout_sessions/${CS_ID}/complete" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19" \
  -H "Idempotency-Key: 33333333-3333-4333-8333-333333333333" \
  -H "Content-Type: application/json" \
  -d '{}'
```

预期：200，返回的 `order.id` 与第 2 步一致；数据库订单数与库存不再变化。

## 5. 库存不足

```bash
curl -s -X POST "http://localhost:8080/checkout_sessions" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19" \
  -H "Idempotency-Key: 44444444-4444-4444-8444-444444444444" \
  -H "Content-Type: application/json" \
  -d '{"line_items":[{"id":"P-2-STD","quantity":999}],"currency":"CNY"}'

# 用上一步返回的 id 调 complete
curl -s -X POST "http://localhost:8080/checkout_sessions/${CS_ID_2}/complete" \
  -H "Authorization: Bearer grp13-local-dev-key" \
  -H "API-Version: 2026-11-19" \
  -H "Idempotency-Key: 55555555-5555-4555-8555-555555555555" \
  -H "Content-Type: application/json" \
  -d '{}'
```

预期：409 `STOCK_NOT_ENOUGH`，不生成订单、不扣库存；会话仍为 `in_progress`，可调整数量后复用。

## 6. 阶段三对账 SQL

```sql
SELECT id, status, order_id, order_no, completed_at
FROM agent_checkout_session WHERE id = '${CS_ID}';

SELECT id, order_no, status, total_amount,
       buyer_account_id, address_name, address_phone, address_detail
FROM orders WHERE order_no = '${ORDER_NO}';

SELECT COUNT(*) AS order_count FROM orders WHERE order_no = '${ORDER_NO}';
-- 第 2 步与第 4 步都返回同一订单，此处应为 1

SELECT id, username, phone FROM buyer_account WHERE phone = '13912345678';
-- 未注册手机号应自动建号，username = phone

SELECT p.stock
FROM product p JOIN product_sku s ON s.product_id = p.id
WHERE s.sku_code = 'P-6-STD';
-- 数量 2 的 complete 成功后 product.stock 应减少 2，重复 complete 不再减少
```
