# A-00 · 交付说明、需求审核与阶段评审清单

> 责任人：A（总负责人）
> 分工依据：`分工.docx` — A：总负责人；SKU 改造、ACP 字段映射表、库存与价格规则制定；需求审核、进度协调、阶段评审；给购物车提供商品数据支撑
> 交付标准：SKU 拆分方案、SQL、字段对照表，统一业务口径
> 当前范围：**只做阶段 1（商品 feed）+ 阶段 2（购物车）**；阶段 3 结算暂不实现
> 协议依据：[courswise Wiki「接入协议」](https://github.com/sebestp/coursewise/wiki/%E6%8E%A5%E5%85%A5%E5%8D%8F%E8%AE%AE)

---

## 1. 交付物索引

| 分工要求 | 交付文件 | 状态 |
|---|---|---|
| SKU 拆分方案 | [`01-SKU拆分方案.md`](./01-SKU拆分方案.md) | 已完成 |
| SKU 改造 SQL | [`sql/01-sku-model-migration.sql`](./sql/01-sku-model-migration.sql) | 已执行（2026-12-06，校验通过） |
| 商品数据视图（feed / 购物车共用） | [`sql/02-agent-product-views.sql`](./sql/02-agent-product-views.sql) | 已执行（2026-12-06，可售 SKU 7 条） |
| ACP 字段对照表 | [`02-ACP字段对照表.md`](./02-ACP字段对照表.md) | 已完成 |
| 统一业务口径 | [`03-库存与价格统一口径.md`](./03-库存与价格统一口径.md) | 已完成 |
| 给购物车提供商品数据支撑 | `02-ACP字段对照表.md` 第 5 节 + `v_agent_sku_sellable` 视图 | 已完成 |

---

## 2. 执行顺序（交给 B/C/E）

1. **E**：备份 `online_shop_v4`（`mysqldump`）。
2. **A/E**：在测试库执行 `sql/01-sku-model-migration.sql`；确认末尾 5 条校验全部为 0 或空集。
3. **A/E**：执行 `sql/02-agent-product-views.sql`，`SELECT * FROM v_agent_sku_sellable LIMIT 5` 可返回数据。
4. **B**：feed 直接查询 `v_agent_sku_feed`，按 `02-ACP字段对照表.md` 第 3 节输出（外层是 `products`，不是 `list`）。
5. **C**：购物车按第 5 节契约查询 `v_agent_sku_sellable`，请求行标识用 `id`，不得直查 `product`。
6. **D**：按 `03-库存与价格统一口径.md` 第 4 节行为矩阵设计测试用例。
7. **B/E**：提供 `GET /.well-known/acp.json` 发现文档；阶段一只声明 `product_feed`，阶段二再加 `carts`，**不要提前声明 checkout**。

> 本次执行结果（MySQL 8.0.44 / online_shop_v4）：无 SKU 商品 0、非法 SKU 0、SPU/SKU 库存不一致 0 条、订单/购物车未挂 SKU 0/0、默认 SKU 价格不一致 0；`v_agent_sku_feed` 可售 SKU 7 条（iPhone 15 已拆 3 个变体）。
>
> 若 `sql/01` 已在数据库执行过：不要再跑 01（DDL 不可重复执行），只需重新执行 `sql/02`（`CREATE OR REPLACE VIEW`，可重复执行）。

> 本目录只含方案与 SQL，**不改动任何 Java 代码**；B/C 的接口实现按本方案接入，避免多人同时改商品模型产生冲突。

---

## 3. 需求审核清单（A 审核，B/C 自检）

### 3.1 五条硬约束

- [ ] 商家智能体大模型为国产（阶段 4，推荐 DeepSeek），选型与 key 已登记
- [ ] 接口协议 ACP 兼容，字段以 Wiki「接入协议」页为准（阶段 1/2）
- [ ] 金额一律整数「分」，无浮点；变体拆独立 SKU
- [ ] 原有 Web 商城照常运行，只增量加接口，未重构
- [ ] 接口公网可达（E 负责，平台测试连接通过）

### 3.2 通用约定

- [ ] `Authorization: Bearer <token>`（自生成 API Key，注册时提交平台）
- [ ] 所有 POST 带 `Idempotency-Key`（UUID v4，≤255 字符），重复请求不重复执行，并加响应头 `Idempotent-Replayed: true`
- [ ] 金额整数分（`price_cents` / `amount`）
- [ ] `API-Version: 2026-11-19` 校验
- [ ] 错误对象 `{type, code, message, param}`，`type` 仅 `invalid_request` / `request_not_idempotent` / `processing_error`
- [ ] 时间输出 ISO 8601 UTC

### 3.3 阶段 1/2 专项

- [ ] feed 行粒度 = SKU，`id` 用 `sku_code`，不暴露自增 id
- [ ] feed `stock` 返回可卖量（账面 − 预占，下限 0）
- [ ] feed 分页 `page/size` 稳定，无重复/遗漏，`size` 上限 100
- [ ] 商品 `description` / `attributes` 结构化、真实
- [ ] 购物车 4 端点齐全；`PUT` 为全量替换；取消后访问返回 404
- [ ] 购物车不扣库存、不触发支付、价格为估算值
- [ ] 购物车请求行标识用 `id`（变体 id），不接受 `product_id`
- [ ] 下架/改价/库存变化时，购物车行有明确不可售标记

---

## 4. 进度协调：依赖与交接

| 上游 | 下游 | 交接物 | 完成判定 |
|---|---|---|---|
| A | B | `01` 方案 + `sql/01` + `v_agent_sku_feed` | B 能独立跑通 feed 查询 |
| A | C | `02` 第 4/5 节 + `v_agent_sku_sellable` | C 能取到 SKU 价格/可卖量/可售状态 |
| A | D | `03` 行为矩阵 + 对账 SQL | D 测试用例覆盖矩阵每一行 |
| A | E | `sql/01`、`sql/02` + 本说明 | 测试库迁移校验通过 |
| B | C | 鉴权/版本/幂等/统一异常中间件 | C 的 4 个接口复用中间件 |
| C | D | cart 接口与自测结果 | D 可开始联调测试 |
| E | 全员 | 公网地址 + 平台测试连接 | 平台逐项通过 |

**协调规则**

1. 任何人修改 `product_sku` 语义或字段，必须先改本目录文档并通知 A，再动代码。
2. B/C 不得各自实现价格/库存计算，统一走视图与服务层。
3. 每次阶段评审前，D 输出 bug 清单，E 输出部署与连接结果，A 汇总后决定是否提交平台接入。

---

## 5. 阶段评审清单（A 主持）

### 5.1 阶段 1 · 商品可发现

- [ ] feed 字段与 Wiki 协议逐项对照通过（`02` 第 3 节）
- [ ] SKU 拆分生效：一 SPU 多 SKU 时可分别检索、分别下单
- [ ] `stock` 为可卖量，缺货商品仍可被发现
- [ ] 鉴权、版本头、错误对象、分页自测通过
- [ ] `/.well-known/acp.json` 已暴露且只声明已实现能力
- [ ] 公网地址可达，平台「测试连接」通过
- [ ] 平台已「提交接入」

### 5.2 阶段 2 · 购物车

- [ ] 4 端点全部可用，复用 B 的中间件
- [ ] 创建/查询/全量更新/取消行为符合 `03` 第 4 节
- [ ] 混合流程：Web 建的购物车可被 `GET /carts/{id}` 接手
- [ ] 价格估算 = `current_price_cents × qty`，整数分
- [ ] 下架/缺货/改价边界有正确提示
- [ ] 无库存扣减、无支付动作（查库确认）

### 5.3 阶段 3 · 结算（本期不做，仅预留）

- 本期不实现：分工范围为阶段 1（商品 feed）+ 阶段 2（购物车）
- 阶段 3 启动时另行评审：`checkout_sessions` 5 端点、`complete` 库存动作（`03` 第 8 节）与 checkout 字段（`02` 第 8 节）、发现文档能力声明

### 5.4 阶段 4 · 商家智能体

- [ ] 国产大模型选型与 key 已就绪
- [ ] `/api/agent/chat` 契约与 feed 语料复用方案已确认
- [ ] 至少 N 类深度咨询问题可正确回答

---

## 6. 待确认事项（阻塞项）

| # | 事项 | 影响 | 责任 |
|---|---|---|---|
| 1 | 公网域名/端口与进程管理方式（含 `continue_url`、发现文档地址） | feed / cart 可达 | E |
| 2 | 发现文档 `/.well-known/acp.json` 由谁实现 | 平台识别能力 | B/E |
| 3 | 购物车 TTL（建议 7 天）与 Web 购物车混合映射方式 | `expires_at`、GET 404 行为 | C |
| 4 | 阶段 3 的 `complete` 库存动作与 checkout 字段 | 后续阶段 | A（暂缓） |

---

## 7. 一句话交接

- **B**：feed 查 `v_agent_sku_feed`，按 `02` 输出，别再算价格和库存。
- **C**：cart 查 `v_agent_sku_sellable`，请求行用 `id`，只估不扣。
- **D**：照 `03` 第 4 节逐行写用例，对账 SQL 直接复用。
- **E**：先跑 `sql/01`、`sql/02`，校验全绿再部署。
