# Shoebill Gateway

Shoebill Gateway 是一款面向内部与多团队场景的 LLM 网关（MVP），提供限流、排队调度、美元花费计量与内置运维控制台能力。

网关兼容 OpenAI `POST /v1/chat/completions` 接口（流式 SSE 与非流式响应），并支持 TypeSafe Jev `POST /v1/systemone` 非流式决策接口（按供应商 `upstreamProtocol` 双向隔离候选）。

## 核心特性

- **双层限流与公平排队**
  - 单机 Guava QPS 入口限流，结合 Redis 7 Lua 原子完成全局并发与 TPM（GCRA）校验。
  - 基于 RocketMQ 5.5 无实例 ID `LiteTopic`（`q:{groupId}:{modelId}:{userId}`）实现按用户隔离的 FIFO 队列。
  - 支持毫秒级 `ConsumeResultSuspend` 挂起、队头 10s 策略 A 饥饿保护，以及内网 HTTP 回程授权确认（`/internal/ratelimiter/grant`）。
- **用户组容量百分比隔离**
  - 用户组内可挂载多个模型，按各模型总容量的百分比分配额度（同一组内百分比总和 ≤ 100%）。
  - 上游返回 429 时自动降速，并在后续逐步恢复容量。
- **美元花费额度与三档缓存计费**
  - 固定窗口额度支持 `5h` / `1w` / `1m`，默认基准 `$1.00` USD，也可配置为无上限。
  - 模型支持输入、缓存命中输入、输出三档单价，单位均为 `USD / 1M tokens`。
  - 后端全量使用 `BigDecimal` 计算；Redis Lua 使用整数 micro-USD（`1 USD = 1,000,000 micro-USD`）原子扣减。
  - 通过 RocketMQ FIFO Topic（按 `userId` 分区有序）异步回写 MySQL。
  - 零输出取消、超时或被拒绝的请求不计费（`$0.000000`）。
- **Fail-Closed 与统一错误契约**
  - Redis / MySQL 超时时间均为 500ms，且 0 重试。
  - 基础设施故障返回 HTTP `503`（`code: "500001"`），不向外部暴露内部中间件信息。
  - 外部错误响应统一为 `{"error":{"code":"<6位错误码>","message":"..."}}`，不包含 `type` 字段。
- **内置运维台与可观测性**
  - 内嵌 React 18 + Tailwind v4 控制台：实时大盘、11 列使用记录（含 `reasoning_effort` 与 `cost_usd`）、用户组容量、供应商与模型三档定价、用户/Key 与美元额度、系统设置。
  - 暴露 `/actuator/prometheus` 指标端点，并附带 Grafana 面板配置。

## 系统架构与模块划分

```mermaid
flowchart LR
    client["客户端"] --> gw["网关入口 (Guava QPS)"]
    gw --> lua["Redis Lua 原子校验"]
    lua --> mq["RocketMQ LiteTopic 排队与内网回程授权"]
    mq --> llm["上游 LLM 转发"]
    llm --> bill["异步计费持久化"]
    bill --> mysql["MySQL"]
    gw --> prom["Micrometer / Prometheus"]
    prom --> graf["Grafana"]
```

### Spring Modulith 模块

| 模块包名 | 职责说明 |
| --- | --- |
| `com.shoebill.gateway` | API 代理、管理接口、配置快照、MyBatis 持久化 |
| `com.shoebill.ratelimiter` | 无 Spring 强耦合限流内核、Redis Lua、RocketMQ LiteTopic 调度 |
| `com.shoebill.reporter` | Micrometer / Prometheus 指标与大盘实时快照 |
| `com.shoebill.mockupstream` | 独立测试用 Mock 上游模块（`mock-upstream` Profile） |

## 技术栈

- **后端**
  - Java 21（平台线程，`spring.threads.virtual.enabled=false`）
  - Spring Boot 3.3.13、Spring Modulith 1.2.13
  - MyBatis 3.0.4（纯 XML）、Redisson 3.34.0
  - RocketMQ Java Client 5.2.2、Guava 33.4.0、JTokkit 1.1.0
  - Micrometer Prometheus
- **前端**
  - React 18.3、TypeScript 5.7、Vite 6
  - Tailwind CSS v4、Radix UI、Lucide Icons
  - 构建产物输出至 `backend/src/main/resources/static/`
- **依赖中间件**
  - MySQL 8.0
  - Redis 7.x
  - RocketMQ 5.5+（Proxy gRPC，需启用 LiteTopic）

## 目录结构

```text
shoebill-gateway/
├── backend/                 # Spring Boot 后端工程
│   └── src/main/resources/  # 配置示例、schema.sql、MyBatis XML 与前端静态产物
├── web/                     # React + TypeScript + Vite 前端源码与构建配置
├── ui/                      # UI 设计文档与原型说明
└── docs/                    # PRD、技术设计、Grafana 看板等项目文档
```

## 快速开始

### 前置环境

请准备 JDK 21、Maven 3.9+、Node.js 20+、MySQL 8.0、Redis 7+ 与 RocketMQ 5.5+。

### 1) 初始化 MySQL

导入 `backend/src/main/resources/db/schema.sql`，脚本会创建 `shoebill_gateway` 数据库及 9 张表。

### 2) 预建 RocketMQ 5.5 资源

请提前在 RocketMQ 中创建以下 Topic 与消费组：

| 用途 | Topic | 类型 | 消费组 |
| --- | --- | --- | --- |
| 生产排队 | `topic_ratelimit_wait` | LITE | `cg_ratelimiter_ratelimit_wait_enqueue` |
| 生产配额同步 | `topic_user_quota` | FIFO | `cg_gateway_user_quota_sync` |
| 验证排队 | `topic_ratelimit_verify` | LITE | `cg_verify_ratelimit_verify_enqueue` |
| OAuth 凭证刷新 | `topic_credential_refresh` | DELAY | `cg_supplier_credential_refresh_refresh` |

DELAY Topic 创建示例：

```bash
mqadmin updateTopic -n <namesrv> -c <cluster> -t topic_credential_refresh -a +message.type=DELAY
```

### 3) 配置本地覆盖文件

将 `backend/src/main/resources/application-local.properties.example` 复制为同目录下的 `application-local.properties`，并填写 MySQL、Redis、RocketMQ 凭据，以及 Base64 编码的 32 字节凭证加密密钥 `shoebill.security.credential-encryption-key`（可通过 `openssl rand -base64 32` 生成）。

本地 OAuth 联调时，可将 `shoebill.oauth.chatgpt.token-url` 指向 `mockupstream` 的 `http://127.0.0.1:4001/_mock/oauth/token`。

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

如需独立 Mock 上游，可启动主类 `com.shoebill.mockupstream.MockUpstreamApplication`，并激活 `mock-upstream` Profile（默认端口 `18081`）。

### 5) 前端开发与构建

安装依赖：

```bash
cd web && npm install
```

在 `web/` 目录下按需执行：

```bash
npm run dev
```

上述命令以 Mock 模式启动前端；联调本地后端时使用 `npm run dev:live`，构建生产静态资源时使用 `npm run typecheck && npm run build`。

### 6) 运行核心单测

```bash
cd backend && mvn test
```

## 核心接口与监控

| 类型 | 路径 / 说明 |
| --- | --- |
| 代理接口 | `POST /v1/chat/completions`（支持流式 SSE 与非流式） |
| 管理台 API | `/api/admin/*`（支持可选请求头 `X-Admin-Token`） |
| 内网授权回程 | `/internal/ratelimiter/grant` |
| 健康检查 | `/actuator/health` |
| Prometheus 指标 | `/actuator/prometheus` |

Grafana 看板模板见 [`docs/grafana-shoebill-dashboard.json`](docs/grafana-shoebill-dashboard.json)。

## 相关文档与许可证

- 产品需求文档（PRD）：[`docs/MVP-PRD-v0.7.md`](docs/MVP-PRD-v0.7.md)
- 技术设计文档：[`docs/MVP-TechDesign-v0.1.md`](docs/MVP-TechDesign-v0.1.md)
- UI 设计说明：[`ui/DESIGN.md`](ui/DESIGN.md)
- Grafana 看板：[`docs/grafana-shoebill-dashboard.json`](docs/grafana-shoebill-dashboard.json)
- 开源许可证：[`LICENSE`](LICENSE)（Apache-2.0）
