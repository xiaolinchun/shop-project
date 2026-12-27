# D-交付 · 整体测试（feed 接口 + 购物车接口）

成员 D 的交付物：对阶段一 feed 与阶段二 Cart 做协议级整体测试，输出测试用例、bug 清单并跟进复测闭环。

## 1. 交付物清单

| 文件 | 内容 |
| --- | --- |
| `01-测试用例与执行记录.md` | 环境与数据集、feed F01–F20、cart C01–C27、黑盒 T01–T48、需求覆盖矩阵、执行记录 |
| `02-bug清单.md` | 6 个缺陷（P1×1、P2×3、P3×1、P4×1）的现象/根因/修复/复测，另含已知限制 R-01 |
| `03-测试报告.md` | 范围、环境、策略、196+48 执行结果、缺陷统计、限制与风险、验收建议 |
| `test-agent-d.ps1` | 48 项黑盒联调脚本（真实 HTTP，自适应当前在售 SKU，不直连数据库） |
| `../mall-back-v4-copy/src/test/java/com/shop/online_shop/agent/AgentFeedContractApiTest.java` | 20 条 feed 协议/边界用例 |
| `../mall-back-v4-copy/src/test/java/com/shop/online_shop/agent/cart/AgentCartContractApiTest.java` | 27 条 Cart 协议/边界用例 |

## 2. 结论

- 全量回归 **196/196 PASS**（既有 149 + D 新增 47），`BUILD SUCCESS`。
- 黑盒联调 **48/48 PASS**：H2 测试配置与 **真实 MySQL 8.0 实库各一轮**（实库首轮即全绿）。
- 本轮 6 个缺陷**全部修复并复测通过**，无遗留缺陷；2 项非缺陷项（R-01 `continue_url`、R-02 `images` 相对路径）与 1 项数据质量观察（O-01）已登记责任人与建议。

## 3. 如何执行

### 3.1 自动化（推荐，无需数据库）

```powershell
cd "d:\online-shop-4.0 (2)\online-shop-4.0\mall-back-v4-copy"
mvn test                                                        # 全量 196
mvn "-Dtest=AgentFeedContractApiTest,AgentCartContractApiTest" test   # 仅 D 的 47 条
```

> PowerShell 下 `-Dtest=A,B` 会被当参数分隔，必须整体加引号；Maven 输出走 stderr 时 PowerShell 可能显示 `NativeCommandError`，以 `BUILD SUCCESS` 与 `Tests run: 196, Failures: 0` 为准。

### 3.2 黑盒联调（真实 HTTP）

```powershell
# 终端 1：起 H2 测试配置实例（不污染 MySQL）
cd "d:\online-shop-4.0 (2)\online-shop-4.0\mall-back-v4-copy"
mvn spring-boot:test-run "-Dspring-boot.run.arguments=--server.port=18080"

# 终端 2：跑脚本
powershell -ExecutionPolicy Bypass -File "d:\online-shop-4.0 (2)\online-shop-4.0\D-交付\test-agent-d.ps1" -BaseUrl "http://localhost:18080"
```

参数：`-BaseUrl`（默认 `http://localhost:8080`）、`-ApiKey`（默认 `grp13-local-dev-key`）、`-Version`（默认 `2026-11-19`）。全部 PASS 退出码 0，否则 1，可直接接 CI。

### 3.3 真实 MySQL 实库（已验证，可复用）

前置：已按顺序执行 `A-交付/sql/01`、`A-交付/sql/02`、`B-交付/sql/01`、`C-交付/sql/01`（执行前先 `mysqldump` 备份）。

```powershell
cd "d:\online-shop-4.0 (2)\online-shop-4.0\mall-back-v4-copy"
# 密码用启动参数覆盖，不写进仓库配置
mvn spring-boot:run "-Dspring-boot.run.arguments=--server.port=18080 --spring.datasource.password=<本地密码>"
# 另开终端
powershell -ExecutionPolicy Bypass -File "d:\online-shop-4.0 (2)\online-shop-4.0\D-交付\test-agent-d.ps1" -BaseUrl "http://localhost:18080"
```

实库验证结果：48/48 PASS；`total=8`、`P-4-STD`（SPU OFFLINE）被过滤、`P-5-STD` 活动结束后回发布价 19900 分、中文与 UTC 时间正常。

**实库测试数据清理**（可选，仅限本地开发库；会删掉全部 agent 购物车与幂等缓存）：

```sql
USE online_shop_v4;
DELETE FROM agent_idempotency;
DELETE FROM agent_cart_item;
DELETE FROM agent_cart;
```

**注意**：脚本以 UTF-8 BOM 保存（Windows PowerShell 5.1 读中文必需）。若用编辑器改写后中文乱码，请确认 BOM 仍在。

## 4. 生产代码变更清单（合并时请同步）

| 文件 | 变更 | 关联缺陷 |
| --- | --- | --- |
| `config/AgentWebConfig.java` | `AgentRequestCacheFilter` 注册路径补 `/carts`、`/carts/*`、`/checkout_sessions`、`/checkout_sessions/*`；类注释同步 | D-BUG-01、D-BUG-06 |
| `agent/middleware/AgentIdempotencyInterceptor.java` | 命中缓存先比对 `requestHash`，不一致 409 `request_not_idempotent/ORDER_ALREADY_EXISTS`（新增 `rejectConflict`）；`Idempotency-Key` 校验 UUID v4；注释 SHA-256→MD5 | D-BUG-01、D-BUG-04、D-BUG-06 |
| `agent/cart/AgentCartService.java` | `PUT` 先校验 `buyer.email` 再写库；改用 `LambdaUpdateWrapper` 显式 SET 以支持清空邮箱 | D-BUG-02、D-BUG-03 |
| `agent/cart/dto/AgentCartLineItemInput.java` | `quantity` 加 `@JsonDeserialize(using = StrictIntegerDeserializer.class)` | D-BUG-05 |
| `agent/cart/dto/StrictIntegerDeserializer.java` | **新增**：严格整数反序列化，拒绝 1.5 等非整数 | D-BUG-05 |
| `agent/middleware/AgentConstants.java` | 注释 MD5 口径统一 | D-BUG-06 |

对外可见的行为变化（均为协议要求，非破坏性扩展）：

1. `POST /carts` 复用同一 `Idempotency-Key` 但 body 不同 → 由「静默重放」改为 **409**；
2. `Idempotency-Key` 非 UUID v4 → **400**（此前仅校验长度）；
3. `quantity` 传小数 → **400**（此前静默截断）；
4. `PUT /carts/{id}` 传 `buyer.email:""` → 真正清空（此前无效）。

## 5. 与 A/B/C/E 的协同项

| 项 | 说明 | 建议责任 |
| --- | --- | --- |
| R-01 `continue_url` | 前端无 `/cart/:id` 路由，且 `app.agent.public-base-url` 同时承担「后端基地址」与「页面基地址」两种语义 | E 新增只读页面；C 拆分 `storefront-base-url` |
| R-02 `images` 相对路径 | feed 返回 `/uploads/...`，外部 agent 无法直接访问；建议输出时拼接基地址 | B/E |
| O-01 数据分类错配 | 自行车→手机、不粘锅→冰箱，影响检索准确率；非代码缺陷 | 卖家端/数据维护 |
| L-01 真实 MySQL | ~~未验证~~ **已关闭**：迁移 + 48 项黑盒已跑通 | 已完成 |
| L-03 阶段三 | checkout session 未交付；发现文档已正确不声明 `checkout`，验收时勿被平台误判能力 | E 在阶段三接入时补测 cart→checkout 链路 |

## 6. 复用建议

- 新增 agent 接口时，默认补三类用例：**幂等（同键同体/异体/失败缓存/跨端点）**、**空值与清空语义**、**严格反序列化（小数/字符串/类型错）**——本轮 6 个缺陷中 4 个落在这三类。
- 黑盒脚本可直接改 `-BaseUrl` 用于预发/生产冒烟，不依赖数据库账号。
