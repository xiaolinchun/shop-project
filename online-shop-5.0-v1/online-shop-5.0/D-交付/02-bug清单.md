# 02 · Bug 清单与复测闭环（成员 D）

> 判定依据：《智能体接入协议（Agent+ · ACP 兼容版）》§0/§2/§3、A-交付 `02-ACP字段对照表.md`（§6 幂等与响应头、§7 错误对象）、A-交付 `03-库存与价格统一口径.md`。
> 统计：累计登记缺陷 6 个（P1×1、P2×3、P3×1、P4×1），**全部已修复并复测通过**；另有 1 项跨端已知限制（R-01，非本期缺陷）单独登记。

## 0. 总览

| 编号 | 标题 | 级别 | 状态 | 发现用例 | 回归用例 |
| --- | --- | --- | --- | --- | --- |
| D-BUG-01 | 幂等只按 Key 重放，同键异体被静默丢弃 | P1 | 已修复/已验证 | C16 | C16、T39 |
| D-BUG-02 | `PUT /carts/{id}` 无法清空 `buyer.email` | P2 | 已修复/已验证 | C11 | C11、T30 |
| D-BUG-03 | `PUT` 先删行后校验邮箱，存在顺序性隐患 | P3 | 已修复/已验证 | C12 | C12 |
| D-BUG-04 | `Idempotency-Key` 未校验 UUID 版本（v1 被接受） | P2 | 已修复/已验证 | C18 | C18、T22 |
| D-BUG-05 | `quantity=1.5` 被静默截断为 1 | P2 | 已修复/已验证 | C19 | C19、T33 |
| D-BUG-06 | 注释与实现不一致（MD5 写成 SHA-256、配置类阶段说明过期） | P4 | 已修复/已验证 | 代码走查 | 编译 + 全量回归 |
| R-01 | `continue_url` 指向的 Web 页面未实现（跨端限制） | — | 已知限制/已声明 | C05、T48 | C05、T48（仅形状） |
| R-02 | `images` 输出相对路径（`/uploads/...`），外部 agent 不可直接访问 | — | 互操作风险/建议 | 实库验证 | 实库 T07 |
| O-01 | 种子数据分类错配（自行车→手机、不粘锅→冰箱） | — | 数据质量观察 | 实库验证 | — |

级别定义：P1 阻断协议语义或资金/库存相关；P2 功能错误但可绕过；P3 健壮性/可维护性隐患；P4 文档与注释。

---

## D-BUG-01 幂等只按 Key 重放，同键异体被静默丢弃（P1）

**发现用例**：C16（自动化）→ 首跑失败；后续 T39（黑盒）固化。

**复现步骤**
1. `POST /carts`，`Idempotency-Key: K`，body `{"line_items":[{"id":"P-5-STD","quantity":1}]}` → 201、生成 `cart_A`。
2. 复用同一个 `K`，body 改为 `{"line_items":[{"id":"P-5-STD","quantity":2}]}` 再发一次。

**实际结果**：返回 201 且响应体与第一次完全相同（`cart_A`、quantity=1），响应头 `Idempotent-Replayed: true`；第二次请求的实际意图被丢弃。
**预期结果**：409，`type=request_not_idempotent`、`code=ORDER_ALREADY_EXISTS`，`param=@header.Idempotency-Key`（A-交付/02 §6 明确该映射）。

**根因（两处叠加）**
1. `AgentIdempotencyInterceptor` 命中 `(idem_key, endpoint)` 后直接重放缓存响应，未比对请求指纹 `request_hash`——表里已有该字段但从未被使用。
2. `requestHash()` 仅在请求被 `RepeatableRequestWrapper` 包装时才读取 body，而 `AgentWebConfig` 只把 `AgentRequestCacheFilter` 注册到 `/api/agent`、`/api/agent/*`。`/carts` 请求未被包装 → 指纹恒为 `method|uri|null|`，即使加了比对也区分不出 body 差异。若只修 (1) 不修 (2)，该缺陷会以「所有请求都 409」的更糟形式出现。

**修复**
- `config/AgentWebConfig.java`：`addUrlPatterns` 补全 `/carts`、`/carts/*`、`/checkout_sessions`、`/checkout_sessions/*`，使 Agent 全路径共享可重复读 Filter。
- `agent/middleware/AgentIdempotencyInterceptor.java`：命中缓存时先比对 `requestHash`，不一致走新增的 `rejectConflict()` → 409；一致才重放（状态码 + 响应体 + `Idempotent-Replayed: true`）。冲突请求不落库、不执行 Controller。

**复测结论**：C16 PASS；C15（同键同体重放）、C17（失败响应缓存）、C20（键按端点隔离）无回归；T38–T40 黑盒 PASS。

---

## D-BUG-02 `PUT /carts/{id}` 无法清空 `buyer.email`（P2）

**发现用例**：C11 → 首跑失败。

**复现步骤**：创建带 `buyer.email=d@example.com` 的购物车 → `PUT` body `{"line_items":[...],"buyer":{"email":""}}` → `GET /carts/{id}`。

**实际结果**：PUT 返回 200，但响应仍带 `buyer.email=d@example.com`，GET 同样回显旧值。
**预期结果**：空字符串表示显式清空（`buyer` 不再下发）；否则调用方无法撤销已提交的买家邮箱。

**根因**：`AgentCartService.replace()` 用 `updateById(entity)` 落库，MyBatis-Plus 默认 `FieldStrategy.NOT_NULL` 会忽略 null 字段，`buyerEmail=null` 根本不进 SQL。

**修复**：改用 `LambdaUpdateWrapper` 显式 `.set(AgentCart::getBuyerEmail, email)` 与 `.set(AgentCart::getUpdatedAt, now)`，不再依赖实体空值策略。

**复测结论**：C11 PASS（响应与后续 GET 均无 `buyer`）；T30 黑盒 PASS。

---

## D-BUG-03 `PUT` 先删行后校验邮箱，存在顺序性隐患（P3）

**发现用例**：C12 → 首跑失败（暴露顺序问题）。

**现象**：`PUT` 携带非法邮箱时，代码先 `DELETE` 旧 `line_items`、写新行，最后才 `normalizeEmail()` 抛 400。生产环境靠 `@Transactional` 回滚兜底，但「正确性依赖回滚」是脆弱设计；在测试事务（测试方法自带事务、异常只标记 rollback-only）下即可观察到「返回 400 但行已被改动」。

**修复**：把 `buyer.email` 的归一化与格式校验提前到**任何写库动作之前**（先解析邮箱 → 再 `resolveLines()` → 再落库），失败时零副作用。

**复测结论**：C12 PASS（400 且行与 buyer 均不变）；C10、C11 无回归。

---

## D-BUG-04 `Idempotency-Key` 未校验 UUID 版本（P2）

**发现用例**：C18 → 首跑失败。

**复现步骤**：`POST /carts`，`Idempotency-Key: 6ba7b810-9dad-11d1-80b4-00c04fd430c8`（UUID v1）。

**实际结果**：201，正常建车（旧实现只校验非空与长度 ≤255）。
**预期结果**：400 `INVALID_PARAMS`，`param=@header.Idempotency-Key`（协议 §0 要求 UUID v4）。

**根因**：`isValidUuidV4` 缺失，只有长度判断。

**修复**：`UUID.fromString(value).version() == 4`，非法格式/非 v4 统一 400；长度 ≤255 的约束保留。

**复测结论**：C18 PASS；T22 黑盒 PASS；C15 等正常 v4 键用例无回归。

---

## D-BUG-05 `quantity=1.5` 被静默截断为 1（P2）

**发现用例**：C19 → 首跑失败。

**复现步骤**：`POST /carts` body `{"line_items":[{"id":"P-5-STD","quantity":1.5}]}`。

**实际结果**：201，落库 `quantity=1`。
**预期结果**：400 `INVALID_PARAMS`，`param=$.line_items[0].quantity`。数量是交易口径字段，服务端不得篡改调用方意图。

**根因**：Jackson 默认开启 `ACCEPT_FLOAT_AS_INT=true`，小数被静默取整。

**修复**：新增 `agent/cart/dto/StrictIntegerDeserializer.java`（只接受 `VALUE_NUMBER_INT` 或纯数字字符串，其余走 `handleUnexpectedToken`），并在 `AgentCartLineItemInput#quantity` 上加 `@JsonDeserialize(using = StrictIntegerDeserializer.class)`，由统一异常处理映射为 400。

**复测结论**：C19 PASS；C09（999 上限）、T31/T32（0 / 1000）无回归；T33 黑盒 PASS。

---

## D-BUG-06 注释与实现不一致（P4）

**现象**
1. `AgentIdempotencyInterceptor#requestHash` 注释写「SHA-256」，实现是 `DigestUtils.md5DigestAsHex`（MD5）。
2. `AgentWebConfig` 类注释仍写「阶段二启动时追加 `/carts/**` 与 `/checkout_sessions/**` 即可」，实际路径已在拦截器与 Filter 中登记。

**处理**：注释与实现对齐（MD5；三前缀共用中间件与可重复读 Filter）。同时 `AgentConstants.ATTR_IDEM_HASH` 注释统一为 MD5。
**风险**：低（纯文档）。若后续按「SHA-256」做安全评估会误判摘要强度，故仍登记闭环。

**复测结论**：编译通过，`mvn test` 196/196 PASS。

---

## R-01 `continue_url` 指向的 Web 页面未实现（跨端已知限制，非本期缺陷）

**现象**：Cart 响应 `continue_url = {app.agent.public-base-url}/cart/{cartId}`，默认产出 `http://localhost:8080/cart/cart_xxx`：
1. 前端路由只有 `/buyer/cart`（且 `meta.needBuyer=true` 需买家登录），没有 `/cart/:id`；
2. `public-base-url` 语义是**后端**对外基地址（发现文档 `endpoints` 也用它），却同时被当作**前端**站点地址拼接 `continue_url`。

**影响**：协议里的「人机混合流程」——人在 Web 接手 agent 购物车——点击 `continue_url` 会 404/跳登录页。agent 全自动流程**不受影响**（agent 用 `GET /carts/{id}` 读取权威状态）。

**定性**：属于范围裁剪而非实现错误。A-交付/02 §4 的混合流程为可选能力；C-交付 `README-交付说明.md` §6 已明确「Web 购物车 → Agent Cart 的接管映射未实现」，并给出阶段三方案（`POST /carts/import` 或 CHECKOUT 阶段按 buyer email 合并）。

**本轮处置**：不阻塞验收。D 只保证字段形状合规——C05 断言绝对地址、含 `/cart/{id}`、无重复斜杠（基地址带尾斜杠也不会拼出 `//cart`）；T48 黑盒同断言。

**后续建议（责任：E 前端 / C 后端）**
1. E 增加 `/cart/:id` 只读页面（展示 agent cart 快照，不要求买家登录，或提供免登录只读令牌）；
2. 后端把 `continue_url` 的基地址与发现文档基地址解耦（如新增 `app.agent.storefront-base-url`），避免把后端端口暴露为页面地址；
3. 以上未落地前，在平台「商家注册表」登记材料中注明：`continue_url` 为占位链接，客户请通过 agent 读取购物车。

---

## R-02 `images` 输出相对路径（互操作风险，建议项）

**发现场景**：真实 MySQL 实库验证。Web 上传组件把图片存为 `/uploads/xxx.jpg`，feed 原样下发。

**问题**：协议示例与平台消费习惯均为绝对 URL（`https://...`）；外部智能体拿到 `/uploads/xxx.jpg` 无法拼出可访问地址，商品图展示/多模态识别会失败。A-交付/02 仅要求 `images` 为 string[]，故不构成契约违约，但影响可发现性与成交转化。

**建议（责任：B/E）**：feed 输出时对以 `/` 开头的路径拼接 `app.agent.public-base-url`（或单独的静态资源基地址）；DB 内的相对路径保持不变，不影响 Web 端。

**本轮处置**：不阻塞验收（T07 只断言数组形状），已在报告中登记为风险。

---

## O-01 种子数据分类错配（数据质量观察）

**现象**（实库 7 个 SPU）：
- `P-5-STD 二手山地自行车` → `category=手机数码 / 手机`；
- `P-7-STD 不粘锅` → `category=家用电器 / 冰箱`；
- `P-1-256G-BK（黑色钛金属）` 描述写“256G 原色钛金属”，与变体属性不一致。

**定性**：视图按 `product.category_id` 关联，代码无误，属商品录入数据错误。但它直接影响协议 §2「description + attributes 是自然语言检索能否命中的关键」，会降低智能体比价/推荐准确率。

**建议（责任：卖家端/数据维护）**：在卖家后台修正 3 个 SPU 的分类与描述；验收演示前优先修 `P-5`/`P-7`。

---

## 缺陷收敛说明

| 轮次 | 执行 | 缺陷数 | 说明 |
| --- | --- | --- | --- |
| 首跑 | 47 条协议用例 | 5（含 1 隐患/1 文档类） | C11、C12、C16、C18、C19 失败 |
| 修复后 | 47 条协议用例 | 0 | 全部转 PASS，无新增 |
| 全量回归 | 196 条 | 0 | Web 端与 B/C 既有用例无回归 |
| 黑盒联调 | 48 条 | 0 | 真实 HTTP 下复现不了原 5 个缺陷 |
| 终验 | 196 + 48 | 0 | 收敛，无遗留缺陷 |
| 实库验证 | 48（MySQL 8.0） | 0 | 首轮即全部 PASS，**无新增代码缺陷**；新增 R-02、O-01 两项非缺陷项 |

## 实库（MySQL 8.0）验证结论

- 迁移与建表：按 A→B→C 顺序执行 4 个 SQL 均一次成功；A-01 的 5 组迁移校验（无 SKU 商品、负价/负库存、SPU 与 SKU 库存对账、订单/购物车未挂 SKU、默认 SKU 价格一致性）全部为 **0**。
- 数据一致性：`v_agent_sku_sellable` 返回 8 条可售 SKU；`P-4-STD`（SPU OFFLINE）被正确过滤；`P-1` 的 3 个变体各自带价格与属性；`P-5-STD` 活动结束后回到发布价 19900 分（视图活动价逻辑跨库一致）。
- 功能回归：48 条黑盒用例（含幂等冲突、改量、清空邮箱、取消、错误对象、发现文档）在真实 MySQL 上**首次即全部 PASS**，说明 H2 阶段修复未依赖 H2 特性，`LambdaUpdateWrapper` 显式 SET、409 冲突、UUID v4 校验、严格整数反序列化在 MySQL 上行为一致。
- 字符与时间：中文名称/属性/描述无乱码；`description` 的 HTML 标签被正确剥离；时间以 UTC `Z` 输出（库内 Asia/Shanghai 正确换算）。
- 副作用：本轮在实库新增 3 辆测试购物车与 12 条幂等记录（可保留演示，清理方式见 `README-交付说明.md`）。迁移前备份位于 `%TEMP%\dsql\backup-before-agent.sql`。
