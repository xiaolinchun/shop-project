# 09 · 阶段3+4 演示材料与 Wiki 更新稿（角色 D）

## 1. 五分钟演示脚本（给平台对接人）

> 前置：后端已启动（本地 `http://localhost:18080`），`mock-agent-services.py` 已运行，或已注入真实 DeepSeek Key。
> 建议窗口：先开 PowerShell 跑脚本，同时开一个终端看 `callback-received.jsonl`。

| 时间 | 动作 | 展示点 | 预期 |
| --- | --- | --- | --- |
| 0:00–0:30 | `curl http://localhost:18080/.well-known/acp.json` | 发现文档声明 `product_feed/carts/checkout` | 200，三类端点齐全 |
| 0:30–1:00 | 运行 `test-agent-d-phase34.ps1`（可先 `-SkipChat`） | 40 条黑盒一次跑完 | 末行 `PASS 40 / FAIL 0` |
| 1:00–1:40 | 指读 D07–D13 输出 | feed→cart→会话；快照价、整数分、更新重算 | 金额 159900→319800 分 |
| 1:40–2:20 | 指读 D15–D18 | 消息追加/PATCH/权威状态一致 | `seq=1/2`，内容同步 |
| 2:20–3:10 | 指读 D19–D23 | complete 生成订单、幂等、回调 | `order.id=20261221-...`；回调到达 |
| 3:10–3:50 | 指读 D24–D26（或真实 Key 复验） | 商家智能体问答与多轮 | `answer` 非空、`products` 回显 SKU |
| 3:50–4:30 | 指读 D27–D32 | 取消分支与终态守卫 | `canceled`、405、400 |
| 4:30–5:00 | 指读 D33–D40 | 异常覆盖：鉴权/幂等/库存 | 401/400/404/409 统一错误对象 |

演示时可直接把 `04-阶段3-4-测试用例与执行记录.md` 的 D 编号念出来，平台对接人可按编号追溯。

## 2. 一键命令（可直接复制）

```powershell
# 终端 A：本地桩（无真实 Key 时用）
python "c:/Users/32827/Desktop/online-shop-4.0/D2-交付/mock-agent-services.py"

# 终端 B：后端
mvn -f "c:/Users/32827/Desktop/online-shop-4.0/mall-back-v4-copy/pom.xml" spring-boot:test-run `
  "-Dspring-boot.run.arguments=--spring.profiles.active=test --server.port=18080 --app.agent.public-base-url=http://localhost:18080 --app.agent.chat.base-url=http://127.0.0.1:19001 --app.agent.chat.api-key=dummy-for-d-test"

# 终端 C：全链路
powershell -ExecutionPolicy Bypass -File "c:/Users/32827/Desktop/online-shop-4.0/D2-交付/test-agent-d-phase34.ps1" `
  -BaseUrl "http://localhost:18080" -ApiKey "grp13-local-dev-key" -CallbackUrl "http://127.0.0.1:19002/hook"
```

## 3. 演示话术要点

1. **不是五个孤立接口**：一条会话从 feed 选品、cart 估算、checkout 快照、complete 生成 Web 订单，订单仍回商城支付/发货。
2. **权威状态**：每次响应都带 `line_items/totals/messages/links/order`，智能体无需猜状态。
3. **幂等与库存**：POST 全带 UUID v4；同键重放/异体冲突可区分；创建不扣库存，只有 complete 原子扣减。
4. **终态纪律**：completed/canceled 后禁止改明细；取消不建单不扣库存；重复 complete 返回同一订单。
5. **回调与消息**：`session.completed` 已按协议 payload 推送；订单状态镜像为 `system/order_status` 消息。
6. **国产大模型**：DeepSeek 接入；无 Key 时显式 500，不伪装成规则问答。

## 4. Wiki 更新稿（可直接粘贴）

### 4.1 阶段3+4 验收状态

```markdown
## 阶段3+4 联调验收（2026-12-21，角色 D）

- 状态：通过。全量回归 264/264 PASS；D 全链路黑盒 40/40 PASS。
- 覆盖：checkout_sessions 5 端点、消息流 3 端点、/api/agent/chat、webhook 回调，以及 feed→cart→checkout 全链路。
- 环境：H2 测试实例（MySQL 兼容模式），chat 用本地 OpenAI 兼容桩替代真实 DeepSeek；真实 Key/MySQL 由部署环境复验。
- 证据：D2-交付/04-阶段3-4-测试用例与执行记录.md、06-阶段3-4-全链路测试报告.md、test-agent-d-phase34.ps1。
```

### 4.2 接口与能力声明更新

```markdown
发现文档（/.well-known/acp.json）能力由 product_feed/carts 扩展为：
services = ["product_feed", "carts", "checkout"]
endpoints.checkout_sessions = <BASE>/checkout_sessions

新增端点：
POST /checkout_sessions/{id}                 更新明细
POST /checkout_sessions/{id}/cancel          取消会话
POST /checkout_sessions/{id}/complete        生成订单并扣库存
GET  /checkout_sessions/{id}/messages        消息查询
POST /checkout_sessions/{id}/messages        消息追加
PATCH /checkout_sessions/{id}/messages/{id}  消息更新
POST /api/agent/chat                         商家智能体（DeepSeek）
```

### 4.3 统一状态对照表

```markdown
| 场景 | HTTP | code | param |
| --- | ---: | --- | --- |
| 鉴权失败 | 401 | UNAUTHORIZED | @header.Authorization |
| 版本缺失/不符 | 400 | INVALID_PARAMS | $.headers.API-Version |
| 幂等键缺失/非 v4 | 400 | INVALID_PARAMS | @header.Idempotency-Key |
| 同键异体 | 409 | ORDER_ALREADY_EXISTS | @header.Idempotency-Key |
| 会话不存在/过期 | 404 | SESSION_NOT_FOUND | $.id |
| 更新终态会话 | 400 | INVALID_PARAMS | $.id |
| 取消终态会话 | 405 | SESSION_NOT_CANCELABLE | $.id |
| SKU 不存在/下架 | 404 | PRODUCT_NOT_FOUND | $.line_items[i].id |
| 库存不足 | 409 | STOCK_NOT_ENOUGH | $.line_items[i].quantity |
| 消息不存在 | 404 | MESSAGE_NOT_FOUND | $.message_id |
| 模型失败/未配置 | 500 | INTERNAL_ERROR | （省略） |

会话状态：in_progress → completed / canceled；expired 为派生态对外 404。
终态可 GET 与追加消息，禁止更新明细；重复 complete 返回同一订单。
```

### 4.4 已知限制

```markdown
- 回调无签名：接收方需按 event_type + session_id + order.id 自行幂等去重。
- chat 强依赖 DEEPSEEK_API_KEY，无 Key 返回 500，不降级规则问答。
- order.status_changed 与失败重试依赖定时任务，按 C2 SQL 步骤人工验收。
- 阶段1/2 遗留：continue_url 对应 Web 页面未实现；feed images 为相对路径。
```

## 5. 截图建议（演示时现场截取）

1. PowerShell 末行 `PASS 40 / FAIL 0`；
2. `callback-received.jsonl` 中 `session.completed` 的 `data.order.id`；
3. complete 响应中的 `status=completed` 与 `order.permalink_url`；
4. 发现文档 `services` 含 `checkout`；
5. chat 响应 `answer` + `products` 回显 SKU。
