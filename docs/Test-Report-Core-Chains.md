# Shoebill Gateway 核心链路自动化测试报告

> **测试分支**：`test/core-chain-verification`（基于 `master` 提交 `a9703fc`；其中 `GET /v1/models` 鉴权修复亦同步提供独立分支 `fix/models-disabled-user-auth`）
> **测试日期**：2026-12-31
> **测试结论**：**通过（后端 L0–L4 全量 74/74 自动化用例全绿 + 10,773 条真实脱敏 Codex 语料全量压测 11,599 笔请求零串台/零误差四方对账 + 前端 TypeScript 类型检查 + L5 Playwright 无头 Chromium UI E2E 11/11 全绿）**；测试过程中共发现并修复 **6 个 P0 / 安全 / 前端阻塞级缺陷**（含 5 个后端缺陷 + 1 个真实浏览器渲染才暴露的弹窗下拉框 `z-index` 遮挡缺陷），另整理 **5 项建议对齐的口径/行为注意点**供合入前复核。

---

## 一、测试环境与结论总览

### 1.1 实测环境配置

| 组件 | 版本 / 配置 | 运行形态 |
| --- | --- | --- |
| JDK / Maven | OpenJDK 21.0.13 / Maven 3.9+（`spring.threads.virtual.enabled=false`） | 本地 JVM |
| MySQL | `mysql:8.0`（`127.0.0.1:3306`，Hikari 500ms 超时） | Docker 容器（healthy） |
| Redis | `redis:7-alpine`（`127.0.0.1:6379`，Redisson 500ms / 0 重试） | Docker 容器（healthy） |
| RocketMQ | `apache/rocketmq:5.5.0`（NameSrv + Broker + Proxy gRPC `127.0.0.1:8081`） | Docker 容器（运行中） |
| E2E / L4 压测拓扑 | 核心链路双实例 `gw-e2e-1:18080` / `gw-e2e-2:18082`；双类 API Key 仿真双实例 `gw-key-1:18090` / `gw-key-2:18092`；L4 万级语料压测双实例 `gw-load-1:18100` / `gw-load-2:18102` + 可编程伪回答上游 | 测试套件自动拉起与清理 |
| 真实语料库（本地不入库） | 脱敏 Codex 历史回答 `local-corpus/codex_replies.jsonl`（**10,773 条**，7.5 MB，约 500 万字符；含 7,789 条中文、661 条代码块、93 条 Emoji、24 条含 `data:`/`[DONE]`） | 通过 `-Dshoebill.sim.corpus` 注入 |
| 前端 & 浏览器 E2E | Node.js 22 / TypeScript 5.7 / Vite 6 / Playwright `1.66.1` + 无头 Chromium (`Google Chrome 158`) | Mock（`:5174`）+ 真实全栈（`:5175 → :18120`） |

### 1.2 执行结果汇总

| 验证项 | 运行命令 | 用例数 | 通过 | 失败 / 错误 | 跳过 | 耗时 | 结论 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 默认无外依回归（L0 + L1） | `cd backend && mvn test` | 74 | 57 | 0 | 17（L2–L4 按需启用） | ~35s | **PASS** |
| 全量实环境回归（L0 + L1 + L2 + L3） | `cd backend && mvn test -Dshoebill.it.enabled=true` | 74 | 71 | 0 | 3（L4 需挂外部语料） | 3m 51s | **PASS** |
| L1 大规模真实语料压测（200 用户 Key + 50 上游 Key） | `mvn test -Dtest=ApiKeyDualMockSimulationTest -Dshoebill.sim.corpus=... -Dshoebill.sim.keyCount=200 -Dshoebill.sim.providerKeyCount=50` | 4 | **4** | **0** | **0** | 22.9s | **PASS** |
| L3 双实例大规模真实语料仿真（60 用户 Key + 20 上游 Key） | `mvn test -Dtest=ApiKeyDualPassSimulationE2EIntegrationTest -Dshoebill.it.enabled=true -Dshoebill.sim.corpus=... -Dshoebill.sim.keyCount=60 -Dshoebill.sim.providerKeyCount=20` | 5 | **5** | **0** | **0** | 82.9s | **PASS** |
| L4 万级全量语料压测 + 对抗样本 + PRD #7 四方对账（11,599 真实请求） | `mvn test -Dtest=RealCorpusFullScaleLoadE2EIntegrationTest -Dshoebill.it.enabled=true -Dshoebill.sim.corpus=...` | 3 | **3** | **0** | **0** | 2m 52s | **PASS** |
| 前端静态类型检查 & 生产构建 | `cd web && npm run typecheck && npm run build:live` | - | - | 0 | - | ~5s | **PASS** |
| L5 前端 UI E2E（Mock 零后端，无头 Chromium） | `cd web && npm run test:e2e` | 7 | **7** | **0** | **0** | 28.0s | **PASS** |
| L5 前端 + 真实网关全栈 UI E2E（无头 Chromium） | `./scripts/run_playwright_live.sh` | 4 | **4** | **0** | **0** | 19.6s | **PASS** |

> **说明**：L2/L3 真中间件测试通过 `-Dshoebill.it.enabled=true` 启用，L4 万级外部语料压测需同时传入 `-Dshoebill.sim.corpus=<语料路径>`；默认 `mvn test` 与 `cd web && npm run test:e2e` 均保持 100% 零外部依赖秒跑，所有全栈测试数据与进程均自动清理。

---

## 二、核心链路梳理（8 条端到端链路）

```mermaid
flowchart TB
    Client["客户端 (OpenAI SDK / 运维台)"]
    L1["L1 入口单机 QPS 与前置鉴权 (ServiceQpsFilter / ChatController)"]
    L2["L2 美元额度预检、Lua 原子准入与直连转发 (ChatAdmissionService / ChatStreamSession)"]
    L3["L3 分布式公平排队与跨实例回程交接 (RocketMQ LiteTopic / WaitQueueConsumer / InternalGrantController)"]
    L4["L4 上游 429 降容恢复与执行期取消/Detach (record_upstream_429.lua / Detach + HardCap)"]
    L5["L5 三档缓存计费、TPM 结算与异步持久化 (release_and_settle.lua / FIFO QuotaSync / UsageRecordWriter)"]
    L6["L6 Fail-Closed 基础设施故障熔断 (500ms / 0 重试 -> 503 500001)"]
    L7["L7 管理后台、RLock 并发容量保护与多实例热更新 (GroupAdminService / ConfigSnapshotStore RTopic)"]
    L8["L8 指标采集、实时大盘与有序优雅停机 (CapacitySyncTask / DashboardService / GracefulShutdown)"]

    Client --> L1 --> L2
    L2 -- "容量满入队" --> L3 --> L2
    L2 --> L4
    L2 --> L5
    L1 & L2 & L7 -. "依赖异常" .-> L6
    Client -. "/admin/api/*" .-> L7 -. "快照/QPS 热更" .-> L1
    L2 & L7 --> L8
```

| 链路编号 | 核心链路名称 | 关键代码与资源 |
| --- | --- | --- |
| **L1** | 入口单机 QPS 防护、请求校验与前置鉴权 | `ServiceQpsFilter`, `ChatRequestValidator`, `ChatController`, `ChatAdmissionService.precheckIdentityAndModel`, `GlobalExceptionAdvice` |
| **L2** | 美元额度预检、双层 Lua 原子准入与直连代理（流式/非流式） | `TokenEstimator`, `quota_check_and_inc.lua`, `acquire_or_enqueue.lua`, `UpstreamRequestFactory`, `ChatStreamSession`, `SseLineSubscriber`, `LeaseHeartbeat` + `renew_leases.lua` |
| **L3** | 分布式公平排队、策略 A 饥饿保护与跨实例回程交接 | `RedissonRateLimiterFacade`, `LiteSubscriptionManager`, RocketMQ `topic_ratelimit_wait`（`q_{g}_{m}_{u}`）, `WaitQueueConsumer`, `grant_queued.lua`, `GrantCallbackClient`, `InternalGrantController`, `cancel_ticket.lua` |
| **L4** | 上游 429 自适应降容恢复与执行期取消/超时（含 Detach） | `record_upstream_429.lua`, `CapacityMath`, `ChatStreamSession.cancelByCallerOrTimeout`（`supportsCancel=true/false` + `non_cancellable_hard_cap_seconds`） |
| **L5** | 三档缓存美元计费、TPM 多退少补与异步双写持久化 | `TokenSettlementMath`, `release_and_settle.lua`（`settle_guard` 幂等）, `QuotaSyncProducer`, RocketMQ FIFO `topic_user_quota`, `QuotaSyncConsumer`, `UsageRecordWriter` |
| **L6** | Fail-Closed 基础设施故障熔断 | `RedissonConfig`（500ms / 0 重试）, HikariCP（500ms）, `DependencyExceptions`, `GlobalExceptionAdvice`（统一 `503`/`500001` 无 `type` 字段） |
| **L7** | 管理后台鉴权、RLock 并发占比保护与多实例热更新 | `AdminTokenInterceptor`, `AdminController`（`/admin/api/*`）, `AdminService`, `GroupAdminService`（Redisson `RLock`）, `ConfigSnapshotStore`（`RTopic` + 30s 指纹兜底） |
| **L8** | Prometheus 监控、实时大盘与有序优雅停机排空 | `CapacitySyncTask`, `ShoebillReporterImpl`, `DashboardService`, `GatewayGracefulShutdownLifecycle`（Phase `MIN+1000 → MIN+500 → MIN+100`） |

---

## 三、全量测试套件执行明细（15 个测试类 / 74 个用例）

### 3.1 已有 L0 静态与纯计算测试（回归全绿）

| 测试类 | 用例数 | 结果 | 耗时 | 覆盖重点 |
| --- | --- | --- | --- | --- |
| [`ModulithArchitectureTest`](../backend/src/test/java/com/shoebill/ModulithArchitectureTest.java) | 3 | PASS | 4.51s | Spring Modulith 4 模块边界、`ratelimiter` 零 Servlet 依赖、`ShoebillProperties` 零 Bean Validation |
| [`ShoebillPropertiesValidatorTest`](../backend/src/test/java/com/shoebill/ShoebillPropertiesValidatorTest.java) | 9 | PASS | 0.03s | Redis 500ms/0 重试、心跳 < 租期、RocketMQ Topic/CG 命名、429 降容因子约束 |
| [`ServiceQpsGuardAndValidatorTest`](../backend/src/test/java/com/shoebill/ServiceQpsGuardAndValidatorTest.java) | 7 | PASS | 0.14s | `ServiceQpsGuard`、`ChatRequestValidator`、`AdminRequestValidator`、`ApiErrorResponse` 无 `type` 契约 |
| [`CoreRateLimitMathAndTokenTest`](../backend/src/test/java/com/shoebill/CoreRateLimitMathAndTokenTest.java) | 4 | PASS | 1.04s | `CapacityMath` 严格阶梯取整、`TokenEstimator`（100k 分界）、`SseLineSubscriber` 状态闸、三档缓存计费 |
| [`LuaScriptsCoreTest`](../backend/src/test/java/com/shoebill/LuaScriptsCoreTest.java) | 5 | PASS | 0.30s | 7 个 Lua 脚本在 LuaJ 假 Redis 下的边界逻辑 |
| [`AdminContractCoreTest`](../backend/src/test/java/com/shoebill/gateway/admin/AdminContractCoreTest.java) | 4 | PASS | 0.04s | Jackson 可空字段、Dashboard 12 桶趋势与 KPI、额度固定窗口顺延 |

### 3.2 本次新增 L1–L4 核心链路、双类 API Key 与全量语料压测（全部通过）

| 层级 | 测试类 | 用例数 | 结果 | 耗时 | 覆盖链路与场景 |
| --- | --- | --- | --- | --- | --- |
| **L1** | [`WebSecurityAndFilterChainTest`](../backend/src/test/java/com/shoebill/gateway/web/WebSecurityAndFilterChainTest.java) | 4 | **PASS** | 2.49s | L1/L6/L7：`ServiceQpsFilter` `429/200001` 拦截与跳过 `/admin/api/*`；`/v1/chat/completions` 与 `/v1/models` 鉴权/模型停用/未授权 `excluded` 落库；`GlobalExceptionAdvice` 对 Redis/SQL/DAO/嵌套超时统一返回 `503/500001` 且零内部信息泄漏；`AdminTokenInterceptor` 令牌与免登模式 |
| **L1** | [`ModelsEndpointAuthTest`](../backend/src/test/java/com/shoebill/gateway/proxy/ModelsEndpointAuthTest.java) | 1 | **PASS** | 3.09s | L1 回归：验证 `GET /v1/models` 严格拦截 `disabled` 用户、孤儿用户、停用 Key 与缺失 Header，均返回 `401/100001` + `WWW-Authenticate: Bearer` 且无 `type` 字段 |
| **L1** | [`ApiKeyDualMockSimulationTest`](../backend/src/test/java/com/shoebill/gateway/proxy/ApiKeyDualMockSimulationTest.java) | 4 | **PASS** | 5.50s（200Key 实测 22.9s） | **双类 API Key 专项（L1）**：11 种 Header 畸形/伪造/用户×Key 矩阵双入口验证 + `invalid_api_key` 审计；`AdminService` Key 停用/恢复/软删除状态机与快照剔除；支持 `-Dshoebill.sim.corpus` 注入真实语料，实测 **200 把用户 Key + 50 把上游 Provider Key** 并发混合流式/非流式零串台、零 `sb-sk-*` 泄漏 |
| **L1** | [`ChatProxyAndSessionLifecycleTest`](../backend/src/test/java/com/shoebill/gateway/proxy/ChatProxyAndSessionLifecycleTest.java) | 9 | **PASS** | 14.8s | L2/L3/L4/L5/L6：内嵌 `HttpServer` 上游；非流式与流式 SSE（`include_usage=true` 注入 + `[DONE]` 保序）；多 Key Round-Robin 与零 Key `502` 回退；额度不足 `100005` 与无上限跳过；超 TPM `200002` 与满队 `200003`；`/internal/ratelimiter/grant` `401/410/200/duplicate`、**放行早于 `ENQUEUED` 回调注册竞态回归**、排队超时及 `ALREADY_GRANTED` 回滚；上游 429 零重试 `300001` 与 500 `300002`；可取消 vs 不可取消 Detach 自然完成与硬上限强掐；并发终态单记录保证；准入线程池满 `503/500001` |
| **L1** | [`PersistenceAdminAndLifecycleTest`](../backend/src/test/java/com/shoebill/gateway/async/PersistenceAdminAndLifecycleTest.java) | 7 | **PASS** | 0.69s | L5/L7/L8：`UsageRecordWriter` 微批写入/批次异常降级单条/`droppedCount`/停机排空；`QuotaSyncConsumer` 单调窗口与用量防旧覆盖/毒丸丢弃/DB 异常返回 `FAILURE`；`QuotaSyncProducer` 失败缓冲重试与 30s Redis 快照对账；`GroupAdminService` 占比 >100% `400002`/重复组 `400003`/RLock 忙 `400006`/Redis 异常透传 `503`；`AdminService` 删除保护 `400005`/上游 Key `****xxxx` 脱敏/网关 Key 哈希存储/额度联动 Redis；`ConfigSnapshotStore` 30s 指纹兜底更新 `ServiceQpsGuard`；`CapacitySyncTask` Prometheus 指标与 `GatewayGracefulShutdownLifecycle` 阶段顺序 |
| **L2** | [`RealMiddlewareContractIntegrationTest`](../backend/src/test/java/com/shoebill/integration/RealMiddlewareContractIntegrationTest.java) | 3 | **PASS** | 46.06s | L2/L3/L5/L7 真实中间件：真 Redis 7 运行全量 7 个 Lua 脚本；10 线程真实 Redisson `RLock` 互斥（`maxHolders == 1`）；真 RocketMQ 5.5 `ConsumeResultSuspend(200ms)` 6 轮实测（`attempts=[1, 2, 2, 2, 2, 2]`, `deltasMs=[312, 301, 300, 379, 219]`）、多通道零株连 FIFO、`topic_user_quota` 3 用户 × 15 条严格按 `userId` 局部有序、Redisson `RTopic` 双订阅扇出 |
| **L3** | [`GatewayDualInstanceE2EIntegrationTest`](../backend/src/test/java/com/shoebill/integration/GatewayDualInstanceE2EIntegrationTest.java) | 6 | **PASS** | 76.69s | 双实例全栈 E2E（`gw-e2e-1:18080` + `gw-e2e-2:18082` + `MockUpstream:18181`）：覆盖管理鉴权、10 线程跨机 RLock 改占比、`RTopic` 跨机热更、流式/非流式多 Key 轮询、三档缓存计费、MySQL `usage_records` 与 RocketMQ FIFO `users.quota_used` 异步落库、低额度 `100005` vs 未挂载 `100004`、单次超 TPM `200002`、排队满 `200003`、单用户并发排队对同组用户零株连 + 跨机回程放行、组满排队超时（流式/非流式 `200004`）、上游 429 零重试降容 `1.0 → 0.80 → 0.64` + Prometheus 独立计数、不可取消 Detach 自然完成与硬上限强掐、实时大盘与零租约泄漏验证 |
| **L3** | [`ApiKeyDualPassSimulationE2EIntegrationTest`](../backend/src/test/java/com/shoebill/integration/ApiKeyDualPassSimulationE2EIntegrationTest.java) | 5 | **PASS** | 73.02s（60Key 实测 82.9s） | **双类 API Key 真实生产仿真 E2E（`gw-key-1:18090` + `gw-key-2:18092`）**：支持 `-Dshoebill.sim.corpus` 注入真实语料，实测 **60 把真实用户 Key + 20 把上游 Provider Key** 跨双实例流式/非流式零串台、停用/删除 Key 跨机 `RTopic` 热生效、同用户双 Key 共享排队与额度且明细隔离、用户换组/禁用权限联动 |
| **L4** | [`RealCorpusFullScaleLoadE2EIntegrationTest`](../backend/src/test/java/com/shoebill/integration/RealCorpusFullScaleLoadE2EIntegrationTest.java) | 3 | **PASS** | 172.3s | **万级真实语料极限压测与四方对账（`gw-load-1:18100` + `gw-load-2:18102`）**：① 全部 163 条对抗样本（24 条含 `data:`/`[DONE]` + 93 条 Emoji + Top 50 最长代码块）双模式 326 笔零偏差；② **100% 全部 10,773 条真实回答**（515 万字符）双实例全量并发扫库零串台、零丢库；③ PRD #7 500 混合多租户排队/429 降容/三档计费四方精确对账（`$0.000000` 偏差）+ 零 Redis 租约泄漏 |

### 3.3 本次新增 L5 前端 Playwright + 无头 Chromium UI E2E 测试（2 个套件 / 11 个用例）

| 模式 | 测试文件 | 用例数 | 结果 | 耗时 | 覆盖链路与场景 |
| --- | --- | --- | --- | --- | --- |
| **Mock 零后端** | [`admin-mock.spec.ts`](../web/e2e/admin-mock.spec.ts) | 7 | **PASS** | 27.7s | M1–M7 覆盖控制台全部 7 个视图（限流大盘 / 使用记录 / 用户组与容量 / 供应商与模型 / 用户 Key 额度 / 系统设置 / 设计规范）：深浅主题持久化、`AdminTokenModal` 存取与清除、大盘时间窗与下钻记录、默认组禁删与容量超配 >100%（`#400002`）红警阻断、上游 Key `****xxxx` 掩码（DOM 零明文）与 `400005` 删除保护、网关 `sb-sk-*` 一次性明文 SecretBox 弹窗与启停/删除、记录多维筛选/详情抽屉隐私声明、系统设置范围校验（`#400001`）与热更新保存；全程断言 **0 控制台错误、0 未捕获异常、0 非预期 HTTP 4xx/5xx** |
| **真实全栈联调** | [`admin-live.spec.ts`](../web/e2e/admin-live.spec.ts)（经 [`run_playwright_live.sh`](../scripts/run_playwright_live.sh) 拉起） | 4 | **PASS** | 19.6s | L1–L4 驱动真实无头 Chromium ↔ Vite ↔ 真实 `ShoebillApplication`（`:18120`）↔ MySQL 8 / Redis 7 / RocketMQ 5.5 + 嵌入式 Mock OpenAI 上游：① 未配置 Token 触发真实 `401/#100002` 自动弹出 `AdminTokenModal` 并鉴权恢复；② 纯浏览器 UI 全链路创建供应商 + 上游 Key + 模型 + 组 + 100% 容量 + 用户 + 签发真实 `sb-sk-*` Key；③ 用浏览器签发的 Key 发起真实 `/v1/models` 及非流式/SSE `/v1/chat/completions`（透传真实语料回答，上游零 `sb-sk-*` 泄漏），随后在浏览器「使用记录」与「限流大盘」核验 MySQL 真实落库金额（`$0.006000`）与零正文泄漏；④ 在浏览器停用/恢复/删除 Key 及停用/恢复用户（缺陷 #4 浏览器端闭环），即时校验真实网关返回 `401/#100001` 与 `200` |

---

## 四、PRD 6A 12 条验收标准实测对照 & L4 万级语料压测数据

### 4.1 PRD 6A 12 条验收矩阵

| # | PRD 验收要点 | 验证层级与状态 | 实测结果说明 |
| --- | --- | --- | --- |
| 1 | 组容量满排队；超最长等待拒绝并区分流式/非流式契约 | **L1 + L3 PASS** | `smallConcModel`（总并发 2、`maxWaitSeconds=2`）实测非流式返回 `429/200004`，流式先吐 `: keepalive` 再吐 SSE `200004` 帧后关闭 |
| 2 | 老用户个人上限积压时，新用户可在组余量下直接放行 | **L2 + L3 PASS** | 用户 A1 满个人并发并排队时只写 `waiters:u`、不写 `pub_waiters`，同组用户 A2 在 `gw-2` 直接 `DIRECT_GRANTED` |
| 3 | 单用户并发上限生效，超出排队并按 FIFO 放行 | **L2 + L3 + L4 PASS** | 用户 A1 并发受限于 1，后续请求经 RocketMQ LiteTopic `q_{g}_{m}_{u}` 排队并经跨实例回程完成 `queued_allow`（L4 压测实测 426 笔并发排队放行零失败） |
| 4 | 额度不足 `403/100005`（含剩余金额与重置时间）与未挂载 `403/100004` 区分 | **L1 + L3 PASS** | `$0.000001` 额度消耗后返回 `403/100005`（含 `remaining_quota_usd`/`reset_time`、无 `type`），未挂载模型返回 `403/100004` |
| 5 | 上游 429 零重试；`×0.8` 降容（下限 `0.5`）与 60s 恢复；独立指标统计 | **L1 + L2 + L3 + L4 PASS** | L3 实测 2 次 429 降容至 `0.64`；L4 压测 26 次上游 429 实测 `retries=0`、降容收敛至下限 `0.500000`，Prometheus `shoebill_upstream_429_total == 26` |
| 6 | 排队取消、执行取消、零输出取消正确释放/修正 TPM/写唯一记录 | **L1 + L2 PASS** | 验证 `cancel_ticket`、`ALREADY_GRANTED` 竞态回滚、并发终态竞争单记录保证、零输出计费 `0.000000` |
| 7 | 大盘与 Prometheus 指标可用（含混合压测 ±5% 对账） | **L1 + L3 + L4 + L5 PASS** | L4 实测 500 混合压测：**Client / 上游 / MySQL `usage_records` / MySQL `users.quota_used` / Prometheus / 大盘**四方对账 **0.00% 误差**（金额精确到 `$1.456227` 完全一致）；L5 无头浏览器验证大盘与记录实时展示 |
| 8 | 个人并发排队不阻塞同组其他用户 | **L2 + L3 + L4 PASS** | 同组用户 A2 在 A1 排队期间零阻塞直连放行 |
| 9 | 公共排队防插队 + 策略 A 饥饿保护 + 单次超组 TPM `429/200002` | **L1 + L2 + L3 PASS** | 真 Redis 7 验证 `pub_waiters`、策略 A `reserve` 锁与 `SUSPEND_RESERVED`；L3 实测 45,000 > 组 TPM 42,000 直接 `429/200002` |
| 10 | 超单用户排队上限返回 `429/200003` | **L1 + L3 PASS** | `userConcurrencyLimit=1, userQueueLimit=2` 并发 5 个慢请求，2+ 个立即返回 `429/200003` |
| 11 | 组百分比硬隔离总和 ≤ 100% + 并发修改 RLock 保护 | **L1 + L2 + L3 + L5 PASS** | 120% 返回 `400/400002`；10 线程并发跨双实例修改仅返回 `200` 或 `409/400006`，最终总和 ≤ 100%；L5 浏览器验证前端超配红警与保存禁用 |
| 12 | 不可取消上游超时后进入 Detach 续读至自然结束或硬上限强掐 | **L1 + L3 PASS** | L3 实测第 1s 返回 `504/300003` 后 Redis 并发租约保持不减；自然结束记 `upstream_stopped=false` 并全额计费；硬上限 1s 强掐记 `upstream_stopped=true` 并立即释放租约 |

### 4.2 L4 万级真实语料压测实测数据（10,773 条脱敏 Codex 回答）

| 压测波次 | 请求规模 | 核心实测指标 | 对账 / 校验结论 |
| --- | --- | --- | --- |
| **Order(1) 恶意对抗样本** | 163 条独特对抗样本 × 2（SSE + 非流式）= **326 笔** | 覆盖全部 24 条含 `data:`/`[DONE]` + 93 条 Emoji 代理对 + Top 50 最长（~3KB）代码块；耗时 `5.39s` | **0 字节偏差**、0 SSE 误截断、0 `sb-sk-*` 泄漏 |
| **Order(2) 100% 全量扫库** | **10,773 / 10,773**（5,387 SSE + 5,386 非流式，50 把真实用户 Key + 24 把上游 Key） | 共转发 **5,146,792 字符**，耗时 `82.85s`，双实例吞吐 **130.0 req/s**，延迟 `p50=115ms / p95=554ms / p99=833ms / max=1511ms` | **100% 零串台**、MySQL 落库 `10,773/10,773`、`UsageRecordWriter` 丢弃 `0`、24/24 上游 Key 命中、优雅停机排空 `4~5ms` |
| **Order(3) PRD #7 混合压测与四方对账** | **500 笔**（3 组 50/30/20%、20 计费用户 × 40 Key、含排队/429/500/401/403） | `ok=439`（其中 `queued_allow=426`）、`up429=26`（`retries=0`，降容至 `0.500000`）、`up500=11`、`auth401=13`、`forbidden403=11`、`qTimeout=0`；耗时 `12.24s` | MySQL `rows=500 / success=439 / costUsd=$1.456227` == `SUM(users.quota_used)=$1.456227` == Prometheus `reqs=489 / up429=26 / costUsd=$1.456227`；Redis 泄漏租约 **`0`** |

---

## 五、本次测试发现并已修复的 6 个 P0 / 安全 / 前端阻塞缺陷

> 修复代码均拆分为独立小提交（其中缺陷 4 另提供纯修复分支 `fix/models-disabled-user-auth`），方便同学单独审阅或 cherry-pick 到 `master`。

### 缺陷 1（P0）：流式 SSE 上游响应头延迟到 EOF 才判定，导致真实流式请求丢失全部正文块与并发乱序

- **发现阶段**：L1 `ChatProxyAndSessionLifecycleTest.streamDirectAllowInjectsIncludeUsageAndForwardsSseToDone`
- **根因定位**（[`ChatStreamSession.java`](../backend/src/main/java/com/shoebill/gateway/proxy/ChatStreamSession.java)）：
  1. 原实现使用 `upstreamHttpClient.sendAsync(req, HttpResponse.BodyHandlers.fromLineSubscriber(sub))` 并在 `future.thenAccept(resp -> sub.onUpstreamHeaders(resp.statusCode()))` 中回调响应头状态码。在 JDK 21 `HttpClient` 中，`fromLineSubscriber` 直到整个响应体到达 EOF（即 `sub.onComplete()` 之后）才会完成 `CompletableFuture<HttpResponse<Void>>`。这导致整个流式期间 `headersReady` 始终为 `false`，所有行被滞留在最多 512 行的 `preHeaderLines` 中；流结束时 `onComplete()` 先于 `onUpstreamHeaders(200)` 触发，直接把 `SseEmitter` 以空内容关闭并按 `0` 输出结算，随后才回放的 chunk 全部因 `callerFinished == true` 被丢弃。
  2. `enqueueWrite` 直接向 32 线程 `streamWriterExecutor` 提交独立任务，且普通 chunk 任务检查 `callerFinished.get()`；当尾帧 `[DONE]` 提前将 `callerFinished` 置为 `true` 或在多线程下抢先拿到 `writeLock` 时，前序数据块会被丢弃或乱序。
- **修复方案**：
  1. 改用自定义 `HttpResponse.BodyHandler<Void>` 在 `responseInfo` 到达瞬间立刻调用 `sub.onUpstreamHeaders(statusCode)`，非 2xx 直接返回 `BodySubscribers.discarding()`，2xx 返回 `BodySubscribers.fromLineSubscriber(sub)` 实现真正的首包状态闸与实时逐行推流。
  2. 在 `ChatStreamSession` 内增加每会话轻量化 `ConcurrentLinkedQueue<Runnable>` + `AtomicBoolean` 串行排空器，复用原 `streamWriterExecutor` 平台线程池，保证单连接内 SSE 帧严格 FIFO 输出，chunk 仅校验 `pr.isStreamEnded() || detachMode.get()`。

### 缺陷 2（P0）：不可取消 Detach 硬上限强掐触发 `CancellationException` 竞态，错误覆写 `upstream_stopped = 0`

- **发现阶段**：L1 `ChatProxyAndSessionLifecycleTest` Detach 硬上限用例（对应 PRD #12）
- **根因定位**（[`ChatStreamSession.java`](../backend/src/main/java/com/shoebill/gateway/proxy/ChatStreamSession.java)）：
  硬上限调度器触发后先置 `finalUpstreamStopped = 1`，随后调用 `pr.cancelUpstreamFutures()` 取消上游 `CompletableFuture`，该取消会立刻以 `CancellationException` 触发 `future.exceptionally(...)` 进入 `onNonStreamError(...)`；此时 `leaseReleased` 仍为 `false` 且 `detachMode == true`，导致 `onNonStreamError` 将 `finalUpstreamStopped` 覆写回 `0` 并抢先完成结算落库。
- **修复方案**：
  新增 `AtomicBoolean forceStopped`，在支持取消终止、硬上限强掐、以及优雅停机强制中止前先置 `forceStopped.set(true)`，并在 `onUpstreamStreamError` / `onUpstreamStreamComplete` / `onNonStreamResponse` / `onNonStreamError` 入口判断 `forceStopped.get()` 直接忽略取消副作用。

### 缺陷 3（P0）：RocketMQ 5.5.0 拒绝 `liteTopic` 包含冒号 `:`（错误码 `40020`），导致真实排队链路全失败

- **发现阶段**：L2 `RealMiddlewareContractIntegrationTest` 对接真实 RocketMQ 5.5.0 Proxy
- **根因定位**（[`RedisKeys.java`](../backend/src/main/java/com/shoebill/ratelimiter/internal/RedisKeys.java)、[`ChatAdmissionService.java`](../backend/src/main/java/com/shoebill/gateway/proxy/ChatAdmissionService.java)、[`VerifyLiteTopicRunner.java`](../backend/src/test/java/com/shoebill/VerifyLiteTopicRunner.java)）：
  原代码将 LiteTopic 通道命名为 `q:{groupId}:{modelId}:{userId}`（含冒号 `:`）。实测 Apache RocketMQ 5.5.0 Proxy 在 `subscribeLite` 时严格校验名称规则，直接抛 `BadRequestException [response-code=40020]: lite topic can only contain alphanumeric characters, hyphens(-), and underscores(_)`，导致所有触发排队的请求直接失败返回 503。
- **修复方案**：
  统一将 LiteTopic 命名修改为下划线格式 `q_{groupId}_{modelId}_{userId}`（同步更新 `RedisKeys.liteTopic`、`ChatAdmissionService` 以及 `VerifyLiteTopicRunner`）。同时根据实测数据（RocketMQ 5.5.0 在 `ConsumeResultSuspend` 首次挂起后将 `deliveryAttempt` 置为 `2` 并恒定保持 `[1, 2, 2, 2, 2, 2]` 不再增长），将 `VerifyLiteTopicRunner` 断言 1 校准为 `maxAttempt <= 2`。

### 缺陷 4（安全鉴权）：`GET /v1/models` 漏检用户禁用状态，导致已被禁用的用户仍可拉取模型列表

- **发现阶段**：用户端 API Key 专项复查与 L1 `ModelsEndpointAuthTest` / L3 `ApiKeyDualPassSimulationE2EIntegrationTest`
- **根因定位**（[`ChatAdmissionService.java`](../backend/src/main/java/com/shoebill/gateway/proxy/ChatAdmissionService.java)）：
  `ConfigSnapshotStore` 在构建 `byKeyHash` 时只要 Key 本身是 `active` 即载入快照。`precheckIdentityAndModel`（`/v1/chat/completions`）在 `authenticateKey` 之后额外校验了 `user == null || !"active".equals(user.status())`，但 `listAllowedModels`（`GET /v1/models`）漏掉了该校验，导致管理员将用户状态设为 `disabled` 后，该用户依然能凭旧 Key 调通 `GET /v1/models` 返回 HTTP 200 模型列表。
- **修复方案**：
  在 `ChatAdmissionService.listAllowedModels` 中补齐与 `precheckIdentityAndModel` 一致的 `UserIdentity` 存在性与 `"active"` 状态校验，未通过时返回 `401 / 100001` + `WWW-Authenticate: Bearer`，并统一使用 `user.groupId()` 过滤模型列表。

### 缺陷 5（P0 高并发竞态）：RocketMQ 放行回调早于 `ENQUEUED` 回调注册到达，导致僵尸请求永久挂起与租约/定时器泄漏

- **发现阶段**：L4 `RealCorpusFullScaleLoadE2EIntegrationTest` 10,773 条真实语料高并发压测（首次压测出现 30s 超时且双实例优雅停机均报活跃请求残留）
- **根因定位**（[`PendingRequest.java`](../backend/src/main/java/com/shoebill/gateway/proxy/PendingRequest.java)、[`ChatAdmissionService.java`](../backend/src/main/java/com/shoebill/gateway/proxy/ChatAdmissionService.java)）：
  1. `ChatAdmissionService` 先调用 `pendingRequestRegistry.register(pr)` 并通过 `acquireOrEnqueueWithPublish` 发消息到 RocketMQ，直到该函数返回 `ENQUEUED` 后才调用 `pr.setStartUpstreamCallback(...)` 和 `startQueuedLifecycleTimers(...)`。
  2. 高并发下（例如 GCRA RPM 0.5ms 微突发入队后瞬间恢复可用），RocketMQ 消费者可在 1ms 内完成消费并回调 `/internal/ratelimiter/grant`：`InternalGrantController` 将状态切为 `RUNNING`、提升正式 Redis 并发租约、调用 `pr.startUpstreamAsync()`——但此时 `startUpstreamCallback` 仍为 `null`，直接静默返回。结果该请求永不发上游、永不触发 `maxExecSeconds`、永不结束 Tomcat 连接，并泄漏正式租约与后续才注册的心跳定时器。
- **修复方案**：
  1. 在 `PendingRequest` 中引入 `callbackLock` 会合机制（`startUpstreamRequested` / `startUpstreamExecuted` / `queuedCancelRequested` / `queuedTimeoutRequested` / `queueTimersCancelled`）：即使放行或超时回调先于注册到达，也会在 `setStartUpstreamCallback` / `setQueueTerminationCallbacks` 注册瞬间原子补执行且严格只执行一次；同时任何在 `cancelQueueTimers` 或状态离开 `QUEUED` 后才注册的排队定时器会被立刻取消。
  2. 在 `ChatAdmissionService.startQueuedLifecycleTimers` 入口增加 `pr.currentState() != QUEUED` 早退保护，并补充 L1 必现回归测试 `grantArrivingBeforeEnqueuedCallbackRegistrationStillStartsUpstreamAndReleasesLease`。修复后 10,773 条全量扫库 0 挂起、双实例优雅停机 4~5ms 瞬间完成。

### 缺陷 6（前端阻塞交互）：弹窗 / 抽屉内的 `<Select>` 下拉框层级低于遮罩层，真实浏览器中完全被遮挡无法点击

- **发现阶段**：L5 Playwright 无头 Chromium UI E2E（`admin-mock.spec.ts` M4 / M5，真实浏览器指针点击事件被遮罩拦截）
- **根因定位**（[`select.tsx`](../web/src/components/ui/select.tsx)、[`dialog.tsx`](../web/src/components/ui/dialog.tsx)、[`tokens.css`](../ui/tokens.css)）：
  `ui/tokens.css` 定义 `--sb-z-dropdown: 40`、`--sb-z-modal: 60`、`--sb-z-toast: 80`。Radix `<SelectPrimitive.Portal>` 将下拉层挂在 `<body>` 根部并使用 `z-[var(--sb-z-dropdown)]`（`40`），低于 `<DialogPrimitive.Overlay>` 的 `z-[var(--sb-z-modal)]`（`60`）。因此在真实浏览器中打开任意弹窗/抽屉后，所有内嵌下拉选择器——包括新建/编辑模型抽屉的「所属供应商」、新建/编辑用户弹窗的「所属用户组 / 账号状态 / 额度周期」、编辑供应商弹窗的「供应商状态」——展开后均被弹窗半透明遮罩层完全盖住并拦截鼠标点击，无法完成表单选择。此外，[`index.html`](../web/index.html) 缺失图标声明，导致首次加载稳定产生 1 条 `/favicon.ico 404` 控制台报错。
- **修复方案**：
  1. 将 [`select.tsx`](../web/src/components/ui/select.tsx) 的 `SelectPrimitive.Content` 层级调整为 `z-[70]`（严格位于 `--sb-z-modal: 60` 之上、`--sb-z-toast: 80` 之下，与 `tooltip.tsx` 处理策略一致）。
  2. 在 [`index.html`](../web/index.html) 补齐内联 Shoebill SVG Favicon，并重新执行 `npm run build:live` 更新 `backend/src/main/resources/static/` 生产静态包。修复后 Mock（7/7）与真实全栈（4/4）无头浏览器套件全部零报错通过。

---

## 六、代码审阅发现的 5 项待确认事项（未改动业务语义）

以下 5 点并非阻塞性 Bug，但测试同学在联调/文档核对时需特别注意，建议与作者确认是否调整：

1. **文档与代码路径差异**：`README.md` 中描述管理台 API 为 `/api/admin/*`，但实际后端 `AdminController` 与 `GatewayWebConfig` 路由为 **`/admin/api/*`**（前端 `web/` 也调用 `/admin/api/*`），建议同步修正 `README.md`。
2. **第一层单机 QPS 拦截与大盘统计口径差异**：`ServiceQpsFilter` 拦截 `429/200001` 时只调用 `reporter.recordServiceQpsRejected()` 写入 Prometheus，不落库 MySQL `usage_records`；而 `DashboardService` 的 `serviceQpsRejectCount` KPI 从 `usage_records` 读取。因此大盘页面中该项恒为 0，仅在 Grafana/Prometheus 中可见。
3. **流式排队首帧即提交 HTTP 200 Header**：`ChatAdmissionService` 对流式排队任务以 `initialDelay=0L` 启动心跳并立即发出 `: keepalive` 提交响应头；因此流式请求一旦进入排队，后续无论是排队超时（`200004`）还是放行后上游异常（`300001`/`300002`/`300003`），均以 **HTTP 200 + SSE `data: {"error":...}`** 返回，而非 HTTP 4xx/5xx 状态码。
4. **`Authorization` 的 `Bearer` 前缀区分大小写**：`ChatAdmissionService.authenticateKey` 使用 `startsWith("Bearer ")`，若客户端发送小写 `bearer sb-sk-...` 会返回 `401 / 100001`（RFC 6750 / 7235 中认证 scheme 大小写不敏感，可按需放宽）。
5. **非法请求体校验先于 API Key 鉴权**：`ChatController.chatCompletions` 先调用 `requestValidator.validate(body)` 再调用 `precheckIdentityAndModel`，因此缺失 Key 且 body 非法时会先返回 `400 / 100006` 而非 `401 / 100001`（且不写 `invalid_api_key` 审计记录）。

---

## 七、复现与后续建议

### 快速复现命令

```bash
# 1. 无外部中间件快速回归（后端 L0 + L1，CI 推荐，57/57 通过）
cd backend && mvn test

# 2. 对接本地 Docker MySQL 8 / Redis 7 / RocketMQ 5.5 全量回归（L0–L3，71/71 通过）
cd backend && mvn test -Dshoebill.it.enabled=true

# 3. 挂载本机脱敏 Codex 真实回答语料库进行 L4 万级全量扫库 + 对抗测试 + 四方对账（详见 docs/Codex-Corpus-Simulation-Guide.md）
python3 scripts/extract_codex_corpus.py --limit 0
cd backend && mvn test -Dtest=RealCorpusFullScaleLoadE2EIntegrationTest \
  -Dshoebill.it.enabled=true -Dshoebill.sim.corpus="../local-corpus/codex_replies.jsonl"

# 4. 前端类型检查 + 零后端 Playwright 无头 Chromium UI E2E（Mock 模式，7/7 通过）
cd web && npm run typecheck && npm run test:e2e

# 5. 前端 + 真实网关全栈 Playwright 无头 Chromium UI E2E（自动拉起网关/Vite 并在结束时自动清理，4/4 通过）
./scripts/run_playwright_live.sh
```

### 后续可继续补充的专项验证

- **真实网络故障注入（Chaos Fail-Closed）**：在运行态网关上暂停 Redis / MySQL / RocketMQ 容器或用 Toxiproxy 注入 > 500ms 延迟，实测全部请求在 600ms 内收敛为标准 `503/500001`。
- **优雅停机期 `LiteSubscriptionManager` 日志收敛**：在停机阶段 `evictIdleChannels` 定时线程偶发在 RocketMQ Client `STOPPING` 后尝试 `unsubscribeLite` 打印 `WARN` 堆栈，建议在 `shutdown()` 时先停调度器再关 Consumer。
