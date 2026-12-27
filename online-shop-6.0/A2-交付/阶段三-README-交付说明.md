# A2-交付 · 阶段三结算会话底座 · 交付说明

> 角色：第二次分工 A（阶段三基础）
> 负责范围：`POST /checkout_sessions` 创建、`GET /checkout_sessions/{id}` 查询、`checkout_sessions` 表模型设计、基础数据模型（供 B/C/D 对齐）
> 约束：复用 B 的鉴权/版本/幂等/异常中间件；金额统一整数「分」；对齐 ACP 协议（Wiki「接入协议」§4/§5/§7）及 Wiki「Agent+ 需求与协议 · 补充澄清」
> 详细设计：`A2-交付/04-结算会话表模型与字段映射.md`
> 目录说明：本次阶段三交付物独立存放于 `A2-交付/`；前置脚本仍在 `A-交付/sql/`（01、02）、`B-交付/sql/`、`C-交付/sql/`

---

## 1. 交付物索引

| 交付要求 | 交付文件 | 状态 |
|---|---|---|
| DDL（4 张结算会话表） | [`sql/03-agent-checkout-tables.sql`](./sql/03-agent-checkout-tables.sql) | 已完成（含建表校验与回滚注释） |
| 字段映射文档 | [`04-结算会话表模型与字段映射.md`](./04-结算会话表模型与字段映射.md) | 已完成 |
| 创建 + 查询接口源码 | `mall-back-v4-copy/.../agent/checkout/*`（见 §2） | 已完成 |
| 基础数据模型（实体 / Mapper / DTO / 状态工具） | 见 §2 | 已完成 |
| 集成测试 | `AgentCheckoutSessionApiTest`（36 用例） | 全绿 |
| 自测 curl | [`阶段三-自测-curl.md`](./阶段三-自测-curl.md) | 已完成 |
| H2 测试库同步 | `src/test/resources/schema-h2.sql`（4 张表） | 已完成 |

---

## 2. 文件清单

### 2.1 新增（`mall-back-v4-copy/src/main/java/com/shop/online_shop/`）

| 文件 | 说明 |
|---|---|
| `agent/checkout/AgentCheckoutSessionController.java` | `POST /checkout_sessions`（201）、`GET /checkout_sessions/{id}`（200） |
| `agent/checkout/AgentCheckoutSessionService.java` | 创建/查询、行快照、金额计算（分）、幂等兜底、ACP 响应组装 |
| `agent/checkout/AgentCheckoutStatus.java` | 状态常量（`in_progress`/`completed`/`canceled`/`expired`）+ `isTerminal` + `isExpired` |
| `agent/checkout/dto/AgentCheckoutSessionRequest.java` | 创建请求（`buyer`/`line_items`/`currency`/扩展 `cart_id`、`callback_url`） |
| `agent/checkout/dto/AgentCheckoutBuyer.java` | 买家对象（`id`/`name`/`email`/`phone`，四字段均可选） |
| `agent/checkout/dto/AgentCheckoutLineItemInput.java` | 请求行（`id`/`quantity`，复用 C 的 `StrictIntegerDeserializer` 拒绝小数） |
| `agent/checkout/dto/AgentCheckoutSessionResponse.java` | 权威状态响应（创建/查询/后续更新/取消/complete 共用） |
| `agent/checkout/dto/AgentCheckoutLineItemResponse.java` | 响应行（`id`/`name`/`quantity`/`unit_price`/`line_total`） |
| `agent/checkout/dto/AgentCheckoutTotal.java` | 金额条目（`label`/`amount`） |
| `agent/checkout/dto/AgentCheckoutLink.java` | 链接（`rel`/`href`） |
| `agent/checkout/dto/AgentCheckoutMessageResponse.java` | 消息元素（`id`/`seq`/`role`/`type`/`content`/`param`/`created_at`） |
| `agent/checkout/dto/AgentCheckoutOrder.java` | 订单信息（`id`/`checkout_session_id`/`permalink_url`） |
| `agent/entity/AgentCheckoutSession.java` | 会话主表实体 |
| `agent/entity/AgentCheckoutSessionItem.java` | 行快照实体 |
| `agent/entity/AgentCheckoutMessage.java` | 消息实体（列名 `message_role`/`message_type`/`param_path`） |
| `agent/entity/AgentCheckoutCallbackLog.java` | 回调日志实体（供 C 使用） |
| `mapper/AgentCheckoutSessionMapper.java` | 主表 Mapper |
| `mapper/AgentCheckoutSessionItemMapper.java` | 行快照 Mapper |
| `mapper/AgentCheckoutMessageMapper.java` | 消息 Mapper |
| `mapper/AgentCheckoutCallbackLogMapper.java` | 回调日志 Mapper |

测试：`src/test/java/com/shop/online_shop/agent/checkout/AgentCheckoutSessionApiTest.java`

### 2.2 修改

| 文件 | 改动 |
|---|---|
| `src/main/resources/application.yml` | `app.agent` 新增 `checkout-session-ttl-minutes: 60` |
| `src/test/resources/schema-h2.sql` | 顶部 DROP + 新增 4 张 checkout 表（与 `sql/03` 对齐） |

### 2.3 交付文档（`A2-交付/`）

- `sql/03-agent-checkout-tables.sql` — 4 表 DDL + 校验 SQL + 回滚注释
- `04-结算会话表模型与字段映射.md` — 表模型、字段映射、流程、状态机、错误码、B/C/D 交接约定
- `阶段三-自测-curl.md` — 创建/查询/幂等/错误/自查 SQL
- `阶段三-README-交付说明.md` — 本文件

---

## 3. 接口摘要

| 端点 | 成功 | 关键行为 |
|---|---|---|
| `POST /checkout_sessions` | 201 完整权威状态 | 支持 `line_items`（协议标准）或扩展 `cart_id`（读 C 购物车生成快照）；`buyer` 四字段含 `phone` 并原样快照；单价取 `v_agent_sku_sellable.current_price_cents`（含活动价）并冻结；金额整数分；创建不校验/扣/占库存；幂等双层（B 中间件 + 会话表 `idempotency_key` 兜底） |
| `GET /checkout_sessions/{id}` | 200 完整权威状态 | 返回快照（不重新取价）、`messages`（按 `seq`）、`links`（`self`，`in_progress` 追加 `complete`）、`order`（completed 且回填 `order_no` 后）；不存在或过期 → 404 `SESSION_NOT_FOUND`（`param=$.id`）；`completed`/`canceled` 终态仍 200 |

响应扩展字段（`NON_NULL`，有值才输出）：`buyer`、`expires_at`、`order`。
错误码沿用 `AgentErrorCode`（未新增）；中间件校验 401/400/409 全部复用 B 的实现。

---

## 4. 测试与验证

环境：Java 21.0.11 / Maven 3.9.16 / Spring Boot 3.2.8 / H2（MySQL 兼容模式）+ MockMvc。

```powershell
# 仅阶段三新增用例
mvn -f d:\online-shop-4.0-v1\online-shop-4.0\mall-back-v4-copy\pom.xml -Dtest=AgentCheckoutSessionApiTest test
# 全量回归
mvn -f d:\online-shop-4.0-v1\online-shop-4.0\mall-back-v4-copy\pom.xml test
```

执行结果（2026-12-18）：

| 测试类 | 用例数 | 结果 |
|---|---|---|
| `agent.checkout.AgentCheckoutSessionApiTest`（新增） | 36 | 通过 |
| `agent.checkout.AgentCheckoutCompleteApiTest`（C2 阶段三/四） | 8 | 通过 |
| `agent.AgentFeedContractApiTest` | 20 | 通过 |
| `agent.AgentMiddlewareApiTest` | 9 | 通过 |
| `agent.cart.AgentCartApiTest` | 23 | 通过 |
| `agent.cart.AgentCartContractApiTest` | 27 | 通过 |
| `api.BuyerAccountApiTest` / `BuyerCartApiTest` / `BuyerOrderApiTest` / `BuyerProductApiTest` | 7 / 15 / 31 / 15 | 通过 |
| `api.PaymentNotifyApiTest` / `SellerApiTest` / `UploadApiTest` | 7 / 38 / 4 | 通过 |
| **合计** | **240** | **全部通过（BUILD SUCCESS）** |

新增 36 用例覆盖：

- 中间件复用：无 Authorization 401、缺幂等键 400、API-Version 不符 400、GET 鉴权；
- 创建（line_items）：201 全字段、整数分、活动价 `P-6-SALE=129900`、quantity 缺省 1 / 0 / 1000 / 小数 1.5、空行、重复 SKU、缺 id、不存在 SKU、下架 SKU、currency 非 CNY、buyer 非法（含 `phone` 超长）、`buyer.phone` 原样快照与回显、callback_url 非法、空体/非法 JSON、多行顺序、TTL=60 分钟与回调初始值；
- 创建（cart_id）：按 SKU 当前价（不采信购物车旧价）、继承购物车邮箱、与 line_items 互斥、购物车不存在/过期/取消/空车/下架 SKU；
- 幂等：同键同体重放（`Idempotent-Replayed: true`、响应一致、仅 1 会话）、同键异体 409、失败响应重放、删除幂等缓存后 DB 兜底（同体返回原会话 / 异体 409）；
- 查询：200 权威状态、404 不存在、过期 404、改价后快照冻结、completed+order（默认/自定义 permalink，links 仅 self）、canceled、messages 按 seq 排序与 UTC 时间。

---

## 5. 关键设计决策（详见 04 文档）

1. **状态对齐协议 §5**：`in_progress → completed | canceled`；`expired` 仅内部判定，不对外返回，过期 GET 返回 404 `SESSION_NOT_FOUND`；终态 `completed`/`canceled` 可读（200）。
2. **快照语义**：创建时从 `v_agent_sku_sellable` 取 `current_price_cents` 冻结为 `agent_checkout_session_item`，GET 不重新取价；`line_total = unit_price × quantity`，`subtotal = Σ line_total`，`total_cents = subtotal_cents`。
3. **创建不碰库存**：库存校验与扣减留给 C 的 `complete`（不足 409 `STOCK_NOT_ENOUGH`）。
4. **cart_id 扩展**：与 `line_items` 互斥；未传 `buyer.email` 时继承购物车邮箱；不信任购物车估算价。
5. **幂等双层**：B 中间件缓存 24h 重放/409 为第一层；`uk_checkout_session_idem` + `request_hash` + `FOR UPDATE` 为业务层兜底（缓存清理/并发穿透仍然安全）。
6. **响应严格对齐协议示例**：`totals` 用 `label` 且仅输出 `subtotal` 一条；`links` 为 `self`（+ `in_progress` 时的 `complete`）；`messages` 恒为数组。
7. **发现文档暂不声明 checkout**：既有 F20 断言发现文档不含 `checkout`；待 5 端点联调后由 B 统一开启（见 04 文档 §11.5）。
8. **buyer 四字段统一**：按补充澄清，`buyer` 支持 `id/name/email/phone`；A 只做快照与回显，`phone` 的账号归属/自动建号由 C 在 `complete` 时执行。

---

## 6. 边界与后续（交接）

| 接收方 | 待办 / 注意点 |
|---|---|
| **B** | 实现 `POST /checkout_sessions/{id}` 更新（全量替换行、重算金额、别覆盖创建时的 `idempotency_key`）与 `POST /{id}/cancel`（写 `canceled`+`canceled_at`；已 completed/canceled 再取消返回 405 `invalid_request / SESSION_NOT_CANCELABLE`，补充澄清已定码）；消息写入 `agent_checkout_message`（`seq` 自增），GET 自动带出 |
| **C** | 实现 `POST /{id}/complete`：按 SKU 快照直扣 `product.stock`（不用 `reserved_stock`，不足 409 `STOCK_NOT_ENOUGH`，整单失败、会话保持 `in_progress`）→ 按 `buyer.phone` 归属/自动建号 → 写入可选 `shipping_address` → 生成 `orders`/`order_item`（金额由分转元 `BigDecimal.valueOf(cents, 2)`，订单状态 `PENDING_PAYMENT`，后续走 Web 7 状态机，24h 超时取消回补 `product.stock`）→ 回填 `status=completed, order_id, order_no, order_permalink_url, completed_at`；响应复用 `AgentCheckoutSessionResponse` + `AgentCheckoutOrder`；回调使用主表 `callback_*` 字段与 `agent_checkout_callback_log` |
| **D** | 基于 `AgentCheckoutSessionApiTest` 的覆盖点做联调与验收：更新/取消、消息、complete（库存不足/重复 complete 不重复建单）、全链路；对账 SQL 见 `sql/03` §5 与 curl 文档 §7 |
| **E** | MySQL 按顺序执行 `A2-交付/sql/03-agent-checkout-tables.sql`，确认 §5 校验（表数量 4、金额一致性为空）；公网域名确定后回填 `app.agent.public-base-url` |

---

## 7. 快速自测

按 [`阶段三-自测-curl.md`](./阶段三-自测-curl.md) §1 → §3 → §4 → §5 顺序执行，可依次验证：创建 201（金额/快照/links）、查询 200、幂等重放（`Idempotent-Replayed: true`）、同键异体 409；再按 §6 验证常见错误与 §3.1 模拟过期 404。

---

## 8. 补充澄清对接口径（已协商确认，A2 未改他人代码）

1. `API-Version` 缺失/不匹配时 `param=$.headers.API-Version`：已协商确认，由 B 中间件实现；A2 不改 B 代码，文档按此口径登记。
2. `ORDER_ALREADY_EXISTS`(409) 返回原订单对象并带 `Idempotent-Replayed: true`：已协商确认，由 B 中间件实现；A2 不改 B 代码。
3. 405 `invalid_request / SESSION_NOT_CANCELABLE`（已 completed/canceled 再取消）：补充澄清已定码，由 B 实现。
4. Web 端手机号+验证码登录属于 Web 配套需求，不在 A2 范围；A2 只完成 buyer 四字段快照与回显。
