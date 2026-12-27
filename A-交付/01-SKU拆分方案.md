# A-01 · SKU 拆分方案

> 责任人：A（总负责人）
> 适用阶段：阶段 1 商品 feed、阶段 2 购物车（阶段 3 暂不实现）
> 配套文件：`02-ACP字段对照表.md`、`03-库存与价格统一口径.md`、`sql/01-sku-model-migration.sql`、`sql/02-agent-product-views.sql`

---

## 1. 结论先行

1. 采用 **「商品表 product = SPU」+「新增 product_sku = SKU」** 的两层模型，不改造、不拆散原有 Web 页面与下单链路。
2. 对外（Agent feed / ACP）**一律以 SKU 为最小可售单元**，`id` 与 `sku` 均使用稳定编码 `P-{productId}-{变体码}`。
3. 现有 6 个演示商品各生成 **1 个默认 SKU**（`P-{id}-STD`），保证 Web 端、购物车、历史订单零行为变化。
4. 库存与价格的**权威源下沉到 SKU**；`product.stock` / `product.price` 保留为 Web 展示用的聚合冗余，由应用层在同一事务内同步。
5. 阶段 1（feed）与阶段 2（购物车）都是只读链路，**不改动任何商品写入逻辑**；库存扣减/预占的改造留到阶段 3 实现时再按本方案口径处理。
6. 对外字段严格按 Wiki 接入协议：feed 的 `id` 使用**变体级** `sku_code`，`sku` 为可选字段（本项目输出同值便于对账）。

---

## 2. 现状盘点（改造前）

| 项 | 现状 | 证据 |
|---|---|---|
| 商品模型 | 单表 `product`，无 SKU / 变体 / 规格表 | `mall-back-v4-copy/online_shop_v4.sql` 第 103-125 行 |
| 价格 | `price decimal(10,2)`、`sale_price decimal(10,2)`，**浮点/小数金额** | 同上；`Product.java` 第 30-39 行 |
| 库存 | `stock int`，商品级唯一账面数；预占量为实时派生值 | `Product.java` 第 46-47、67-79 行；`ReservedQuantityServiceImpl.java` |
| 变体表达 | 仅写在 `description` 富文本里（如「256G / 原色钛金属」），**不可被机器识别** | `online_shop_v4.sql` 第 131-135 行 |
| 图片 | `image_urls` JSON 数组，商品级 | `Product.java` 第 27-28 行 |
| 分类 | 二级分类 `category(id, parent_id, category_name)` | `online_shop_v4.sql` 第 59-75 行 |
| 订单明细 | `order_item(product_id, product_name, unit_price, quantity)`，**无规格快照** | `online_shop_v4.sql` 第 252-264 行 |
| 购物车 | `cart_item(product_id, quantity)`，**无 SKU 字段** | `online_shop_v4.sql` 第 165-177 行 |
| Web 读取 | 列表 / 详情 / 购物车 / 下单均直接读 `product` | `ProductServiceImpl.java`、`CartServiceImpl.java`、`OrderServiceImpl.java` |

**关键结论**：当前是「1 商品 = 1 个可售规格」，ACP 要求的「变体拆独立 SKU」在本项目里尚无模型支撑，因此必须先补 SKU 表，再谈 feed 字段。

---

## 3. 方案选型

| 方案 | 做法 | 优点 | 缺点 | 结论 |
|---|---|---|---|---|
| A · 新增独立 SKU 表 | `product` 作 SPU，`product_sku` 存规格、价格、库存、图片 | 改动小、Web 端无感、一个商品多规格天然支持、订单可精确到规格 | 需一次性迁移与回填 | **采用** |
| B · 同表一行一 SKU | 直接在 `product` 里把每个变体插成一行 | 接口实现最简单 | 破坏现有 `id` 语义与前台主键、商品详情/收藏/购物车全部受影响，等于重构 | 否决 |
| C · 不拆，仅补 attributes | feed 里一个商品一条，规格只放 attributes | 工作量最小 | 违背「变体拆独立 SKU」硬约束，下单无法指定规格，是 Wiki 明确点名的常见坑 | 否决 |

> 决策依据：硬约束「原有 Web 商城照常运行，增量加接口，不重构」。方案 A 是唯一同时满足「SKU 粒度」与「不重构」的选项。

---

## 4. 目标数据模型

```
category 1 ── n product(SPU) 1 ── n product_sku(SKU)
                                   │
              cart_item.sku_id ────┤
              order_item.sku_id ───┘
```

### 4.1 新增表 `product_sku`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | int PK | 内部主键 |
| `product_id` | int FK → `product.id` | 所属 SPU |
| `sku_code` | varchar(64) UNIQUE | **对外稳定编码**，feed 的 `id` / `sku` |
| `spec_name` | varchar(128) NOT NULL DEFAULT '标准版' | 规格展示名，如「256G 原色钛金属」 |
| `attributes` | json | 变体属性，如 `{"颜色":"原色钛金属","容量":"256GB"}` |
| `price_cents` | int NOT NULL | 发布价（**分**） |
| `sale_price_cents` | int NULL | 活动价（分） |
| `sale_start_at` / `sale_end_at` | datetime NULL | 活动起止（服务端时间判定） |
| `stock` | int NOT NULL DEFAULT 0 | **SKU 账面库存**，非负 |
| `status` | varchar(20) | `ONLINE` / `OFFLINE` |
| `image_urls` | json NULL | 规格图；为空回退 SPU 图 |
| `published_at` | datetime NULL | 发布时间 |
| `created_at` / `updated_at` | datetime | 审计字段 |

### 4.2 扩展字段

| 表 | 新增字段 | 用途 |
|---|---|---|
| `product` | `attributes json` | SPU 公共属性（品牌、型号、保修等），feed 与 SKU 属性合并输出 |
| `order_item` | `sku_id int`、`sku_code varchar(64)`、`sku_attributes json` | 下单规格快照，售后/换货可定位具体规格 |
| `cart_item` | `sku_id int NULL` | 购物车行可定位规格；Web 旧行为按默认 SKU 映射 |

> `order_item.unit_price` 仍保留 `decimal(10,2)` 快照，不改成「分」，避免动历史订单与前端；对外接口在 VO 层做「元 → 分」转换。

---

## 5. SKU 编码规则

| 规则 | 说明 |
|---|---|
| 格式 | `P-{productId}-{variantCode}`，全大写 |
| variantCode | 字母/数字，2~16 位；无变体固定为 `STD` |
| 示例 | `P-1-STD`、`P-1-BK`、`P-1-WH-256G` |
| 唯一性 | `sku_code` 全局唯一，**一经对外发布不可修改、不可复用** |
| 生成时机 | 商品首次上架或新增规格时生成；在 `product_sku` 落库后不再变更 |
| 与内部 id 的关系 | feed 只暴露 `sku_code`，不暴露自增 `id`，避免环境间不一致 |

**为什么不用裸 `id`**：自增 id 在不同环境（本地/公网/重建库）会漂移，`sku_code` 可读、可对账、可跨环境稳定，满足 ACP 对稳定商品标识的要求。

---

## 6. 变体拆分判定规则（统一口径）

1. **必须拆**：任一属性会影响「价格 / 库存 / 下单可选项」时拆独立 SKU。典型：颜色、容量、尺寸、版本（国行/港版）、套餐（标配/带配件）。
2. **不必拆**：仅影响文案、包装、赠品描述且不独立计价/独立库存的差异，放 `attributes` 或 `description`。
3. 同一 SPU 下 `spec_name` 唯一；属性键值组合不得重复。
4. 每个 SKU **必须**有独立 `price_cents` 与 `stock`；不允许「价格继承、库存共享」的隐式规则。
5. 变体属性只放 `attributes`，**不得只写 description**；description 仅作补充说明。
6. 单个 SPU 的 SKU 上限按业务需要控制（建议 ≤ 100），避免 feed 分页与库存聚合压力。

### 现有 6 个商品的处置

| product.id | 商品 | 处置 | 生成 SKU |
|---|---|---|---|
| 1 | iPhone 15（描述含 256G 原色钛金属） | 单规格，先建默认 SKU；如需演示变体，执行 SQL 可选段拆 3 个 | `P-1-STD`（可选 `P-1-256G-TI` 等） |
| 2 | 小米14 Ultra（16+512G） | 单规格 | `P-2-STD` |
| 3 | MacBook Air M3（16G+512G 午夜色） | 单规格 | `P-3-STD` |
| 4 | iPad Air 5（已下架） | 单规格，状态同步 OFFLINE | `P-4-STD` |
| 5 | 二手山地自行车（活动价中） | 单规格，活动价下沉到 SKU | `P-5-STD` |
| 6 | AirPods Pro 2 | 单规格 | `P-6-STD` |

> 默认 SKU 的作用：让「SKU 表非空」成为不变量，B/C 的接口代码可以无条件以 SKU 为入口，不需要到处判空；Web 端也能通过 `product_id → 默认 SKU` 平滑过渡。

---

## 7. Web 兼容策略（不重构）

| 场景 | 兼容做法 |
|---|---|
| Web 商品列表 / 详情 | 继续读 `product`，字段与行为不变；`stock` 展示为 SKU 汇总冗余 |
| Web 加入购物车 | 仍可只传 `productId`；服务端解析为该商品的默认 SKU 写入 `cart_item.sku_id` |
| Web 下单 | 仍可按 `productId` 下单；服务端解析默认 SKU，写入订单明细 SKU 快照 |
| ACP 购物车 / 结算 | **必须**以 `sku_code` 为行标识，禁止再用 `productId` |
| 收藏 | 保持 `product_id` 粒度，不引入 SKU（收藏不是交易协议的一部分） |
| 已有历史订单 | 迁移脚本回填默认 SKU 快照，展示不变 |
| 评价 | 继续挂 `product_id`，不强制拆到 SKU（评价聚合仍按商品展示） |

---

## 8. 库存与价格的权威源

- **权威源**：`product_sku.stock`、`product_sku.price_cents` / `sale_price_cents`。
- **冗余**：`product.stock = SUM(product_sku.stock)`；`product.price` 展示为「最低 SKU 发布价」，活动期展示最低适用价。由应用层在同一事务内重算，**禁止直接改 `product.stock`**。
- 阶段 1（只读 feed）不涉及写入，不引入一致性风险。
- 阶段 2 购物车只读、只估算，不扣库存、不预占。
- 阶段 3 暂不实现；后续 `complete` 的校验/扣减方式见 `03-库存与价格统一口径.md` 第 8 节，届时单独评审。

---

## 9. 迁移实施步骤

> 全部脚本在 `sql/` 目录，按编号执行；执行前先备份 `online_shop_v4`。

1. **备份**：`mysqldump -uroot -p online_shop_v4 > backup_before_sku.sql`
2. 执行 `sql/01-sku-model-migration.sql`：
   - 建 `product_sku`
   - 给 `product` 加 `attributes`
   - 给 `order_item` / `cart_item` 加 SKU 字段
   - 回填默认 SKU、回填订单/购物车 SKU
   - 建立外键与索引
3. 执行 `sql/02-agent-product-views.sql`：创建 `v_agent_sku_feed` 视图（feed / 购物车共用的唯一数据源）。
4. 运行脚本末尾的「迁移校验 SQL」，四条校验必须全部返回预期值。
5. （可选，演示用）执行 `01` 脚本中的「iPhone 15 变体拆分」段，验证一 SPU 多 SKU。
6. 验收：`SELECT * FROM v_agent_sku_sellable LIMIT 20;` 字段与口径符合 `02-ACP字段对照表.md`。

**回滚**：`sql/01` 末尾附回滚段（先删外键/索引/列，再删表）；回滚前同样备份。

---

## 10. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 历史订单 `sku_id` 回填遗漏 | 库存预占统计少算 | 迁移后校验 `order_item.sku_id IS NULL` 计数必须为 0，并对账预占总量 |
| 双写不一致（SKU 与 SPU 冗余） | Web 展示库存与实际不符 | 所有库存写操作收敛到统一 Service；每日对账 SQL 见口径文档 |
| 商品下架但 SKU 仍在售 | feed 出现不可购买商品 | 视图以 `p.status='ONLINE' AND s.status='ONLINE'` 双重过滤 |
| 活动价边界不一致 | 报价与结算价不符 | 统一以服务端时间判定，判断逻辑集中在视图/Service 一处 |
| 编码规则变更 | 已接入平台失效 | `sku_code` 视为对外契约，发布后不可改，改规格即新增 SKU |

---

## 11. 验收清单

- [ ] `product_sku` 表存在，6 个商品各有至少 1 个 SKU
- [ ] `sku_code` 全局唯一，命名符合 `P-{productId}-{variantCode}`
- [ ] 每个 SKU 有独立 `price_cents`（整数分）与 `stock`（非负）
- [ ] 迁移后 `order_item.sku_id` 无 NULL，历史订单快照完整
- [ ] `v_agent_sku_feed` 可返回全部在线 SKU，字段与 ACP 映射一致
- [ ] 一 SPU 多 SKU 的演示数据可被 feed 正确拆开
- [ ] Web 端列表 / 详情 / 购物车 / 下单行为与迁移前一致
- [ ] 回滚脚本可执行且不影响历史数据
