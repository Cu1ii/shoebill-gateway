# Shoebill Gateway

Shoebill Gateway 是一款面向内部与多团队场景的 LLM 限流、订阅账号池调度、美元花费计量与运维一体化网关（Java 21 + Spring Modulith）。

网关提供双客户端协议入口：兼容 OpenAI `POST /v1/chat/completions`（流式 SSE 与非流式）和 `GET /v1/models`，并支持 TypeSafe Jev `POST /v1/systemone` 非流式决策接口；候选供应商按 `upstreamProtocol` 双向严格隔离（`SYSTEM_ONE` 仅服务 `/v1/systemone`；`OPENAI_CHAT`、`OPENAI_RESPONSES` 与 `CODEX_RESPONSES` 仅服务 `/v1/chat/completions`）。

## 核心特性

- **双层限流与公平排队**
  - 单机 Guava QPS 入口限流，结合 Redis 7 Lua 原子完成全局并发与 TPM（GCRA）校验。
  - 基于 RocketMQ 5.5 无实例 ID `LiteTopic`（`q:{groupId}:{modelId}:{userId}`）实现按用户隔离的 FIFO 队列。
  - 支持毫秒级 `ConsumeResultSuspend` 挂起、队头 10s 策略 A 饥饿保护，以及内网 HTTP 回程授权确认（`POST /internal/ratelimiter/grant`）。
  - 上游返回 429 时自动降速，并在冷却恢复后逐步回升容量。
- **供应商三维解耦、订阅账号池与 OAuth 凭证治理**
  - 供应商模型在计费模式 `BillingMode`（`PAY_AS_YOU_GO` / `SUBSCRIPTION`）、认证方式 `AuthType`（`API_KEY` / `OAUTH`）与上游协议 `UpstreamProtocol`（`OPENAI_CHAT` / `OPENAI_RESPONSES` / `CODEX_RESPONSES` / `SYSTEM_ONE`）三个维度解耦，其中 `CODEX_RESPONSES` 搭配 `OAUTH`，其余三者搭配 `API_KEY`。
  - 基于 Alibaba COLA 扩展点实现各厂商协议编解码与凭证注入，内部统一使用 `SupplierRequest` / `SupplierResponse` 契约。
  - 独立凭证表 `upstream_credentials` 采用 **AES-256-GCM** 加密落库；支持 ChatGPT / Codex 订阅账号在线 OAuth PKCE 授权与重新授权。
  - 基于 RocketMQ `DELAY` Topic（`topic_credential_refresh`）实现凭证定时预刷新（Redis 去重 + Redisson 分布式锁 + MySQL 乐观锁版本），并支持管理端手动触发刷新。
- **多供应商调度、会话亲和与受控 Failover**
  - 支持多供应商挂载、负载均衡、会话亲和（`affinity-ttl-seconds`，默认 `300s`）与有限次 Failover（`max-attempts`，默认 `3` 次；首 Token 发出后禁止切换供应商）。
  - 支持账号级 429 冷却（默认 `60s`）、连续失败摘除（默认阈值 `3` 次）与定时探活恢复（默认 `30s`），核心路由与熔断参数均可在系统设置页动态调整。
- **用户组容量隔离与美元花费三档计费**
  - 按模型总容量的百分比分配给各用户组，**同一模型分配给各用户组的百分比总和 ≤ 100%**。
  - 固定窗口额度支持 `5h` / `1w` / `1m`，默认基准 `$1.00` USD，也可配置为无上限；模型支持输入、缓存命中输入、输出三档单价（`USD / 1M tokens`）并支持供应商倍率（`用户消费 = 模型三档计算额 × 供应商倍率`）。
  - `PAY_AS_YOU_GO` 供应商支持实时余额原子预留并通过 RocketMQ FIFO 异步落账（`topic_supplier_ledger`）；`SUBSCRIPTION` 供应商不做供应商余额扣减，独立累计账号消费并维护订阅权益窗口（`upstream_entitlement_windows`）。
  - 后端全量使用 `BigDecimal` 计算；Redis Lua 使用整数 micro-USD（`1 USD = 1,000,000 micro-USD`）原子预留扣减；通过 RocketMQ FIFO Topic（`topic_user_quota`，按 `userId` 分区有序）异步回写 MySQL；零输出取消、超时或被拒绝的请求不计费（`$0.000000`）。
- **Fail-Closed 与统一错误契约**
  - Redis / MySQL 连接与命令超时统一为 500ms 且 0 重试；基础设施故障返回 HTTP `503`（`code: "500001"`），对外错误体统一为 `{"error":{"code":"<6位错误码>","message":"..."}}`，不包含 `type` 字段。
  - 启用 Spring Modulith JDBC 事件注册表（`EVENT_PUBLICATION`），确保消费结算等关键领域事件持久化、重投与重启恢复。
- **内置运维台与可观测性**
  - 内嵌 React 18 + Tailwind v4 控制台，包含 7 个主业务页面（限流大盘、额度监控、使用记录、用户组与容量、供应商与模型、用户 / Key / 额度、系统设置）及 Design System 预览页，支持亮暗主题切换。
  - 使用记录支持 `reasoning_effort`、`cost_usd` 展示与逐次重试轨迹（`attempts`）抽屉，支持消费统计环比与待核算账单人工核销；供应商页面支持 OAuth 授权、余额台账与订阅权益窗口管理。
  - 暴露 `/actuator/prometheus` 指标端点，并附带限流大盘与额度监控两套 Grafana 看板配置。

## 系统架构与 Spring Modulith 模块划分

```mermaid
flowchart LR
    client["客户端 (/v1/chat/completions · /v1/systemone)"] --> gw["推理编排与 Guava QPS 入口 (inference)"]
    gw --> lua["Redis Lua 并发/TPM/额度原子校验 (ratelimiter)"]
    lua --> mq["RocketMQ LiteTopic 排队与内网回程授权"]
    mq --> route["多源路由/亲和/Failover 与 COLA 协议适配 (supplier)"]
    route --> llm["上游 LLM (Chat / Responses / Codex / System One)"]
    llm --> bill["异步计费与台账落库 (consumption / supplier)"]
    bill --> mqfifo["RocketMQ FIFO (topic_user_quota / topic_supplier_ledger)"]
    mqfifo --> mysql["MySQL 8.0"]
    route -. "OAuth 预刷新" .-> mqdelay["RocketMQ DELAY (topic_credential_refresh)"]
    gw --> prom["Micrometer / Prometheus (reporter)"]
    prom --> graf["Grafana"]
```

项目采用 Spring Modulith 划分 **10 个一级模块**，其中 7 个业务领域模块统一通过 `@NamedInterface("api")` 与 `@NamedInterface("dto")` 对外暴露契约：

| 模块包名 | 模块类型 / 暴露接口 | 职责说明 |
| --- | --- | --- |
| `com.shoebill.common` | `OPEN` | 全局配置绑定与集中校验、统一错误码、AES 加解密/通用工具与全局异常脱敏处理 |
| `com.shoebill.inference` | 内部编排（无对外暴露） | 推理入口（`/v1/chat/completions`、`/v1/systemone`、`/v1/models`）、内网回程授权、多源路由与 Failover |
| `com.shoebill.supplier` | `@NamedInterface("api", "dto")` | 供应商、模型三档定价、订阅账号池、AES-256-GCM 凭证、COLA 协议扩展、余额台账与 OAuth 延时刷新 |
| `com.shoebill.ratelimiter` | `@NamedInterface("api", "dto")`（零业务依赖） | 单机 QPS、Redis Lua 原子限流、RocketMQ LiteTopic 排队、饥饿保护与租约管理 |
| `com.shoebill.resourcegroup` | `@NamedInterface("api", "dto")` | 用户组、成员归属、模型容量百分比分配及组级并发/排队策略 |
| `com.shoebill.identity` | `@NamedInterface("api", "dto")` | 平台用户、网关 API Key 鉴权与管理 |
| `com.shoebill.consumption` | `@NamedInterface("api", "dto")` | 美元固定窗口额度、三档计费结算、待核算核销、请求与尝试明细及消费分析 |
| `com.shoebill.settings` | `@NamedInterface("api", "dto")` | 系统动态运行参数（限流、路由重试/亲和、账号冷却与探活）及集群热更新广播 |
| `com.shoebill.reporter` | `@NamedInterface("api", "dto")` | Micrometer / Prometheus 指标采集与实时大盘快照 |
| `com.shoebill.mockupstream` | `OPEN`（`mock-upstream` Profile） | 独立运行的本地模拟上游与 Mock OAuth 服务 |

## 技术栈

- **后端**
  - Java 21（平台线程，`spring.threads.virtual.enabled=false`）
  - Spring Boot 3.3.13、Spring Modulith 1.2.13（Core + JDBC Event Publication）、Alibaba COLA 5.0.0（`cola-component-extension-starter`）
  - MyBatis 3.0.4（纯 XML）、Redisson 3.34.0
  - RocketMQ Java Client 5.2.2、Guava 33.4.0、JTokkit 1.1.0、Micrometer Prometheus
- **前端**
  - React 18.3、TypeScript 5.7、Vite 6、Tailwind CSS v4
  - Radix UI、Lucide Icons、Playwright 1.66（Mock / Live E2E）
  - 构建产物输出至 `backend/src/main/resources/static/`
- **依赖中间件**
  - MySQL 8.0
  - Redis 7.x
  - RocketMQ 5.5+（Proxy gRPC，需支持 LiteTopic、FIFO 与 DELAY 消息）

## 目录结构

```text
shoebill-gateway/
├── backend/                 # Spring Boot + Spring Modulith 后端工程
│   └── src/main/resources/  # 配置示例、schema.sql、Lua 脚本、MyBatis XML 与前端静态产物
├── web/                     # React + TypeScript + Vite 前端源码与 Playwright E2E（e2e/）
├── ui/                      # UI 设计文档（DESIGN.md）、Tokens 与静态交互原型
└── docs/                    # PRD、技术设计、订阅迭代文档（subscription/）与 Grafana 看板
```

## 快速开始

### 前置环境

请准备 JDK 21、Maven 3.9+、Node.js 20+、MySQL 8.0、Redis 7+ 与 RocketMQ 5.5+。

### 1) 初始化 MySQL

导入 `backend/src/main/resources/db/schema.sql`，脚本会创建 `shoebill_gateway` 数据库及 **18 张表**（含用户、Key、用户组策略、供应商/模型/独立凭证/订阅权益窗口/余额台账、推理请求与尝试明细、消费结算与记录、`EVENT_PUBLICATION` 事件表、系统设置等）。

### 2) 预建 RocketMQ 5.5 资源

请提前在 RocketMQ 中创建以下 Topic 与消费组（均可通过 `application.properties` 配置）：

| 用途 | Topic | 类型 | 生产者组 | 消费组 |
| --- | --- | --- | --- | --- |
| 生产排队 | `topic_ratelimit_wait` | LITE | `pg_ratelimit_wait` | `cg_ratelimiter_ratelimit_wait_enqueue` |
| 用户额度同步 | `topic_user_quota` | FIFO | `pg_user_quota` | `cg_consumption_user_quota_sync` |
| 供应商余额落账 | `topic_supplier_ledger` | FIFO | `pg_supplier_ledger` | `cg_supplier_supplier_ledger_settle` |
| OAuth 凭证预刷新 | `topic_credential_refresh` | DELAY | `pg_credential_refresh` | `cg_supplier_credential_refresh_refresh` |
| 验证排队（可选） | `topic_ratelimit_verify` | LITE | — | `cg_verify_ratelimit_verify_enqueue` |

DELAY Topic 创建示例：

```bash
mqadmin updateTopic -n <namesrv> -c <cluster> -t topic_credential_refresh -a +message.type=DELAY
```

### 3) 配置本地覆盖文件

将 `backend/src/main/resources/application-local.properties.example` 复制为同目录下的 `application-local.properties`，并填写：

- MySQL 与 Redis 连接信息（超时保持 `500`ms、`retry-attempts=0`）
- RocketMQ `endpoints` 及鉴权凭据
- `shoebill.security.internal-token` 与 Base64 编码的 32 字节 AES-256-GCM 密钥 `shoebill.security.credential-encryption-key`（可通过 `openssl rand -base64 32` 生成）
- 按需覆盖 `shoebill.routing.*`、`shoebill.supplier.*`、`shoebill.oauth.*`（本地 OAuth 联调时，可将 `shoebill.oauth.chatgpt.token-url` 指向独立 Mock 上游的 `http://127.0.0.1:18081/_mock/oauth/token`）

该本地配置文件已在 `.git/info/exclude` 中做局部排除，不会提交入库。

### 4) 启动后端

后端默认监听端口 `8080`，启动后直接提供运维控制台页面。

开发模式运行：

```bash
cd backend && mvn spring-boot:run
```

或打包后运行：

```bash
cd backend && mvn package -DskipTests && java -jar target/shoebill-gateway-0.4.0-SNAPSHOT.jar
```

如需独立 Mock 上游，可启动主类 `com.shoebill.mockupstream.MockUpstreamApplication`（强制激活 `mock-upstream` Profile，默认监听端口 `18081`）。

### 5) 前端开发、构建与 E2E

安装依赖：

```bash
cd web && npm install
```

在 `web/` 目录下按需执行：

```bash
npm run dev                  # 以 Mock 模式启动前端开发服务
npm run dev:live             # 联调本地后端
npm run typecheck && npm run build  # 类型检查并构建静态资源到 backend/src/main/resources/static/
npm run test:e2e             # 运行 Playwright Mock 模式 E2E
npm run test:e2e:live        # 运行 Playwright Live 全栈 E2E
```

### 6) 运行核心单测

```bash
cd backend && mvn test
```

包含 Lua 限流脚本单测与 Spring Modulith 模块边界测试（`ModulithArchitectureTest`）。

## 核心接口与监控

| 类型 | 路径 / 说明 |
| --- | --- |
| 推理代理接口 | `POST /v1/chat/completions`（SSE / 非流式）、`POST /v1/systemone`、`GET /v1/models` |
| 管理台 API | `/admin/api/*`（支持可选请求头 `X-Admin-Token`）：大盘 `/dashboard/live`、额度监控 `/dashboard/account-quota`、使用记录与重试轨迹 `/records` · `/records/{requestId}/attempts`、消费分析与待核算核销 `/consumption/*`、用户组与容量 `/groups*` · `/group-models`、供应商/模型/余额台账/订阅权益 `/providers*` · `/models*` · `/suppliers/{id}/balance|ledger` · `/accounts/{id}/status|entitlements`、OAuth 授权与凭证刷新 `/suppliers/{supplierCode}/oauth/authorize|exchange` · `/accounts/{accountCode}/credential/refresh`、用户与 Key `/users*` · `/keys*`、系统设置 `/settings` |
| 内网授权回程 | `POST /internal/ratelimiter/grant`（请求头 `X-Internal-Token`） |
| 健康检查与指标 | `/actuator/health`、`/actuator/prometheus` |

Grafana 看板模板见 [`docs/grafana-shoebill-dashboard.json`](docs/grafana-shoebill-dashboard.json) 与 [`docs/grafana-shoebill-quota-dashboard.json`](docs/grafana-shoebill-quota-dashboard.json)。

## 相关文档与许可证

- 产品需求文档（PRD）：[`docs/MVP-PRD-v0.7.md`](docs/MVP-PRD-v0.7.md)
- 技术设计文档：[`docs/MVP-TechDesign-v0.1.md`](docs/MVP-TechDesign-v0.1.md)
- 订阅改造迭代归档：[`docs/subscription/README.md`](docs/subscription/README.md)（含 `SUB-001` / `SUB-002` 调研与评审记录）
- 核心链路压测与对账报告：[`docs/Test-Report-Core-Chains.md`](docs/Test-Report-Core-Chains.md)
- 本地语料回放指南：[`docs/Codex-Corpus-Simulation-Guide.md`](docs/Codex-Corpus-Simulation-Guide.md)
- UI 设计说明：[`ui/DESIGN.md`](ui/DESIGN.md)
- Grafana 看板：[`docs/grafana-shoebill-dashboard.json`](docs/grafana-shoebill-dashboard.json) · [`docs/grafana-shoebill-quota-dashboard.json`](docs/grafana-shoebill-quota-dashboard.json)
- 开源许可证：[`LICENSE`](LICENSE)（Apache-2.0）
