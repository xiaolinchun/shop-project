# B 部分交付说明 · 阶段一（通用中间件 + 商品 feed 接口）

> 责任人：B ｜ 任务范围：阶段 1 + 阶段 2 合并任务中 B 承担的「通用中间件、feed 接口、公共组件」
> 交付标准：中间件稳定可用，feed 接口符合协议规范，附带自测脚本

---

## 一、交付物清单

```
mall-back-v4-copy/src/main/java/com/shop/online_shop/
├── agent/                                  全部新增，独立包，不混入 Web 端代码
│   ├── AgentErrorType.java                 错误 type 枚举（协议仅 3 种）
│   ├── AgentErrorCode.java                 错误 code 枚举（大写，绑定 HTTP 状态）
│   ├── AgentApiException.java              业务异常（含 param 定位）
│   ├── AgentErrorResponse.java             统一错误对象 {type,code,message,param}
│   ├── AgentExceptionHandler.java          agent 包专用异常处理（不影响 Web 端）
│   ├── AgentFeedController.java            GET /api/agent/feed
│   ├── AgentFeedService.java               视图分页 + 协议字段转换
│   ├── AgentWellKnownController.java       GET /.well-known/acp.json 发现文档
│   ├── dto/AgentFeedResponse.java          外层 {page,size,total,products}
│   ├── dto/AgentProduct.java               商品条目（时间字段 ISO 8601 UTC）
│   ├── entity/AgentSkuRow.java             只读视图 v_agent_sku_sellable 映射
│   ├── entity/AgentIdempotency.java        幂等缓存实体
│   ├── middleware/AgentConstants.java      header / attribute 常量
│   ├── middleware/AgentAuthInterceptor.java        鉴权 + 版本头
│   ├── middleware/AgentIdempotencyInterceptor.java 幂等校验 + 重放
│   ├── middleware/AgentIdempotencyStore.java       幂等缓存存取
│   ├── middleware/AgentIdempotencyAdvice.java      响应落库（首个响应缓存）
│   ├── middleware/AgentRequestCacheFilter.java     请求体可重复读 Filter
│   ├── middleware/RepeatableRequestWrapper.java    可重复读包装器
│   └── task/AgentIdempotencyCleanupTask.java       缓存 24h 清理
├── mapper/AgentSkuMapper.java              feed/购物车共用取数入口（给 C）
├── mapper/AgentIdempotencyMapper.java
└── config/AgentWebConfig.java              拦截器与 Filter 注册（独立于 WebConfig）
```

```
B-交付/
├── sql/01-agent-idempotency-table.sql      幂等缓存建表脚本
├── test-agent-phase1.ps1                   自测脚本（25 个用例，exit code 判定）
├── 调用示例-curl.md                        curl 调用示例（联调直接复制）
├── 验收材料.md                             阶段一验收附件（实跑结果归档）
├── 部署与登记说明.md                       给 E 的部署清单 + 平台登记字段
└── README-交付说明.md                      本文件
```

测试代码（新增，不影响生产包）：
- `src/test/java/.../agent/AgentMiddlewareApiTest.java` —— 中间件 9 项集成测试
- `src/test/java/.../agent/AgentTestEndpoint.java` —— 测试期专用 POST 端点
- `src/test/resources/schema-h2.sql` —— 追加 `agent_idempotency` 建表

对既有代码的改动（全部为追加，未改任何业务逻辑）：
1. `application.yml`：追加 `app.agent.*` 配置段（API Key 为 `${AGENT_API_KEYS:grp13-local-dev-key}` 占位，真实 Key 部署时注入）；数据源配置保持原样未动
2. 新增 `mall-back-v4-copy/.gitignore`：忽略 target/、uploads/、日志、IDE 配置与本地私有配置
3. `src/test/resources/schema-h2.sql`：追加一张测试用表
4. 未触碰任何 Web 端 Controller / Service / 拦截器

---

## 二、中间件行为约定

### 1. 鉴权（AgentAuthInterceptor）
- 校验 `Authorization: Bearer <key>`：key 必须在 `app.agent.api-keys`（逗号分隔多个）
- 失败 → 401 `{"type":"invalid_request","code":"UNAUTHORIZED",...,"param":"@header.Authorization"}`
- **这是平台接入 key，与买家登录 token 无关**

### 2. 版本头
- 校验 `API-Version: 2026-11-19`（常量 `AgentConstants.SUPPORTED_API_VERSION`）
- 缺失/不符 → 400 INVALID_PARAMS，param `@header.API-Version`

### 3. 幂等（AgentIdempotencyInterceptor + Advice + Store）
- 仅对 POST 生效；GET / PUT 直接放行（feed 无需幂等；阶段二 PUT 为全量替换，协议不要求）
- Key 规则：必带、UUID 格式、≤255 字符；违规 → 400 INVALID_PARAMS
- 首次响应（无论成败状态码）落库 `agent_idempotency`，主键 `(idem_key, endpoint)`
- 重复请求：返回首次缓存的 {状态码, 响应体} + 响应头 `Idempotent-Replayed: true`，**不进 Controller**
- 请求指纹 = method + URI + query + body 的 MD5（body 经 AgentRequestCacheFilter 可重复读）
- 并发同 Key：首个写入者胜出（DuplicateKeyException 忽略），语义与协议一致
- 保留 ≥24h：`AgentIdempotencyCleanupTask` 按 `app.task-interval-ms` 周期清理超 24h 记录

### 4. 统一异常（AgentExceptionHandler）
- 仅作用于 `com.shop.online_shop.agent` 包（@RestControllerAdvice basePackages 限定）
- Web 端继续走 `common.GlobalExceptionHandler`（R 格式），两套互不影响
- `type` 只有 `invalid_request` / `request_not_idempotent` / `processing_error`
- `code` 大写枚举；`param` 为 JSONPath（`$.size`）或 `@header.xxx`；禁止中文进 code

---

## 三、feed 接口口径（全部依据 A 的字段对照表）

| 项 | 实现 |
|---|---|
| 端点 | `GET /api/agent/feed?page=1&size=50` |
| 外层 | `{ "page", "size", "total", "products" }`（不是 list） |
| size 上限 | 100（协议规定；`MybatisPlusConfig` 分页插件 maxLimit=100 双保险） |
| 数据源 | 视图 `v_agent_sku_sellable`（A 交付），行粒度 = SKU/变体 |
| 过滤 | 只返回双 ONLINE；stock=0 仍返回（智能体判断缺货用）；下架不返回 |
| 排序 | `published_at DESC, id ASC`（稳定，防翻页重复/遗漏） |
| price | 整数「分」；视图已算适用价（活动期内活动价，否则发布价） |
| stock | 视图内已 = 可卖量（账面 − 预占），下限 0 |
| description | 纯文本化（正则去 HTML 标签） |
| images / attributes | JSON 字符串解析为数组 / 对象，解析失败降级为空（不 500） |
| 时间 | 库内 Asia/Shanghai 本地时间 → 输出 ISO 8601 UTC（如 `2026-11-19T02:00:00Z`） |
| 内部列 | book_stock / spu_status / sku_status / product_id / category_id / published_at 不下发 |

### 发现文档 `GET /.well-known/acp.json`
- 公开端点（不走鉴权）
- 阶段一 `capabilities.services = ["product_feed"]`；**checkout 未实现前不写入**（协议核对结论）
- `endpoints.product_feed` 取自 `app.agent.public-base-url`

---

## 四、给 C 的公共组件（阶段二接入说明）

**取数契约（A 第 5 节）已封装**：C 的购物车取商品数据一律注入 `AgentSkuMapper`（查 `v_agent_sku_sellable`），禁止直查 `product` 表或自算价格/库存。

**中间件复用**：阶段二只需在 `AgentWebConfig.AGENT_PATHS` 中确认 `/carts/**`（已预注册），POST /carts 自动获得鉴权 + 版本头 + 幂等三项能力，无需 C 再写任何校验代码。

**错误码复用**：C 直接抛 `AgentApiException`（如 `new AgentApiException(AgentErrorCode.CART_NOT_FOUND, "购物车不存在或已过期", "$.id")`），异常处理器自动转协议错误对象。

---

## 五、配置与部署（给 E）

```yaml
app:
  agent:
    api-keys: "${AGENT_API_KEYS:grp13-local-dev-key}"  # 仓库留占位；真实 Key 用环境变量/启动参数注入，平台登记同一值
    merchant-name: "第13组·在线商城"
    public-base-url: "http://localhost:8080" # 部署后回填公网域名
```

部署前置：执行 `B-交付/sql/01-agent-idempotency-table.sql`（幂等表，阶段一不写入但不建表会阻塞启动后的阶段二）。

---

## 六、自测方法

```powershell
# 启动后端后执行（默认 localhost:8080，可传参覆盖）
powershell -File B-交付/test-agent-phase1.ps1
powershell -File B-交付/test-agent-phase1.ps1 -BaseUrl https://你的公网域名 -ApiKey 正式key
```

覆盖 25 个用例：鉴权（无/错）、版本头（缺/错）、正常 200、外层结构、必填字段、
整数分、stock 非负、images 数组、attributes 对象、UTC 时间格式、无 HTML、
size=101 → 400、size=100 → 200、page=0 → 400、超范围页为空、排序稳定、翻页去重、
acp.json 200 / capabilities / endpoints、错误对象四字段与 type 合法性。
全部 PASS 输出 `PASS 25 / FAIL 0`，exit 0。

> 兼容性：脚本用 HttpClient 实现，Windows PowerShell 5.1 与 PowerShell 7+ 均可运行
> （不依赖 PS7 的 -SkipHttpErrorCheck）。文件为 UTF-8 BOM，避免 5.1 中文乱码。
