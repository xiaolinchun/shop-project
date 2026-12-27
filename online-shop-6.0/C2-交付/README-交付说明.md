# C2-交付 · 阶段三 / 阶段四（C）

> 责任人：C ｜ 本目录对应“第二次分工”中 C 的阶段三、阶段四任务
> 阶段三：`complete` 下单、库存原子扣减、Web 订单生成与会话订单字段回填
> 阶段四：平台回调 webhook、失败重试、`order.status_changed`、订单状态反向同步到会话消息
> 协议依据：GitHub Wiki「接入协议」及新增「Agent+ 需求与协议 · 补充澄清」页面
> 两个阶段共用同一后端代码提交，不拆分支；`AgentCheckoutCompleteApiTest` 的 8 个用例中阶段三 6 个、阶段四 2 个。
> 阶段二购物车交付仍在 [`../C-交付/README-交付说明.md`](../C-交付/README-交付说明.md)。

---

## 1. 分阶段交付物

| 阶段 | 交付说明 | 调用示例 | 冒烟脚本 | 验收材料 |
|---|---|---|---|---|
| 阶段三 | [`阶段三-交付说明.md`](./阶段三-交付说明.md) | [`阶段三-自测-curl.md`](./阶段三-自测-curl.md) | [`test-agent-phase3.ps1`](./test-agent-phase3.ps1) | [`阶段三-验收材料.md`](./阶段三-验收材料.md) |
| 阶段四 | [`阶段四-交付说明.md`](./阶段四-交付说明.md) | [`阶段四-自测-curl.md`](./阶段四-自测-curl.md) | [`test-agent-phase4.ps1`](./test-agent-phase4.ps1) | [`阶段四-验收材料.md`](./阶段四-验收材料.md) |
| 汇总 | 本文件 | — | — | [`验收材料.md`](./验收材料.md) |

源码改动集中在 `mall-back-v4-copy/src/main/java/com/shop/online_shop/agent/**`；测试代码在 `src/test/java/com/shop/online_shop/agent/checkout/AgentCheckoutCompleteApiTest.java`。

---

## 2. 阶段三完成范围

- `POST /checkout_sessions/{id}/complete`
- 以 `agent_checkout_session_item` 快照为唯一商品/金额来源，不重新取价
- 按 SKU 快照定位商品，直扣 `product.stock`（Wiki 补充澄清：不用 `reserved_stock`），库存不足 `409 STOCK_NOT_ENOUGH`
- `buyer.phone` 已注册则订单归属该账号，未注册则自动建号；订单必须归属注册账号
- `shipping_address` 可选：提供时写入订单收货人、手机号与完整地址
- 生成 Web `orders` + `order_item`，回填会话 `order_*` 与 `completed`
- 已 completed 会话重复 complete 返回同一订单，不重复建单/扣库存
- 非 `in_progress`（如已取消）会话拒绝 complete

---

## 3. 阶段四完成范围

- `complete` 事务提交后触发 `session.completed` 回调，失败不回滚下单
- `order.status_changed` 回调：订单状态变化时触发
- `agent_checkout_callback_log` 写日志、payload 留存、原样重发
- 失败指数退避、最多 5 次、超限置 `FAILED`，回写会话 `callback_*` 字段
- Web 订单状态镜像为 `agent_checkout_message` 的 `system/order_status` 消息
- 不改写 ACP 会话终态 `completed`

---

## 4. 不属于 C 的部分

B 的 `update` / `cancel`、消息流与 `/api/agent/chat` 主体；B 在发现文档开启 `checkout`；D 的全链路联调；E 的公网部署与真实 `callback_url`；Web 端手机号+验证码登录属于 Web 配套需求，不在 C 范围。

---

## 5. 验证结果

```powershell
mvn -Dtest=AgentCheckoutCompleteApiTest test
mvn test
```

- `AgentCheckoutCompleteApiTest`：`Tests run: 8, Failures: 0, Errors: 0, Skipped: 0`（阶段三 6 + 阶段四 2）
- 全量回归：`Tests run: 240, Failures: 0, Errors: 0, Skipped: 0`

本机默认 JDK 为 17，编译需指定 JDK 21：

```bash
JAVA_HOME="C:/Users/13703/.jdks/jdk-21.0.2" PATH="C:/Users/13703/.jdks/jdk-21.0.2/bin:$PATH" mvn -f "D:/Study/软件工程实践/在线购物系统/Agent升级/online-shop-4.0-v2/online-shop-4.0/mall-back-v4-copy/pom.xml" test
```

---

## 6. 待联调

1. B 完成 `update` / `cancel` 后，由 D 跑全链路。
2. 5 个端点齐备后由 B 在 `/.well-known/acp.json` 追加 `checkout`。
3. 真实 `callback_url` 由 E/D 提供；本地可用 `http://127.0.0.1:1/hook` 验证失败重试日志。
4. A2 会话创建已按补充澄清统一 buyer 四字段（含 `phone`）并落库 `buyer_phone`；C 的 `complete` 不传 buyer 时优先使用该会话快照，传 `buyer.phone` 时覆盖，A/C 口径已对齐。（Cart buyer 四字段统一属阶段二 C 交付范围，不在 C2。）
