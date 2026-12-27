# A-04 · ACP 字段对照表（阶段一 + 阶段二）

> 责任人：A（总负责人）
> 协议依据：[courswise Wiki「接入协议」](https://github.com/sebestp/coursewise/wiki/%E6%8E%A5%E5%85%A5%E5%8D%8F%E8%AE%AE)（对齐 OpenAI / Stripe ACP）
> 当前范围：**阶段 1 商品 feed + 阶段 2 购物车**；阶段 3 结算暂不实现，仅在第 8 节保留占位说明。

---

## 1. 通用约定映射

| 协议约定 | 本系统落点 | 实现方 | 说明 |
|---|---|---|---|
| `Authorization: Bearer <key>` | 中间件校验自生成 API Key | B | 不是买家登录 token；买家 token 只用于 Web |
| `Idempotency-Key` | 所有 POST 必带，UUID v4，≤255 字符 | B | 重复请求返回缓存响应，并加响应头 `Idempotent-Replayed: true` |
| `API-Version: 2026-11-19` | 中间件校验版本头 | B | 课程统一协议版本 |
| 金额整数「分」 | `product_sku.price_cents` / `sale_price_cents` | A 模型 + B/C | `分 = ROUND(元 × 100)`，禁止浮点 |
| 货币 | 固定 `CNY`（ISO 4217） | B/C | 不放在单个商品里，放在 Cart 顶层 |
| 时间 | ISO 8601 UTC | B/C | 数据库为本地 `DATETIME`，输出前转 UTC，如 `2026-11-19T10:00:00Z` |
| 错误对象 | `{type, code, message, param}` | B | 见第 7 节，`code` 为大写枚举 |

---

## 2. 发现文档 `GET /.well-known/acp.json`

协议第 1 节要求暴露发现文档，平台据此了解能力与入口。**阶段一先给 `product_feed`，阶段二补 `carts`；未实现的 `checkout` 不要写进 capabilities**。

| 协议字段 | 取值 | 说明 |
|---|---|---|
| `name` | `第13组·在线商城`（按实际组号） | 商城名称 |
| `protocol.name` | `acp` | 固定 |
| `protocol.supported_versions` | `["2026-11-19"]` | 固定 |
| `transports` | `["rest"]` | 固定 |
| `capabilities.services` | 阶段一 `["product_feed"]`；阶段二加 `"carts"` | **不要提前声明 checkout** |
| `endpoints.product_feed` | `https://{公网域名}/api/agent/feed` | E 提供域名 |
| `endpoints.carts` | `https://{公网域名}/carts` | 阶段二补 |
| `endpoints.checkout_sessions` | 阶段三再补 | 暂不写 |

> `BOOK` 占位：域名与端口由 E 确定，A 负责在平台「商家注册表」同步。

---

## 3. 阶段 1 · 商品 Feed 字段映射

接口：`GET /api/agent/feed?page=1&size=50`

数据源：`v_agent_sku_feed`（`sql/02-agent-product-views.sql`），**行粒度 = SKU / 变体**。

**查询参数**：`page` 默认 1；`size` 默认 50，**上限 100**（协议规定，注意不是 200）。

**响应外层**（不是 `list`）：

```json
{ "page": 1, "size": 50, "total": 120, "products": [ ... ] }
```

| 协议字段 | 本系统来源（视图列） | 类型 | 口径 / 备注 |
|---|---|---|---|
| `id` | `id`（= `sku_code`） | string 必填 | **变体级全局唯一**，结算时引用它；如 `P-1-256G-BK` |
| `sku` | `sku`（= `sku_code`） | string 可选 | 协议为可选；本项目输出同值便于对账，也可省略 |
| `name` | `name` | string 必填 | `product.name` + 规格名，如「iPhone 15 256G 黑色钛金属」 |
| `price` | `current_price_cents` | int 分 必填 | **适用价**：活动期内取活动价，否则发布价 |
| `stock` | `stock`（视图内已 = 可卖量） | int ≥0 必填 | **可卖量 = SKU 账面库存 − SKU 预占量**，下限 0 |
| `category` | `category` | string | 两级全名「一级 / 二级」，与 Web 一致 |
| `description` | `description` | string | 建议纯文本化（去掉 HTML 标签）后再输出 |
| `images` | `images` | string[] | JSON 数组，第一条为主图 |
| `attributes` | `attributes` | object | 每个 SKU 只描述**自身固定规格**（如 `{"颜色":"黑","容量":"256GB"}`）；**不得**放多值枚举来代表多个变体 |
| `created_at` | `created_at` | string | ISO 8601 UTC |
| `updated_at` | `updated_at` | string | ISO 8601 UTC |

**过滤与排序（B 实现）**

- 只返回 `v_agent_sku_sellable`（SPU 与 SKU 均为 `ONLINE`）。
- `stock = 0` 的 SKU **仍返回**（智能体据此判断缺货），下架 SKU 不返回。
- 排序稳定：`published_at DESC, id ASC`，避免翻页重复/遗漏。
- 视图里的 `book_stock`、`spu_status`、`sku_status`、`product_id`、`category_id`、`published_at` 是内部字段，**不要输出**。

---

## 4. 阶段 2 · 购物车字段映射

端点：`POST /carts`、`GET /carts/{id}`、`PUT /carts/{id}`、`POST /carts/{id}/cancel`

### 4.1 请求字段

| 协议字段 | 本系统处理 | 口径 |
|---|---|---|
| `line_items[].id` | `sku_code`，校验存在于 `v_agent_sku_sellable` | **注意字段名是 `id`，不是 `sku`**；不接受 `product_id` |
| `line_items[].quantity` | 数量 | 1~999；`PUT` 为**全量替换** |
| `buyer.email` | 购物车归属信息，原样保存 | 可选；仅用于关联，不做登录 |
| `currency`（仅 checkout） | — | Cart 请求不带 currency，响应固定 `CNY` |

### 4.2 响应结构（创建 201 / 查询 200 / 更新 200 / 取消 200）

```json
{
  "id": "cart_abc123",
  "line_items": [
    {
      "id": "li_1",
      "item": { "id": "P-1-256G-BK", "name": "iPhone 15 256G 黑色钛金属", "unit_amount": 599900 },
      "quantity": 1,
      "totals": [ { "type": "subtotal", "amount": 599900 } ]
    }
  ],
  "buyer": { "email": "buyer@example.com" },
  "currency": "CNY",
  "totals": [
    { "type": "subtotal", "amount": 599900 },
    { "type": "total", "amount": 599900 }
  ],
  "continue_url": "https://{域名}/cart/cart_abc123",
  "expires_at": "2026-12-13T12:00:00Z"
}
```

| 协议字段 | 本系统来源 | 口径 |
|---|---|---|
| `id` | C 生成的 `cart_xxx` | 不暴露自增 id |
| `line_items[].id` | C 生成的行 id `li_xxx` | 每次全量替换后重新生成 |
| `line_items[].item.id` | `sku_code` | 与 feed 的 `id` 一致 |
| `line_items[].item.name` | 视图 `name` | 展示快照 |
| `line_items[].item.unit_amount` | 视图 `current_price_cents` | 估算单价（分） |
| `line_items[].quantity` | 请求值 | 1~999 |
| `line_items[].totals[].type` | 固定 `subtotal` | |
| `line_items[].totals[].amount` | `unit_amount × quantity` | 整数分 |
| `buyer` | 请求原样 | 可空 |
| `currency` | 固定 `CNY` | |
| `totals[]` | `subtotal` / `total` | 无运费，两者相等 |
| `continue_url` | Web 购物车页 | 域名由 E 提供 |
| `expires_at` | 创建时间 + TTL | 建议 7 天；过期后 GET 返回 404 |

**行为约束**

- Cart **不扣库存、不预占、不触发支付、无状态机**；价格是估算值。
- `POST /carts/{id}/cancel`：返回取消前的最终状态；之后访问该 id 返回 `404 CART_NOT_FOUND`。
- `PUT` 全量替换 `line_items`；请求中的 SKU 必须全部可售，任一不可售则整体失败（`PRODUCT_NOT_FOUND` 或 `INVALID_PARAMS`）。
- 混合流程：Web 端已有购物车可由 C 影射为 Cart 资源，agent 通过 `GET /carts/{id}` 接手；具体映射由 C 设计并在 README 登记。

---

## 5. 给购物车的商品数据支撑契约（A → C）

C 的 4 个购物车接口**只允许**通过以下契约取商品数据，禁止直查 `product` 或自算价格/库存。

| 需求 | 数据来源 | 规则 |
|---|---|---|
| SKU 是否存在 / 可售 | `v_agent_sku_sellable` | 查不到 → 404 或整单失败 |
| 当前估算单价 | `current_price_cents` | 活动期内自动取活动价 |
| 可卖量 | `stock`（视图内已为可卖量） | 仅提示用；**加购/改量不限制、不扣减** |
| 商品名 / 图片 / 属性 | `name` / `images` / `attributes` | 直接展示 |
| 行小计 | `current_price_cents × quantity` | 服务端整数运算 |
| 下架判断 | 记录是否仍在 `v_agent_sku_sellable` | 不在 → 该行不可售 |

---

## 6. 幂等与响应头

| 项 | 规定 |
|---|---|
| 必带端点 | 所有 POST：`POST /carts`、`POST /carts/{id}/cancel`（阶段二）；阶段一 feed 为 GET，无需 |
| Key 格式 | UUID v4，≤255 字符 |
| 重复请求 | 返回首次缓存响应，**不重复建车/取消** |
| 响应头 | 重复请求加 `Idempotent-Replayed: true` |
| 存储 | 建议 `agent_idempotency(idem_key, endpoint, request_hash, response_code, response_body, created_at)`，保留 ≥ 24h |

---

## 7. 错误对象映射（严格按协议）

| HTTP | type | code | 本系统触发场景 |
|---|---|---|---|
| 401 | `invalid_request` | `UNAUTHORIZED` | 缺少/错误 API Key |
| 400 | `invalid_request` | `INVALID_PARAMS` | 参数缺失/格式错误/`size > 100`/数量越界 |
| 404 | `invalid_request` | `PRODUCT_NOT_FOUND` | feed 引用的 SKU 不存在，购物车行 SKU 不存在 |
| 409 | `invalid_request` | `STOCK_NOT_ENOUGH` | 阶段三使用；阶段二加购不校验库存 |
| 404 | `invalid_request` | `SESSION_NOT_FOUND` | 阶段三使用 |
| 404 | `invalid_request` | `CART_NOT_FOUND` | 购物车不存在 / 已过期 / 已取消 |
| 409 | `request_not_idempotent` | `ORDER_ALREADY_EXISTS` | 阶段三幂等冲突返回原订单 |
| 500 | `processing_error` | `INTERNAL_ERROR` | 未捕获异常 |

```json
{ "type": "invalid_request", "code": "CART_NOT_FOUND",
  "message": "购物车不存在或已过期", "param": "$.id" }
```

> `param` 用 JSONPath 风格，如 `$.line_items[0].quantity`；**禁止**把中文提示塞进 `code`。

---

## 8. 阶段 3 · 结算（暂不实现，仅登记）

协议第 4 节定义了 5 个端点与 `in_progress / completed / canceled` 三段状态，`complete` 时校验并扣减库存，响应带 `order { id, checkout_session_id, permalink_url }`。**本期不实现，相关字段映射与库存裁定待阶段三启动时单独评审**，避免与现有 Web 支付链路冲突。

---

## 9. 协议核对结论

已按 Wiki 修正以下此前误判：

- feed 外层是 `{page,size,total,products}`，不是 `list`；`size` 上限 100。
- 购物车行标识是 `id`（变体 id），不是 `sku`。
- Cart 无 `status` 字段；取消后再访问返回 404。
- checkout 状态为 `in_progress / completed / canceled`，不是 `not_ready_for_payment` 那一套。
- 错误码为大写枚举（`UNAUTHORIZED` / `INVALID_PARAMS` / `PRODUCT_NOT_FOUND` / `CART_NOT_FOUND` 等），`type` 只有 `invalid_request` / `request_not_idempotent` / `processing_error`。
- 所有 POST 幂等重放需加响应头 `Idempotent-Replayed: true`。
- 需额外提供 `/.well-known/acp.json` 发现文档。
