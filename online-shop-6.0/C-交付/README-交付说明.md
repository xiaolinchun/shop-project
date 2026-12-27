# C-交付 · 阶段二购物车

> 责任人：C　｜　阶段：Agent 智能体架构升级
> 交付标准（分工）：阶段二 cart 全套接口与自测。
> 依赖：A 交付的 SKU 方案 / ACP 字段对照表 / 库存价格口径；B 交付的通用中间件（鉴权、版本头、幂等、统一异常、feed）。

> 本目录仅记录阶段二购物车交付；阶段三/四 complete、订单同步与回调交付见 [`C2-交付/README-交付说明.md`](../C2-交付/README-交付说明.md)。

---

## 1. 交付物清单

| 类别 | 位置 | 说明 |
|---|---|---|
| 接口代码 | `mall-back-v4-copy/src/main/java/com/shop/online_shop/agent/cart/` | Controller + Service + DTO（4 个端点） |
| 实体 / Mapper | `agent/entity/AgentCart.java`、`AgentCartItem.java`、`mapper/AgentCartMapper.java`、`AgentCartItemMapper.java` | 新增表，不改 Web 购物车表 |
| 建表 SQL | `C-交付/sql/01-agent-cart-tables.sql` | MySQL 8，可重复执行，含校验与回滚 |
| 接口说明 | `C-交付/01-购物车接口实现说明.md` | 字段契约、状态与异常、设计决策 |
| 自测脚本 | `C-交付/test-agent-cart.ps1` | 对运行中服务做 25 项黑盒自测 |
| 自测结果 | `C-交付/验收材料.md` | 23 项集成测试 + 全量回归 149 项实际结果 |
| 调用示例 | `C-交付/调用示例-curl.md` | 创建 / 查询 / 替换 / 取消 / 重放 |
| 发现文档 | `AgentWellKnownController.java`（修改 2 行） | `capabilities.services` 增 `carts`，`endpoints.carts` 指向 `/carts` |
| 配置 | `application.yml`（新增 1 行） | `app.agent.cart-ttl-days: 7` |

**对 B 已有代码只做增量修改，未改动中间件行为**；Web 端既有 15 个购物车测试、以及 B 的 9 个中间件测试全部保持通过。

---

## 2. 接口清单（4 个）

| 方法 | 路径 | 说明 | 成功码 | 主要错误 |
|---|---|---|---|---|
| POST | `/carts` | 创建购物车（`line_items` 可空） | **201** | 400 INVALID_PARAMS / 404 PRODUCT_NOT_FOUND |
| GET | `/carts/{id}` | 查询购物车并重新估算价格 | 200 | 404 CART_NOT_FOUND |
| PUT | `/carts/{id}` | 全量替换 `line_items` | 200 | 400 INVALID_PARAMS / 404 CART_NOT_FOUND / 404 PRODUCT_NOT_FOUND |
| POST | `/carts/{id}/cancel` | 取消购物车（返回取消前最终状态） | 200 | 404 CART_NOT_FOUND |

请求/响应示例、字段含义见 [01-购物车接口实现说明.md](./01-购物车接口实现说明.md)。

### 复用 B 的中间件（不重复实现）

`AgentWebConfig` 的阶段二路径 `/carts/**` 已在 B 阶段预注册，因此四个端点自动具备：

- `Authorization: Bearer <agent-key>` → 缺失/错误 401 `UNAUTHORIZED`；
- `API-Version: 2026-11-19` → 缺失/不匹配 400 `INVALID_PARAMS`；
- `POST` 必带 `Idempotency-Key` → 缺失 400；同键重放返回首次响应并置 `Idempotent-Replayed: true`；
- 统一异常结构 `{type, code, message, param}`；
- 请求体大小上限、请求体缓存。

> PUT 是否要求幂等键：B 的中间件按「所有 POST 必带」落地，PUT 不强制。C 侧不在 Controller 重复校验，避免与中间件行为不一致；该差异已登记在实现说明「与 A 文档的差异」一节。

---

## 3. 实现要点

1. **商品数据单一来源**：全部通过 `AgentSkuMapper` 查 `v_agent_sku_sellable`，不直查 `product`、不自行拼价格（A-交付/03）。
2. **价格估算**：`unit_amount` = **查询时点**的适用价（活动期内取 `sale_price_cents`，否则 `price_cents`），整数「分」；每次 GET/PUT 都重新估算，不做成交锁价。
3. **不碰库存**：Cart 不扣减、不预占、不产生库存流水；库存可行性留给 CHECKOUT。
4. **行快照兜底**：`agent_cart_item` 保存写入时的 `sku_name` / `unit_price_cents`。加购后商品下架或删除时，GET 仍返回该行并标记 `available=false`，不静默删除（A-交付/03 §5）。`available` 为附加字段，协议消费方可忽略。
5. **PUT 全量替换且整单原子**：先解析校验全部 SKU，任一不可售即 404，原购物车保持不变（事务 + 先校验后删行）。
6. **取消语义**：`status=CANCELED` 保留数据用于审计/排查；之后 `GET` 与再次取消（新幂等键）均 404。
7. **过期**：`expires_at = created_at + 7 天`（可配），过期按 404 处理，不做物理删除。
8. **ID**：`cart_` / `li_` + UUID（去连字符），不暴露数据库自增 id；PUT 后行 id 全部重新生成（协议允许客户端把购物车整体视为新资源）。

---

## 4. 自测结果

### 4.1 集成测试（H2，随 `mvn test` 执行）

```
Tests run: 23, Failures: 0, Errors: 0, Skipped: 0  -- AgentCartApiTest
Tests run: 149, Failures: 0, Errors: 0, Skipped: 0 -- 全量回归
BUILD SUCCESS
```

覆盖：中间件复用、201/200/404/400 状态码、行结构与金额、活动价、数量与邮箱校验、重复行、不存在/下架 SKU、PUT 原子替换、取消后 404、幂等重放、改价后重估、下架后行保留。

明细见 [验收材料.md](./验收材料.md)。

### 4.2 黑盒自测脚本

服务启动后执行：

```powershell
powershell -ExecutionPolicy Bypass -File .\C-交付\test-agent-cart.ps1 `
  -BaseUrl http://localhost:8080 -ApiKey grp13-local-dev-key
```

脚本会先调用 feed 取一个真实在售 SKU，再完成创建/查询/替换/取消/重放/发现文档共 25 项检查；全部 PASS 时退出码 0。
不同环境只需改 `-BaseUrl`、`-ApiKey`（或 `-SkuId` 指定商品）。

---

## 5. 上线步骤

1. 执行 `C-交付/sql/01-agent-cart-tables.sql`（确认 A 的 SKU 表与视图已存在）。
2. `mvn -DskipTests package` 部署；无需改动 Nginx 路径（`/carts` 与既有 `/api/agent` 同级）。
3. 配置 `app.agent.cart-ttl-days`（默认 7）与 `app.agent.public-base-url`（`continue_url` 使用）。
4. 用 `test-agent-cart.ps1` 冒烟，确认发现文档 `endpoints.carts` 已出现。

---

## 6. 未纳入本期（已登记）

**Web 购物车 → Agent Cart 的「接手」映射未实现。**
A-交付/02 提出「人在 Web 逛、智能体结算」的混合流程属可选项；本期 C 的分工是 4 个协议端点，且该映射需要额外的「Web 登录态 → Cart id」兑换接口与库存/价格口径转换，涉及契约外能力。建议阶段三设计：`POST /carts/import`（凭 Web 会话一次性换取 agent cart id），或在 CHECKOUT 阶段由后端按 buyer email 合并，均不应让 `GET /carts/{id}` 直接接受 Web cart 的自增 id。
