# C-交付 · 调用示例（curl）

> 以下示例假设服务地址 `http://localhost:8080`，Agent Key `grp13-local-dev-key`，版本 `2026-11-19`。
> Windows PowerShell 请使用 `curl.exe`（`curl` 是 `Invoke-WebRequest` 的别名）。

公共头：

```
Authorization: Bearer grp13-local-dev-key
API-Version: 2026-11-19
```

---

## 1. 创建购物车（201）

```bash
curl.exe -i -X POST http://localhost:8080/carts ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: 8f3c1d2e-aaaa-bbbb-cccc-1234567890ab" ^
  -H "Content-Type: application/json" ^
  -d "{\"line_items\":[{\"id\":\"P-1-256G-BK\",\"quantity\":2},{\"id\":\"P-6-SALE\",\"quantity\":1}],\"buyer\":{\"email\":\"buyer@example.com\"}}"
```

响应要点：

```json
{
  "id": "cart_...",
  "line_items": [
    { "id": "li_...", "item": { "id": "P-1-256G-BK", "name": "...", "unit_amount": 599900 },
      "quantity": 2, "totals": [ { "type": "subtotal", "amount": 1199800 } ], "available": true }
  ],
  "buyer": { "email": "buyer@example.com" },
  "currency": "CNY",
  "totals": [ { "type": "subtotal", "amount": 1329700 }, { "type": "total", "amount": 1329700 } ],
  "continue_url": "http://localhost:8080/cart/cart_...",
  "expires_at": "2026-12-14T05:30:00Z"
}
```

创建空购物车：`-d "{}"`（`line_items` 可省略）。

---

## 2. 查询购物车（200）

```bash
curl.exe -i http://localhost:8080/carts/cart_xxx ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19"
```

不存在 / 已取消 / 已过期：

```json
{ "type": "invalid_request", "code": "CART_NOT_FOUND", "message": "购物车不存在或已过期", "param": "$.id" }
```

---

## 3. 全量替换 line_items（200）

```bash
curl.exe -i -X PUT http://localhost:8080/carts/cart_xxx ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Content-Type: application/json" ^
  -d "{\"line_items\":[{\"id\":\"P-5-STD\",\"quantity\":3}]}"
```

- `line_items: []` → 清空购物车；
- 不传 `buyer` → 保留原邮箱；
- 任一 SKU 不可售 → 整单 404，原购物车不变。

---

## 4. 取消购物车（200）

```bash
curl.exe -i -X POST http://localhost:8080/carts/cart_xxx/cancel ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: 5b1e9c7a-1111-2222-3333-abcdefabcdef"
```

返回取消前的最终快照；之后 `GET /carts/cart_xxx` → 404。

---

## 5. 幂等重放

用**同一个** `Idempotency-Key` 与**相同**请求体重发一次创建请求：

```bash
curl.exe -i -X POST http://localhost:8080/carts ^
  -H "Authorization: Bearer grp13-local-dev-key" ^
  -H "API-Version: 2026-11-19" ^
  -H "Idempotency-Key: 8f3c1d2e-aaaa-bbbb-cccc-1234567890ab" ^
  -H "Content-Type: application/json" ^
  -d "{\"line_items\":[{\"id\":\"P-1-256G-BK\",\"quantity\":2},{\"id\":\"P-6-SALE\",\"quantity\":1}],\"buyer\":{\"email\":\"buyer@example.com\"}}"
```

响应与首次完全一致，并带：

```
Idempotent-Replayed: true
```

---

## 6. 常见错误

| 请求 | 结果 |
|---|---|
| 无 `Authorization` | 401 `UNAUTHORIZED` |
| 无 `API-Version` | 400 `INVALID_PARAMS`（`param=@header.API-Version`） |
| POST 无 `Idempotency-Key` | 400 `INVALID_PARAMS`（`param=@header.Idempotency-Key`） |
| `quantity=0` / `1000` | 400（`param=$.line_items[0].quantity`） |
| SKU 不存在或已下架 | 404 `PRODUCT_NOT_FOUND`（`param=$.line_items[0].id`） |
| 同一 SKU 出现两次 | 400（`param=$.line_items[1].id`） |
| `buyer.email` 非法 | 400（`param=$.buyer.email`） |
| 访问已取消的 cart | 404 `CART_NOT_FOUND` |
