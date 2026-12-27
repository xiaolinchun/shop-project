# B2-交付 · 交付说明（阶段三更新/取消 + 阶段四消息流与商家智能体）

> 责任人：B ｜ 第二次分工范围：**阶段 3 更新 / 取消 + 阶段 4 消息流**
> 工作目录：`mall-back-v4-copy`
> 协议依据：
> - GitHub Wiki「Agent+ 智能体架构升级需求」
> - GitHub Wiki「接入协议」§1 / §4 / §6 / §7 / §8
> - GitHub Wiki「Agent+ 需求与协议 · 补充澄清」§五（405、API-Version、幂等缓存、发现文档 checkout）
> - `A2-交付/04-结算会话表模型与字段映射.md` §11（结算会话表模型与字段映射）

---

## 一、交付物清单

### 1. 源码（新增 / 修改）

```
mall-back-v4-copy/src/main/java/com/shop/online_shop/
├── agent/
│   ├── AgentErrorCode.java                        改：新增 SESSION_NOT_CANCELABLE(405)、MESSAGE_NOT_FOUND(404)
│   ├── AgentWellKnownController.java              改：发现文档开启 checkout + checkout_sessions 端点
│   ├── checkout/
│   │   ├── AgentCheckoutSessionUpdateService.java 新：POST /{id} 更新 + POST /{id}/cancel 取消
│   │   ├── AgentCheckoutMessageService.java       新：消息流模块（追加 / 更新 / 查询 / 取消系统消息）
│   │   ├── AgentCheckoutSessionController.java    改：挂载 update / cancel / messages 端点
│   │   └── dto/
│   │       ├── AgentCheckoutSessionUpdateRequest.java   新：{ line_items }
│   │       ├── AgentCheckoutMessageRequest.java         新：消息追加 { role,type,content,param }
│   │       └── AgentCheckoutMessageUpdateRequest.java   新：消息更新 { content,type,param }
│   ├── chat/
│   │   ├── AgentChatController.java               新：POST /api/agent/chat
│   │   ├── AgentChatService.java                  新：校验、商品检索、提示词、多轮历史、消息持久化
│   │   ├── AgentChatModelClient.java              新：大模型客户端抽象
│   │   ├── AgentChatModelMessage.java             新：模型消息 record(role,content)
│   │   ├── DeepSeekChatModelClient.java           新：DeepSeek（国产大模型）chat/completions 接入
│   │   └── dto/AgentChat{Request,Response,Context,HistoryMessage}.java 新：协议 §6 请求/响应
│   ├── entity/AgentChatMessage.java               新：agent_chat_message 实体
│   ├── middleware/AgentAuthInterceptor.java       改：API-Version 缺失/失配 param=$.headers.API-Version
│   ├── middleware/AgentIdempotencyInterceptor.java 改：complete 同键异体冲突 409 返回原订单对象 + Idempotent-Replayed
│   └── task/AgentIdempotencyCleanupTask.java      改：幂等缓存保留至对应结算会话终态才清理
├── mapper/AgentChatMessageMapper.java             新：对话消息 Mapper
└── resources/application.yml                      改：追加 app.agent.chat.*（DeepSeek Key 用环境变量注入）
```

测试与库表：

```
src/test/java/com/shop/online_shop/agent/
├── checkout/AgentCheckoutUpdateCancelApiTest.java 新：11 项（更新/取消/补充澄清/缓存保留）
├── checkout/AgentCheckoutMessageApiTest.java      新：5 项（消息追加/查询/更新/校验/中间件）
└── chat/AgentChatApiTest.java                     新：8 项（chat 契约/多轮/回退/校验/失败/幂等）

src/test/resources/schema-h2.sql                   改：追加 agent_chat_message 表
```

> 改动 `AgentFeedContractApiTest` F20：发现文档由“不含 checkout”改为断言
> `services` 含 `product_feed/carts/checkout`，`endpoints.checkout_sessions` 存在。
> 同时把既有测试中 `param=@header.API-Version` 断言同步为 `$.headers.API-Version`（F03/F04、中间件、会话、购物车契约）。
> `B-交付/` 中阶段一文档与 `test-agent-phase1.ps1` 的对应口径也已同步更新。

### 2. 交付文档与脚本（本目录）

```
B2-交付/
├── README-交付说明.md             本文件（总览 + 变更清单 + 联调/部署说明）
├── 状态机文档.md                  会话状态机、状态迁移、错误码、并发与副作用
├── 消息结构规范.md                统一消息结构、角色/类型、seq、扩展接口与持久化表
├── 阶段三-交付说明.md             更新 / 取消实现口径 + 补充澄清落地说明
├── 阶段四-交付说明.md             消息流模块 + /api/agent/chat + DeepSeek 接入
├── 阶段三-自测-curl.md            更新 / 取消 / 消息接口 curl 示例与预期
├── 阶段四-自测-curl.md            chat / 消息流 curl 示例、SQL 对账、DeepSeek 配置
├── 阶段三-验收材料.md             实跑测试结果（更新/取消）
├── 阶段四-验收材料.md             实跑测试结果（消息流/chat）
├── 验收材料.md                    总览与全量回归（264/264 PASS）
├── test-agent-phase3.ps1          阶段三黑盒冒烟（更新/取消/消息/状态拦截）
├── test-agent-phase4.ps1          阶段四黑盒冒烟（消息流/chat，真实大模型需注入 Key）
└── sql/02-agent-chat-message-table.sql  阶段四对话消息建表脚本（MySQL）
```

---

## 二、接口总览（本部分新增）

| 方法 | 路径 | 说明 | 权限 |
|---|---|---|---|
| `POST` | `/checkout_sessions/{id}` | 全量更新 `line_items`、重算金额 | 中间件：Bearer + Version + Idempotency |
| `POST` | `/checkout_sessions/{id}/cancel` | 取消会话（`canceled`，不扣库存） | 同上 |
| `GET` | `/checkout_sessions/{id}/messages` | 查询会话消息（按 `seq`） | Bearer + Version |
| `POST` | `/checkout_sessions/{id}/messages` | 追加消息（201） | Bearer + Version + Idempotency |
| `PATCH` | `/checkout_sessions/{id}/messages/{messageId}` | 更新消息 `content/type/param` | Bearer + Version |
| `POST` | `/api/agent/chat` | 商家智能体问答（DeepSeek） | Bearer + Version + Idempotency |

> `/checkout_sessions/**` 与 `/api/agent/**` 均已在 B 阶段一的 `AgentWebConfig.AGENT_PATHS` 中预注册，
> 新增端点自动继承统一鉴权 / 版本头 / 幂等，无需额外配置。

### 发现文档（`GET /.well-known/acp.json`）

B2 起按 Wiki 补充澄清 §五.2 开启 `checkout`：

```json
{
  "capabilities": { "services": ["product_feed", "carts", "checkout"] },
  "endpoints": {
    "product_feed": ".../api/agent/feed",
    "carts": ".../carts",
    "checkout_sessions": ".../checkout_sessions"
  }
}
```

---

## 三、关键口径与决策

1. **终态禁止更新**：`completed / canceled` 会话调用更新 → `400 INVALID_PARAMS`，`param=$.id`，明细与金额不变；过期/不存在 → `404 SESSION_NOT_FOUND`。
2. **取消错误码**：`completed / canceled` 调取消 → `405 SESSION_NOT_CANCELABLE`（`type=invalid_request`、`param=$.id`）；过期/不存在 → `404 SESSION_NOT_FOUND`。
3. **更新重算**：单价取更新时点 `v_agent_sku_sellable.current_price_cents` 刷新行快照；全部金额为整数分；不覆盖创建时的 `idempotency_key` / `request_hash`，不改 `expires_at`，不重置会话有效期。
4. **取消不扣库存**：不触碰 `product.stock`，不生成 `orders`；仅状态置 `canceled`、写 `canceled_at`，并追加一条 `system/info` 消息「结算会话已取消」。
5. **并发**：更新 / 取消均使用 `SELECT ... FOR UPDATE` 锁定 `agent_checkout_session` 行，与 C 的 `complete` 串行化。
6. **补充澄清落地**（Wiki §五）：
   - API-Version 参数定位 `$.headers.API-Version`；
   - 幂等缓存按 `(idem_key, endpoint)` 作用域隔离，同 key 跨接口互不干扰；
   - 缓存至少保留至对应结算会话终态（清理任务跳过未终态/未过期会话的响应缓存）；
   - `complete` 同键异体冲突（409 `ORDER_ALREADY_EXISTS`）返回原订单对象（结构同协议 4.4 的 complete 响应）并带 `Idempotent-Replayed: true`。
7. **消息结构统一**：结算会话消息（`agent_checkout_message`）与商家智能体对话消息（`agent_chat_message`）统一 `id/seq/role/type/content/param/created_at` 语义；详情见 [`消息结构规范.md`](./消息结构规范.md)。
8. **阶段四大模型**：强制走 DeepSeek（国产大模型，`deepseek-chat`），API Key 仅由环境变量 `DEEPSEEK_API_KEY` 注入；未配置 Key 时 `/api/agent/chat` 返回 `500 INTERNAL_ERROR`，不降级为纯规则应答。集成测试用 `@MockBean AgentChatModelClient` 隔离外部网络，真实大模型验收按下文第 5 节启动。

---

## 四、测试与回归

| 测试类 | 数量 | 覆盖 |
|---|---:|---|
| `AgentCheckoutUpdateCancelApiTest` | 11 | 更新成功/校验/终态拦截/中间件/幂等；取消成功/校验/库存不变/幂等；complete 冲突原订单；缓存保留至终态 |
| `AgentCheckoutMessageApiTest` | 5 | 追加 seq/默认 type、取消系统消息、PATCH 更新、参数校验、中间件与过期 |
| `AgentChatApiTest` | 8 | chat 契约/语料注入/消息持久化、多轮续聊、history 回退、参数校验、模型失败无半截消息、中间件、幂等、未知商品 |
| 既有测试 | 240 | 阶段一/二/三 A、C、D 及 Web 端既有用例（其中 F20 与 Version param 断言已同步） |

全量回归结果：

```
mvn -o test
Tests run: 264, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

---

## 五、部署与联调（给 E / D）

1. **数据库**：MySQL 需先执行 `B2-交付/sql/02-agent-chat-message-table.sql` 创建 `agent_chat_message`（`agent_checkout_message` 由 A2 脚本已建）。
2. **环境变量**（阶段四真实问答必配）：
   ```powershell
   $env:DEEPSEEK_API_KEY = "sk-你的DeepSeekKey"
   # 可选：$env:DEEPSEEK_MODEL = "deepseek-chat"；$env:DEEPSEEK_BASE_URL = "https://api.deepseek.com"
   ```
   `application.yml` 已内置 `app.agent.chat.*` 占位，Key 不写入仓库。
3. **冒烟脚本**（服务启动后）：
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\B2-交付\test-agent-phase3.ps1 -BaseUrl http://localhost:8080 -ApiKey grp13-local-dev-key
   powershell -ExecutionPolicy Bypass -File .\B2-交付\test-agent-phase4.ps1 -BaseUrl http://localhost:8080 -ApiKey grp13-local-dev-key
   ```
4. **给 D 的同步项**：旧 `D-交付/test-agent-d.ps1` 与测试记录中的 `@header.API-Version` 断言需改为 `$.headers.API-Version`；F20 发现文档期望值改为含 `checkout`；全量回归基线由 240 更新为 264。
5. **给 C 的衔接**：C 的订单状态镜像继续写 `agent_checkout_message`（`system/order_status`，已纳入统一消息类型）；B 的更新/取消在事务提交后通过 C 的回调模块触发预留事件 `session.updated` / `session.canceled`（`data = { "session": <权威状态> }`）。

---

## 六、交付结论

| 分工 B 交付项 | 状态 |
|---|---|
| 更新会话 `POST /checkout_sessions/{id}`（全量明细、重算金额、终态拦截） | 已完成 |
| 取消会话 `POST /checkout_sessions/{id}/cancel`（`canceled`、不扣库存、405 口径） | 已完成 |
| 状态机（`in_progress/completed/canceled/expired`）与状态机文档 | 已完成（[`状态机文档.md`](./状态机文档.md)） |
| 阶段四消息流模块（追加/更新/查询、取消系统消息、统一结构） | 已完成（[`消息结构规范.md`](./消息结构规范.md)） |
| 商家智能体 `POST /api/agent/chat` + DeepSeek 接入 + 对话消息持久化 | 已完成 |
| 补充澄清落地（405、API-Version param、幂等缓存/冲突、发现文档 checkout） | 已完成 |
| 自测脚本、调用示例、验收材料 | 已完成 |
| 全量回归 | 264/264 PASS |
