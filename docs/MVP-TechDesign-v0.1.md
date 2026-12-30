# 模型网关 MVP 技术方案设计 v0.4（Java 21 版）

整理时间：2026-12-29（UTC+8）  
对应需求：`docs/MVP-PRD-v0.7.md`（PRD 原文件本轮只读、不修改）  
文档状态：**v0.4 第 1 部分（文档头、选型总览、PRD 对齐、全局错误码、第 0 章、第 1 章）**  
本版主线：JDK 21 LTS + Maven + Spring Boot 3.3.x + Spring Modulith 1.2.x + 原生 MyBatis + Redisson + RocketMQ 5.5 Java SDK；无实例 ID 的 LiteTopic 分布式漏桶矩阵、策略 A 饥饿预留、内网 HTTP 回程确认、Redis RTopic 配置通知、6 位数字错误码与 BigDecimal 精确计算。

> **零基础阅读说明**：每章按「① 业务场景与具体数字例子 → ② Mermaid 图 → ③ 工程契约、字段表与配置」展开。所有对外错误码均为 6 位纯数字字符串；内部英文枚举只用于数据库记账和监控标签。

## 已确认技术选型总览

| 决策维度 | 最终拍板方案 | 关键约束与口径 |
|---|---|---|
| 后端运行时与构建 | JDK 21 LTS + Maven 3.9+；Spring Boot 3.3.13；Spring Modulith 1.2.13 | `spring.threads.virtual.enabled=false`，并禁止业务代码开启虚拟线程执行器，规避 JDK 21 `synchronized` 载体线程固定（pinning）；长连接并发依靠 Servlet Async 与事件驱动客户端 |
| 模块化架构 | 单 Maven 工程，`com.shoebill` 下 4 个模块：`ratelimiter`、`reporter`、`gateway`、`mockupstream` | `ratelimiter`、`reporter` 为 `allowedDependencies = {}` 的叶子模块；`ratelimiter` 严禁依赖 Spring MVC / Servlet；`gateway` 依赖前两者；`ModulithArchitectureTest` 构建期强制校验 |
| Web 接入与第一层限流 | Spring MVC Servlet Async + 最外层 `OncePerRequestFilter`（`HIGHEST_PRECEDENCE`）+ Guava `RateLimiter` | 单机 QPS 先于 API Key 鉴权和 JSON 解析；`tryAcquire()` 非阻塞，超限返回 HTTP 429 / `200001`；热更新调用 `setRate`，对外阈值接口使用 `BigDecimal` |
| 上游模型 HTTP 客户端 | JDK 21 原生 `java.net.http.HttpClient`（`sendAsync` + 按行 `Flow.Subscriber`） | 不设全局短请求超时，按模型 `max_exec_seconds`（默认 600s）控制；多 Key `AtomicInteger` 轮询；强制注入 `stream_options.include_usage=true`；不可取消上游 Detach 续读并受额外 600s 硬上限保护 |
| Token 计量 | 准入预估与无 `usage` 兜底用 `com.knuddels:jtokkit`；最终结算严格以上游权威 `usage` 为准 | 请求体超过 100,000 字符改用 `ceil(utf8Bytes / 3.2)`，除法与余数进位用 `BigDecimal`；未传 `max_tokens` 按模型 `max_output_tokens` 预估；零输出取消免扣用户额度 |
| 持久层与数据源 | MySQL 8.0 + HikariCP + 原生 MyBatis 3.0.4（接口 + XML SQL） | 不引 MyBatis-Plus、不用 JPA；主键与 `*_id` 均 `BIGINT`；0 物理外键、无数据库枚举类型；时间列用秒级 `DATETIME`；HikariCP 获取连接超时 500ms；业务互斥靠 Redisson `RLock` |
| Redis 与 Lua 核心 | Redisson（`timeout=500`、`connectTimeout=500`、`retryAttempts=0`）+ 7 个核心 Lua 脚本 | `EVALSHA` 优先、`NOSCRIPT` 回退 `EVAL`；Fail-Closed：依赖异常直接上抛原始异常，顶层统一映射 503 / `500001` 脱敏响应 |
| 配置与订阅通知 | Redisson `RTopic`（Redis Pub/Sub）+ 30s 全量指纹兜底 | 配置变更走 `shoebill:pubsub:config_reload`；LITE_SELECTIVE 活跃订阅通知走 `shoebill:pubsub:lite_active`；Pub/Sub 不持久化，故每 30s 比对全量配置指纹和活跃订阅指纹兜底 |
| 监控与管理端 | Actuator + Micrometer Prometheus + Grafana 匿名只读 iframe；React + Vite + TypeScript + Tailwind 6 个 Tab | 标签只用 `model`、`group`、`provider`、`instance` 等低基数值，严禁 `user_id`、`api_key_id`、`request_id`；管理接口为同步 `@RestController` + 原生 MyBatis |
| 配置、校验与数值 | 配置仅用 `.properties`；不引 Bean Validation 依赖或约束注解；集中式 Java 校验 | 启动由 `ShoebillPropertiesValidator` 校验；聊天与管理请求分别由 `ChatRequestValidator`、`AdminRequestValidator` 显式校验；比例、容量百分比、速率、降容系数计算统一 `BigDecimal` |

### RocketMQ 全局 Topic 收敛（2 个正式 + 1 个 Day 1 测试）

| 用途与生命周期 | Topic（消息类型） | Tag | 生产者分组 | 消费者分组 | 消费与使用口径 |
|---|---|---|---|---|---|
| 排队排号单（正式） | `topic_ratelimit_wait`（LITE） | `tag_enqueue` | `pg_ratelimit_wait` | `cg_ratelimiter_ratelimit_wait_enqueue` | 消息体携带 `requestId`、`groupId`、`modelId`、`userId`、`ingressUrl` 等票据索引；LiteTopic 为 `q:{groupId}:{modelId}:{userId}`（不含实例 ID）。所有网关实例共用该消费者组与 `LitePushConsumer`，组成分布式漏桶矩阵；单用户暂不可放行时返回 `ConsumeResultSuspend` 只挂起该用户通道 |
| 额度异步回写（正式） | `topic_user_quota`（FIFO 顺序消息） | `tag_sync` | `pg_user_quota` | `cg_gateway_user_quota_sync` | 请求热路径先在 Redis 原子扣减额度，再异步发回写消息，避免争抢 MySQL 同一用户行锁；发送端把 `messageGroup` 设为 `userId` 的十进制字符串，Broker 按 `messageGroup` Hash 分区，消费者按组内顺序读取并幂等合并落库到 MySQL `users` 额度进度 |
| Day 1 能力验证专用（非正式业务） | `topic_ratelimit_verify` | 由验证脚本固定指定 | 测试 Runner 独立配置 | `cg_verify_ratelimit_verify_enqueue` | 仅供独立 profile 启动的 `VerifyLiteTopicRunner` 验证 LITE 订阅、`tag` 过滤、`ConsumeResultSuspend` 与无实例 ID 路由；正常网关进程不创建它的消费者 Bean，不向正式流量开放 |

正式业务 Topic 有且只有 `topic_ratelimit_wait`、`topic_user_quota` 两个；原配置广播与 LITE_SELECTIVE 活跃通知不再占用 RocketMQ Topic，改由 `shoebill:pubsub:config_reload`、`shoebill:pubsub:lite_active` 两个 Redis 频道承载，并配 30s 定时全量指纹核对（频道字段不丢消息地补状态，Pub/Sub 只负责低延迟触发）。RocketMQ 消息投递失败属于依赖故障：入队消息发送失败必须先执行 `cancel_ticket.lua` 回滚票据，再原样上抛客户端异常交由顶层映射为 `500001`；额度回写发送失败记录告警并进入定时对账重发，不回滚已完成的用户响应。

## 与 PRD v0.7 的对齐与微调清单（评审通过后同步回 PRD）

本轮不改动 PRD 文件，待评审通过后回填其第 1、3、3A、4、5B 节：

1. **单机 QPS 提到第 1 顺位**：PRD 3A 原顺序「先 Key 后服务限流」改为「最外层 Guava QPS → Key 鉴权」。伪造 Key 洪峰在 SHA-256 和大 JSON 解析前被内存令牌拦截，且 Redis/MySQL 故障时仍保护本机 CPU；PRD 流程图前两步需对调。
2. **排队升级为无实例 ID 的 LiteTopic + SUSPEND + 策略 A + 内网 HTTP 回程**：LiteTopic 为 `q:{groupId}:{modelId}:{userId}`，所有实例共享 `cg_ratelimiter_ratelimit_wait_enqueue`，同一用户 FIFO、不同用户隔离。排队满 10s（`starvation_protect_seconds`）且因组容量受阻的队头可原子获取 3s `shoebill:reserve:g:{g}:m:{m}` 预留锁，其他消费者见锁挂起让路；单用户自身并发满只 `SUSPEND` 该通道 300ms，绝不触发组级预留锁。消费者 B 抢到名额后带 `X-Internal-Token` 调接入实例 A 的 `POST http://{ingress_url}/internal/ratelimiter/grant`（300ms 超时）；A 返回 200 后把 15s 交接短租约升为 90s 正式租约并直接推流，A 返回 410 或不可达时 B 全额回滚并发与预占 TPM。Token 流始终内存直推，0 MQ 绕路。
3. **排队超时分流式与非流式，错误码统一为字符串数字**：流式 `stream=true` 入队即发 HTTP 200、`Content-Type: text/event-stream` 与首行注释，每 5s 发 `: keepalive\n\n`，约 5s 内借写异常感知断连并取消票据；排队超时推 6 位码 SSE 错误帧后关流。非流式 `stream=false` 排队期不发字节，超时返回 HTTP 429 与 `"code":"200004"`。已发 200 头后发生依赖异常只能走流内 `500001` 帧，不能改 HTTP 状态码。
4. **Topic 与错误码协议收敛**：消息队列只保留 2 个正式 Topic 与 1 个 Day 1 测试 Topic，配置/活跃订阅通知迁移到 Redis `RTopic`；PRD 中所有对外英文错误码替换为本方案《全局 6 位数字错误码字典表》的字符串数字，英文枚举只保留在数据库与指标标签中。

---

## 全局 6 位数字错误码字典表

对外响应的唯一错误码字段是 `error.code`（JSON 字符串，固定 6 位数字，如 `"200003"`），统一错误结构为 `{"error":{"code":"<6位数字>","message":"<说明>"}}`，**不包含 `type` 字段**（仅 `100005` 额外附带 `remaining_quota_usd` 与 `reset_time`）。下表「内部场景标识」仅用于代码分支、日志和英文枚举对照，**严禁写入 `error.code`**；管理端未授权的内部场景名对应的对外 `error.code` 固定为 `"100002"`。

| `error.code` | HTTP 状态（未发流式 200 头时） | 内部场景标识 / 业务含义 | 触发条件与附加约定 |
|---|---|---|---|
| `100001` | 401 | `invalid_key` | 网关 API Key 缺失、不存在或已停用 |
| `100002` | 401 | `admin_unauthorized` | 管理端令牌缺失或错误，返回 HTTP 401 |
| `100003` | 404 | `model_not_found` | 请求的模型编码不存在或未启用 |
| `100004` | 403 | `model_forbidden` | API Key 所属用户组未挂载该模型 |
| `100005` | 403 | `insufficient_quota` | 周期美元花费额度不足；`error` 对象额外附 `remaining_quota_usd`（当前剩余美元金额，精确到 6 位小数）与 `reset_time`（窗口重置时间，格式 `yyyy-MM-dd HH:mm:ss`） |
| `100006` | 400 | 请求体非法 | JSON 语法错误、缺少 `model`/`messages`、字段类型或取值非法，由 `ChatRequestValidator` 拒绝 |
| `200001` | 429 | `service_rate_limit` | 第一层单机 Guava QPS 超限，未访问 Redis |
| `200002` | 429 | `single_request_over_tpm` | 单次预估 Token 超过组整分钟 TPM，排队也不可能放行，直接拒绝 |
| `200003` | 429 | `queue_full` | 用户排队数达到上限或组排队容量已满 |
| `200004` | 429（流式发流内帧） | `queue_timeout` | 排队等待超过 `max_wait_seconds`；非流式 HTTP 429，流式载荷见下方固定帧 |
| `300001` | 429 / 流内错误帧 | `upstream_rate_limit` | 上游返回 429：透传上游语义给调用方、不换 Key 重试，并调用 `reportUpstream429` 降容 |
| `300002` | 502 / 流内错误帧 | `upstream_error` | 上游 5xx、连接失败或 SSE 异常中断；不换 Key 重试，流未发头返回 502，已发头发错误帧 |
| `300003` | 504 / 流内错误帧 | `exec_timeout` | 上游执行超过 `max_exec_seconds`；不可取消上游后台 Detach 继续结算 |
| `400001` | 400 | 管理端参数校验失败 | 名称、ID、额度、端口、枚举值等未通过 `AdminRequestValidator` |
| `400002` | 400 | 容量百分比总和超 100% | 同一模型各组容量百分比之和（含本次修改）用 `BigDecimal` 累加后大于 100 |
| `400003` | 409 | 重复名称 / 重复挂载 | 组名、模型编码、提供方名称重复，或重复给同一组挂载同一模型 |
| `400004` | 404 | 管理端资源不存在 | 修改、删除或查询的组/用户/Key/模型/提供方 ID 不存在 |
| `400005` | 400 | 删除保护 | 仍有用户挂载、有效 Key 或非零容量的资源禁止直接删除 |
| `400006` | 409 | `RLock` 锁竞争繁忙 | 管理写操作获取分布式锁未在短等待窗口内成功，提示稍后重试，不进入数据库长事务等待 |
| `500001` | 503 / 流内错误帧 | `dependency_unavailable` | Redis、MySQL、RocketMQ 原始依赖异常或超时；对外只发固定脱敏 JSON（见下） |
| `500002` | 500 / 流内错误帧 | 未知内部异常 | 未被识别的非预期程序异常，对外消息固定 `Internal server error.`，详情只写内部日志 |

- **排队超时固定协议**：流式已发 HTTP 200 后精确发送 `data: {"error":{"code":"200004","message":"Queue wait timeout exceeded."}}\n\n` 再关闭流；非流式返回 HTTP 429，Body 为同结构 JSON（不带 `data: ` 前缀与尾部空行）。
- **`100005` 载荷示例**：`{"error":{"code":"100005","message":"User spending quota exceeded.","remaining_quota_usd":0,"reset_time":"2026-12-29 15:00:00"}}`。
- **`500001` 固定脱敏载荷**（任何组件名、地址、SQL、堆栈都不得拼入）：`{"error":{"code":"500001","message":"Service temporarily unavailable, please try again later."}}`。非流式以 HTTP 503 返回该 JSON；流式已发 200 头时以 `data: ` 加该 JSON 再加 `\n\n` 发送后关流。
- **内部英文枚举保持不变**：MySQL `usage_records` 的 `disposition`、`reject_reason`、`trigger_condition` 以及 Prometheus 标签仍使用英文枚举，例如 `queue_timeout`、`dependency_unavailable`、`service_rate_limit`、`queue_full`。例如一次排队超时落库 `reject_reason='queue_timeout'`，但客户端收到的 `error.code` 一定是 `"200004"`。
- **异常处理边界**：`ratelimiter`、`gateway` 内部各层保留并直接抛出原始异常类型，如 `RedissonException`、`DataAccessException`、`SQLException`、RocketMQ `ClientException`、JDK 超时异常，不包自定义依赖异常。仅最上层 `@RestControllerAdvice` 与 SSE 异步顶层收敛器捕获它们：识别为基础设施异常/超时时映射 `500001`；已识别业务结果按字典映射；其余未知异常映射 `500002`。两个收敛点都用 `AtomicBoolean` 保证只结算、只发一次终态。

---

## 0. 业务背景与工程全景导读（零基础五分钟看懂我们要干什么）

### ① 业务场景与具体数字例子：普通 Web CRUD 网关 vs 大模型流式网关

假设 3 个团队共用 `gpt-x`：A 组（客服质检）一次塞 80,000 token 长文、输出也长；B 组（代码助手）每人同时开十几个短补全；C 组（文案）平时量少，但希望关键时刻不被 A 组挤死。管理员给 `gpt-x` 配总并发 **20**、总 RPM **120**、总 TPM **100,000**，A 组分 **70%**、B 组分 **30%**。于是 A 组独占并发 `ceil(20 × 0.70) = 14`、RPM `84`、TPM `70,000`；B 组独占并发 **6**、RPM **36**、TPM **30,000**，剩余 0% 留作未分配缓冲，组间容量硬隔离、互不借用（所有百分比和 `ceil` 运算均由 `BigDecimal` 完成）。

普通后台网关只要「验 Key → 看每秒请求数 → 转发 JSON → 返回结果」。大模型网关多做的是一门**「配额期货 + 长连接调度」**生意：

| 对比维度 | 普通 Web CRUD 网关 | 大模型流式网关 | 不处理好会发生什么具体事故 |
|---|---|---|---|
| 连接形态 | 几 KB JSON，通常 5~50ms 结束 | SSE 长连接逐段吐字，单次可持续几秒到 10 分钟 | 默认 60s/300s 客户端超时掐断慢思考；同步阻塞写法耗尽 Tomcat 200 个工作线程 |
| 成本可知性 | 执行前大致知道 SQL 代价 | 执行前不知道输出多少 token，只能按上限预占 | 预占 5,000、实际总用量 1,420，若不退回 3,580 预占，后续请求被虚假占满 |
| 上游约束 | 主要卡每秒请求数 | 同时卡**并发数 + RPM + TPM** 三道闸 | 一秒涌入 100 个 50ms 短请求，瞬时并发不高，一分钟照样打爆 RPM 120 |
| 共享与公平 | 按 IP 或路径各自计数 | 组间百分比硬隔离；组内防单用户霸占，也防小请求插队饿死大队头 | 大队头要 50,000 TPM 而桶里只有 30,000，后续 500 token 小请求不断吃掉回填零头，大队头等 60s 超时 |

三个数字口径不要混淆：**额度不足是「本周期预算花完了」（HTTP 403 / `100005`）**，**限流是「现在太挤」（HTTP 429 / `200001`~`200003` 或排队）**，**依赖故障是「内部服务暂不可用」（HTTP 503 / `500001` 或流内脱敏帧）**。

### ② 端到端请求生命周期全景流程图

```mermaid
flowchart TD
  S1["1. 最外层 Filter：ServiceQpsGuard 用 BigDecimal 配置更新 Guava 单机 QPS"] -->|"QPS 通过"| S2["2. SHA-256 查内存 ConfigSnapshot 校验 API Key"]
  S1 -->|"超限：HTTP 429 / 200001"| R1["直接拒绝并累计内存指标，不访问 Redis"]
  S2 -->|"Key 有效"| S3["3~4. 校验模型存在性与用户组挂载关系"]
  S2 -->|"失败：401 / 100001"| R2["终止请求，内部 reject_reason 用英文枚举"]
  S3 -->|"有权限"| S4["5. jtokkit 预估输入加 max_tokens 上限，Redis 只读预检用户额度"]
  S3 -->|"模型 404 / 100003 或未挂载 403 / 100004"| R3["按具体业务码终止请求"]
  S4 -->|"额度足够"| S5{"6. Redisson EVALSHA 执行 acquire_or_enqueue.lua"}
  S4 -->|"额度不足：403 / 100005"| R4["附 remaining_quota_usd 与 reset_time"]
  S5 -->|"DIRECT_GRANTED：写 90s 租约、推进 GCRA、预占 TPM"| P1["接入实例本机直接调用 UpstreamChatClient"]
  S5 -->|"ENQUEUED：写票据 Hash 与公共排队计数"| Q1["投 topic_ratelimit_wait（tag_enqueue）<br/>liteTopic=q:groupId:modelId:userId"]
  S5 -->|"Redisson 异常或超时原样上抛"| F1["顶层收敛为 503 / 500001 脱敏响应"]
  Q1 -->|"投递成功，释放 Tomcat 工作线程，异步挂起 SseEmitter 或 DeferredResult"| Q2["共享消费组 LitePushConsumer 拉取队头并调 grant_queued.lua<br/>容量不足返回 ConsumeResultSuspend，只挂起该用户通道"]
  Q1 -->|"投递异常：先 cancel_ticket 回滚，再原样上抛"| F2["顶层收敛为 503 / 500001"]
  Q2 -->|"获得名额（携带 ingress_url），消费者先写 15s 交接短租约"| Q3["消费者实例 B 调接入实例 A 的 POST /internal/ratelimiter/grant<br/>超时 300ms，带 X-Internal-Token"]
  Q2 -->|"等待超过 max_wait_seconds"| QT{"是否 stream=true？"}
  Q3 -->|"A 返回 200：本地票据 QUEUED→RUNNING，租约扩为 90s"| P2["A 本机 UpstreamChatClient 执行并直接推流"]
  Q3 -->|"A 返回 410 或连接失败/超时"| RB["B 执行 release_and_settle 传 actualTokens=0<br/>全额退并发与预占 TPM，返回消费 SUCCESS"]
  P1 --> S7["上游交互收敛：正常拿权威 usage 后多退少补 TPM<br/>额度异步回写发 topic_user_quota（tag_sync，messageGroup=userId）"]
  P2 --> S7
  S7 -->|"正常完成"| OK["释放并发租约，finalizeOnce 写指标与 usage_records"]
  S7 -->|"上游 429：300001 或流内帧，BigDecimal factor 乘 0.80"| U1["透传不重试并触发降容，进入 finalizeOnce"]
  S7 -->|"上游 5xx：300002；执行超时：300003"| U2["不换 Key 重试；不可取消上游 Detach 最多续 600s，进入 finalizeOnce"]
  QT -->|"true：每 5s 已发 keepalive，连接仍活"| QT1["发送 200004 固定 SSE 错误帧并关流"]
  QT -->|"false：未发任何响应字节"| QT2["DeferredResult 返回 HTTP 429 / 200004"]
  QT -->|"等待中客户端主动断连"| CC["cancel_ticket 取消票据，内部 disposition=caller_cancelled，免扣额度"]
```

### ③ 核心业务/技术术语白话对照表

| 术语 | 一句话白话 | 具体数字例子 |
|---|---|---|
| SSE | 服务端保持 HTTP 连接不断，一段段推 `data: ...`；以 `:` 开头的是注释心跳，标准客户端会忽略 | 第 200ms 推内容帧，结束推 `data: [DONE]`；排队时每 5s 推 `: keepalive\n\n` |
| Token | 模型计算与计费的最小文本碎片，不等于字数 | 「你好世界」约 4~8 token；输入 1,000 + 输出 420 = 1,420 token |
| Token 预占与多退少补 | 开跑前按「输入 + 输出上限」冻结 TPM 额度，结束后按上游真实账单退还多冻部分 | 预占 5,000，`usage.total_tokens=1,420`，退回 `5,000 - 1,420 = 3,580`（用 `BigDecimal` 核算边界值） |
| 上游权威 `usage` | 上游响应 JSON 或流式尾包报告的 token 数，是最终扣费和 TPM 结算唯一准绳 | `prompt_tokens=1000`、`completion_tokens=420`、`total_tokens=1420` 到达后按 1,420 结算 |
| 额度与限流 | 额度管「一周期总量」，超限 403；限流管「当前速度和并发」，超限排队或 429 | 用户额度还剩 980,000，但组并发 14 已满：额度检查通过，进入排队而非报额度不足 |
| GCRA 平滑放行（RPM） | 只维护理论最早放行时间 `tat_us`（微秒），相邻放行间隔 `60,000,000 / RPM`；拒绝不推进 `tat_us` | RPM=120 间隔 500,000 微秒（500ms）：0ms 放行后 `tat_us` 推到 500ms，10ms 再来拒绝且 `tat_us` 不变 |
| 连续令牌桶（TPM） | Token 按 `TPM / 60000` 每毫秒匀速回填，随用随取，不做整分钟清零脉冲 | TPM=60,000 每毫秒涨 1 token；桶里 30,000、需要 50,000，约等 20s 才能攒够 |
| 并发租约与心跳 | 用 Redis ZSET（score 为过期毫秒时间戳）登记在跑请求；正常主动删，宕机靠过期自动清 | 正式租约 90s，`LeaseHeartbeat` 每 30s 批量 `ZADD XX` 刷成 `now+90s`，宕机最多 90s 自动回收 |
| 15s 交接短租约 | 消费者抢到名额到接入实例确认接手之间的防泄漏保险 | B 抢到名额写 15s 租约；A 确认后扩到 90s；若 A 已死，15s 内名额自动释放 |
| 百炼式分布式漏桶矩阵 | 所有实例共享消费组消费按用户拆分的 LiteTopic；某用户暂不可放行只挂起该用户通道 | 用户 A 通道 `SUSPEND` 250ms，消费者立刻处理用户 B 的通道，A 的第 2 条仍在通道内 FIFO 等待 |
| `ConsumeResultSuspend` | RocketMQ 5.5 LitePushConsumer 的非阻塞挂起结果，不算消费失败、不进重试死信 | 组容量不够返回挂起 250ms，到期由客户端重新拉取该 LiteTopic 队头 |
| 策略 A 严格独占饥饿保护 | 排队超阈值且因组容量出不去时原子拿短预留锁，其他通道暂时让路 | 大队头已等 10.2s，拿 3s `shoebill:reserve` 锁；别人看到锁挂起 200ms，直到大队头放行或锁过期 |
| 无实例 ID 的 LiteTopic 与回程 | 排号通道只认「组+模型+用户」，谁抢到名额再通过内网 HTTP 把名额交还给持有 Socket 的机器 | 张三连在 A（`10.0.0.11:8080`），通道 `q:2:10:501` 被 B 消费；B 抢到后 POST A 的 `/internal/ratelimiter/grant` |
| 后台续读（Detach） | 上游不支持取消时，调用方超时离开后，网关仍悄悄读完只为算清 token 与归还名额 | 第 30s 判定业务超时，`supports_cancel=false` 时后台继续读到第 95s 拿完整 `usage`，额外硬上限 600s |
| Fail-Closed 与 500ms | Redis/MySQL/RocketMQ 异常或超时宁可拒绝也不盲放，对外只给 503 通用文案 | Redisson 命令与建连 500ms、0 重试，HikariCP 取连接 500ms；超预算原样上抛，顶层统一回 `500001` |
| BigDecimal 数值域 | 小数比例不经过二进制 `double`，避免 `0.8` 乘算出现精度毛刺 | `factor` 从 `1.00` 降容乘 `0.80` 得 `0.80`，再降得 `0.64`，最低不低于 `0.50` |
| JDK 21 Pinning | 虚拟线程进入 `synchronized` 会钉住平台载体线程，密集钉住会拖垮调度 | 全进程 `spring.threads.virtual.enabled=false`，使用平台线程池 + Servlet Async |
| 高基数标签 | Prometheus 标签取值无限膨胀会撑爆时序库 | `model` 20 个值是低基数；`request_id` 一小时上百万个值，严禁做标签 |

---

## 1. 总体架构与 Spring Modulith 代码解耦

### ① 业务场景与具体数字例子：2,000 QPS 突发流量下各模块怎么配合

压测在 1 秒打入 **2,000 个请求**，本实例 `service_qps_limit = 500`（以 `BigDecimal` 传给 `ServiceQpsGuard.updateQps(BigDecimal)`）：

1. 最外层 Filter 内 Guava 放行约 500 个，剩余约 1,500 个在 Key 哈希与 JSON 解析前直接拿到 HTTP 429 / `200001`，只在 JVM 内累加 Micrometer Counter。`ServiceQpsGuard` 对外只暴露 `BigDecimal` 阈值与计算结果，仅在调用 Guava `setRate(...)` 的最内层边界执行一次 `doubleValue()`。
2. 通过的 500 个进入 Spring MVC：鉴权、查组权限、额度预检。假设 30 个需排队，它们写入 Redis 票据并成功投递 `topic_ratelimit_wait` 后，Tomcat 工作线程在约 1ms 内返回 `SseEmitter(0L)` 或 `DeferredResult`；这 30 条连接处于 Servlet Async 挂起态，不占 Tomcat 工作线程。
3. 直连和后续排队放行的请求都由 JDK `HttpClient.sendAsync` 发往上游；Tomcat 工作线程不陪跑 30 秒，上游每吐一行 SSE 由事件回调交给按请求串行的写出器推给客户端。
4. 请求结束只调用纯 Java 接口 `ShoebillReporter` 累加 Counter/Timer，业务线程不 `await` 网络、不手拼 Prometheus 文本；每 2s 的后台任务读取 Redis 并发 ZSET 与 `BigDecimal` 降容系数刷新 Gauge 内存快照。管理后台走同步 Controller，先经 `AdminRequestValidator`，再在 `GroupAdminService` 中用 Redisson `RLock` 串行化校验和 MyBatis 写入。

### ② Mermaid 总体架构图与监控链路图

下图不使用嵌套子图，所有连线只连接具体实体节点且单向向前，避免跨子图回头和双向交叉箭头：

```mermaid
flowchart TB
  C["调用方 OpenAI SDK / 压测脚本"] --> F1["gateway.web：ServiceQpsFilter<br/>组合纯 Java ServiceQpsGuard（BigDecimal QPS）"]
  F1 -->|"单机 QPS 通过"| AUTH["gateway：Key SHA-256 / 组权限 / 额度预检<br/>内存 ConfigSnapshot"]
  F1 -->|"超限：429 / 200001"| REP1["reporter.ShoebillReporter：QPS 拒绝计数"]
  AUTH -->|"准入命令（纯 Java DTO）"| RLF["ratelimiter 根包公开接口 RateLimiterFacade"]
  AUTH --> DBM["gateway.mapper：原生 MyBatis Mapper + XML"]
  DBM --> MYSQL[("MySQL 8.0：9 张表")]
  RLF --> REDIS[("Redis：Lua / 租约 ZSET / GCRA / TPM / RLock")]
  RLF -->|"直连名额 DIRECT_GRANTED"| RUN["gateway.proxy：UpstreamChatClient<br/>JDK HttpClient sendAsync + 按行回调 + Detach"]
  RLF -->|"排队票据写入成功"| MQW["RocketMQ topic_ratelimit_wait（LITE，tag_enqueue）<br/>pg_ratelimit_wait → cg_ratelimiter_ratelimit_wait_enqueue"]
  MQW --> LQ["ratelimiter.mq：共享 LitePushConsumer<br/>SUSPEND 用户通道 + 策略 A 预留锁"]
  LQ -->|"抢到名额：POST 300ms + X-Internal-Token"| CB["gateway.web：InternalGrantController<br/>/internal/ratelimiter/grant"]
  CB -->|"A 本地 CAS QUEUED→RUNNING，15s 短租约扩 90s"| RUN
  RUN --> UP["上游模型 / MockUpstreamApplication（18081）"]
  RUN -->|"额度变动异步回写：FIFO，messageGroup=userId"| MQQ["RocketMQ topic_user_quota（tag_sync）<br/>pg_user_quota → cg_gateway_user_quota_sync"]
  MQQ --> QC["gateway.quota：顺序消费合并"] --> UDB["更新 MySQL users 表额度进度"]
  MADM["gateway.admin：AdminController 同步接口"] --> VAL["AdminRequestValidator"] --> GS["GroupAdminService + RLock"] --> ADB["MyBatis 写配置表"]
  ADB --> PUB1["Redisson RTopic：shoebill:pubsub:config_reload"]
  PUB1 --> SNAP["本机 ConfigSnapshot 刷新 + 30s 指纹兜底<br/>以 BigDecimal 热更新 ServiceQpsGuard"]
  RUN --> REP["reporter.ShoebillReporter：Counter / Timer"]
```

> **第一层 Filter 包归属**：`OncePerRequestFilter` 是 Web 细节，放在 `com.shoebill.gateway.web.ServiceQpsFilter`；它组合的 `ServiceQpsGuard` 放在 `com.shoebill.ratelimiter`，内部只包装 Guava，不 import `jakarta.servlet` 或 `org.springframework.web`。`ratelimiter` 也不依赖 `reporter`，需要上报排队事件时由 `gateway` 在装配处注入函数式回调桥接到 `ShoebillReporter`。

**Micrometer 指标上报与 Prometheus 拉取链路**（业务方法只做进程内内存计数，绝不等待网络）：

```mermaid
flowchart LR
  EV["Filter / 鉴权 / 入队 / 排队终态 / 上游终态事件"] --> R["ShoebillReporter 接口"]
  R --> C1["Micrometer Counter：shoebill_requests_total 等"]
  R --> C2["Micrometer Timer：shoebill_exec_duration_seconds 等"]
  T["每 2s CapacitySyncTask 读 Redis ZCARD 与 BigDecimal factor"] --> S["AtomicReference 内存容量快照"]
  S --> G["Micrometer Gauge 回调只读内存快照"]
  C1 --> P["Prometheus 容器每 5s 拉取 /actuator/prometheus"]
  C2 --> P
  G --> P
  P --> GF["Grafana 匿名 Viewer 用 PromQL 与 iframe 展示"]
```

| 业务位置 | 触发事件 | `ShoebillReporter` 调用 | Prometheus 指标 / 英文标签（非对外错误码） | `outcome_class` |
|---|---|---|---|---|
| `ServiceQpsFilter` | 单机 Guava QPS 超限 | `recordServiceQpsRejected()` | `shoebill_service_qps_rejected_total` +1，同时原子累加通用请求计数，`reject_reason="service_rate_limit"` | `failed` |
| Key / 权限 / 额度校验 | 401、404、未挂载 403、额度不足 403 | `recordRequest(event)` | `invalid_key` / `model_not_found` / `model_forbidden` / `insufficient_quota` | `excluded` |
| 准入判定 | 单次预估超组 TPM 或队列已满 | `recordRequest(event)` | `single_request_over_tpm` 或 `queue_full`（分别对应 `200002`、`200003`） | `failed` |
| 排队投递成功 | Redis 入队且 `topic_ratelimit_wait` 投递成功 | `recordQueueEnqueued(...)` | `shoebill_queue_enqueued_total{model,group,trigger_condition}` +1，不计终态 | 不适用 |
| 排队收敛 | 排队后放行或排队超时 | `recordRequest(event)`（带 `queueWaitMs`） | 写排队等待 Histogram；超时标签 `reject_reason="queue_timeout"` | 放行看上游终态；超时 `failed` |
| `UpstreamChatClient` | 正常完成、上游 429、上游 5xx/超时 | `recordRequest(event)`；上游 429 另调 `recordUpstream429(...)` | `outcome_class` 为 `upstream_ok` 或 `failed`，`reject_reason` 用 `upstream_rate_limit`/`upstream_error` 等英文枚举 | `upstream_ok` / `failed` |
| 取消与依赖故障收敛 | 客户端主动取消；原始依赖异常被顶层捕获 | `recordRequest(event)` | 取消 `disposition="caller_cancelled"`；依赖故障 `reject_reason="dependency_unavailable"` | `excluded` / `failed` |
| 每 2s 容量任务 | 读 ZSET `ZCARD` 与 BigDecimal 降容系数 | `refreshCapacityGauges(rows)` | 模型/组配置、可用、活跃并发与实例排队 Gauge | 不适用 |

> **防重复计数约定**：指标终态与 `usage_records` 落库统一收敛到 `finalizeOnce`（`AtomicBoolean.compareAndSet(false, true)`）。`recordServiceQpsRejected()` 内部一次完成 QPS 专用 Counter 与通用请求 Counter 两次内存自增，Filter 不再重复调用 `recordRequest`。

### ③ 工程契约：Maven 依赖表、Modulith、接口 DTO、集中校验与 `.properties` 配置

#### 1. Maven 坐标与构建约束（用表格替代大段 XML）

`backend/pom.xml` 继承父坐标 `org.springframework.boot:spring-boot-starter-parent:3.3.13`，项目坐标 `com.shoebill:shoebill-gateway:0.4.0-SNAPSHOT`。属性固定 `java.version=21`、`maven.compiler.release=21`、`project.build.sourceEncoding=UTF-8`，并以 `dependencyManagement` 的 `import` 方式引入 `org.springframework.modulith:spring-modulith-bom:1.2.13`（`type=pom`）。内网仓库若锁定同线其他补丁版，只改 Boot/Modulith 版本属性。

| groupId | artifactId | 版本 / 管理方式 | scope 与说明 | 用途 |
|---|---|---|---|---|
| org.springframework.boot | spring-boot-starter-web | Boot Parent 管理 | compile | Tomcat 平台线程、Servlet Async、`@RestControllerAdvice`、Jackson |
| org.springframework.boot | spring-boot-starter-actuator | Boot Parent 管理 | compile | 健康检查与 `/actuator/prometheus` 端点 |
| io.micrometer | micrometer-registry-prometheus | Boot Parent 管理 | compile | Micrometer Counter / Timer / Gauge 对接 Prometheus |
| org.springframework.modulith | spring-modulith-starter-core | Modulith BOM 1.2.13 | compile | `@ApplicationModule`、`@NamedInterface` 与模块运行时边界 |
| org.mybatis.spring.boot | mybatis-spring-boot-starter | `3.0.4` | compile | 原生 MyBatis 接口与 XML SQL，不用 MyBatis-Plus / JPA |
| com.mysql | mysql-connector-j | Boot Parent 管理 | runtime | MySQL 8.0 JDBC 驱动 |
| org.redisson | redisson-spring-boot-starter | `3.34.0` | compile | RedissonClient、`RLock`、`RScript`、`RTopic`（显式 `RedissonConfig` 构造 Config，避免自动配置歧义） |
| com.google.guava | guava | `33.4.0-jre` | compile | 第一层内存 `RateLimiter`（仅最内层 `setRate` 边界转 `double`） |
| com.knuddels | jtokkit | `1.1.0` | compile | 精确输入 Token 估算 |
| org.apache.rocketmq | rocketmq-client-java | `5.2.2` | compile | 官方 5.x Producer、`LitePushConsumer`、`PushConsumer`（Maven Central 对应 RocketMQ 5.5+ 服务端 Latest 客户端）；**排除** `org.slf4j:slf4j-simple` 与 `ch.qos.logback:logback-classic`，避免多日志绑定冲突 |
| com.fasterxml.jackson.core | jackson-databind | Boot Parent 管理 | compile | JSON 序列化（`long` 计数与 `BigDecimal` 明确格式，错误码用 String） |
| com.fasterxml.jackson.datatype | jackson-datatype-jsr310 | Boot Parent 管理 | compile | `java.time` 类型支持 |
| org.springframework.boot | spring-boot-configuration-processor | Boot Parent 管理 | optional | 为 `.properties` 配置项生成元数据提示 |
| org.springframework.boot | spring-boot-starter-test | Boot Parent 管理 | test | JUnit 5、Mockito、Spring 测试支持（传递测试依赖仅测试期使用） |
| org.springframework.modulith | spring-modulith-starter-test | Modulith BOM 1.2.13 | test | Modulith 模块边界测试支持 |

构建插件只用两个：`maven-compiler-plugin` 配 `release=21`、`parameters=true`；`spring-boot-maven-plugin` 打单一可执行 jar。显式声明**不添加任何 Bean Validation 依赖**，校验完全由本方案 3 个 Java 校验器完成，因此不存在注解处理器校验绕过问题。

#### 2. 目录结构、Modulith 边界与集中式校验

```text
shoebill-gateway/
├── backend/
│   ├── pom.xml
│   └── src/
│       ├── main/
│       │   ├── java/com/shoebill/
│       │   │   ├── ShoebillApplication.java     # 启动前 System.setProperty("spring.threads.virtual.enabled", "false")
│       │   │   ├── ratelimiter/                 # 叶子模块：package-info 声明 allowedDependencies = {}
│       │   │   │   ├── package-info.java
│       │   │   │   ├── RateLimiterFacade.java   # 根包公开接口（跨模块唯一入口）
│       │   │   │   ├── ServiceQpsGuard.java     # BigDecimal 对外 QPS 阈值，最内层 setRate 转 double
│       │   │   │   ├── RateLimiterFacadeImpl.java # 包私有实现，原样上抛 Redisson/MQ 异常
│       │   │   │   ├── internal/                # 模块内部 DTO/实现，其他模块禁止 import
│       │   │   │   ├── lua/                     # 7 个 Lua 脚本的 EVALSHA + NOSCRIPT 回退执行器
│       │   │   │   ├── mq/                      # topic_ratelimit_wait 生产者与 LitePushConsumer 管理
│       │   │   │   └── LeaseHeartbeat.java      # 30s 批量续 90s 租约 + Detach 租约保活
│       │   │   ├── reporter/                    # 叶子模块：package-info 声明 allowedDependencies = {}
│       │   │   │   ├── package-info.java
│       │   │   │   ├── ShoebillReporter.java    # 根包公开接口与 DTO 引用
│       │   │   │   ├── ShoebillReporterImpl.java # 内部实现 Micrometer 计数
│       │   │   │   └── CapacitySyncTask.java    # 每 2s 读 Redis 刷新内存快照
│       │   │   ├── gateway/                     # package-info：allowedDependencies = {"ratelimiter", "reporter"}
│       │   │   │   ├── package-info.java
│       │   │   │   ├── config/                  # ShoebillProperties、ShoebillPropertiesValidator、RedissonConfig
│       │   │   │   ├── web/                     # ServiceQpsFilter、ChatController、InternalGrantController、GlobalExceptionAdvice
│       │   │   │   ├── auth/                    # Key SHA-256、AdminToken 拦截器、ConfigSnapshot + 30s 指纹任务
│       │   │   │   ├── quota/                   # 额度预检、topic_user_quota（tag_sync）组装、顺序消费落库
│       │   │   │   ├── admin/                   # AdminRequestValidator、AdminController、GroupAdminService（RLock）
│       │   │   │   ├── proxy/                   # ChatRequestValidator、UpstreamChatClient、TokenEstimator、PendingRequestRegistry
│       │   │   │   ├── record/                  # UsageRecordWriter（SmartLifecycle 批量写 usage_records）
│       │   │   │   └── mapper/                  # 原生 MyBatis Mapper 接口
│       │   │   └── mockupstream/                # 独立启动类，Type.OPEN，allowedDependencies = {}，仅 mock-upstream profile 装配
│       │   └── resources/
│       │       ├── application.properties       # 入库的非敏感完整默认配置
│       │       ├── application-local.properties # 本地覆盖模板（真实密钥文件加入本地忽略规则，不入库）
│       │       ├── db/schema.sql                # 9 张 MySQL 8.0 DDL 与幂等种子
│       │       ├── mapper/*.xml                 # 原生 MyBatis SQL
│       │       ├── lua/*.lua                    # 7 个核心 Lua 脚本
│       │       └── static/                      # 前端构建产物，由 Spring Boot 同源托管
│       └── test/java/com/shoebill/
│           ├── ModulithArchitectureTest.java    # ApplicationModules.verify() + 字节码红线扫描
│           └── VerifyLiteTopicRunner.java       # Day 1 独立 profile 验证 topic_ratelimit_verify
├── scripts/                                    # seed-gateway.sql、run-loadtest.sh（幂等种子与压测核对）
├── ui/                                         # 零构建原型与 Design Tokens 单一事实源
└── web/                                        # React + Vite + TypeScript + Tailwind（构建产物拷入 backend/src/main/resources/static/）
```

| 工程规则 | 硬性约束与构建期检查 |
|---|---|
| 模块声明 | `ratelimiter/package-info.java` 与 `reporter/package-info.java` 在 package 声明前标注 `@ApplicationModule(allowedDependencies = {})`；`gateway` 标注 `allowedDependencies = {"ratelimiter", "reporter"}`；`mockupstream` 标注 `allowedDependencies = {}`、`type = ApplicationModule.Type.OPEN`，不被业务模块引用 |
| 公开 API 位置 | 跨模块接口与不可变 DTO 直接放模块根包 `com.shoebill.ratelimiter`、`com.shoebill.reporter`（Modulith 默认只暴露根包公开类型）；若后续移入子包必须标 `@NamedInterface("api")` 并写进 `allowedDependencies` 的命名接口授权；`.internal` 包绝不跨模块 import |
| `ModulithArchitectureTest` | 第一断言执行 `ApplicationModules.of(ShoebillApplication.class).verify()`，任何反向依赖、循环依赖、越界访问 `.internal` 都直接失败；第二断言遍历 `backend/target/classes/com/shoebill/ratelimiter` 下所有字节码文件，发现 `jakarta/servlet` 或 `org/springframework/web/servlet` 常量池引用立即抛 `AssertionError` |
| 接口隔离 | `RateLimiterFacade` 与 `ShoebillReporter` 的签名只含 JDK 类型、纯 Java 不可变 DTO 和 `BigDecimal`，不出现 `HttpServletRequest`、`SseEmitter`、`ResponseEntity`；Spring Bean 组装只在各模块根包的 `@Configuration` 工厂中完成 |

**集中式 Java 校验（零校验注解）**：`ShoebillProperties` 用普通 `@ConfigurationProperties(prefix = "shoebill")` 构造器绑定，不加任何 Bean Validation 注解；Spring 将 `.properties` 中的十进制文本直接绑定为 `BigDecimal`。校验统一放在以下三个显式类中：

| 校验类与时机 | 校验内容（手写 `if` + 抛出 `IllegalArgumentException` 或返回校验结果） | 失败映射 |
|---|---|---|
| `ShoebillPropertiesValidator`：启动期 `SmartInitializingSingleton` 在所有业务客户端初始化后、流量接入前执行（也可在 `ShoebillApplication` 的 `@Bean` 初始化回调最早调用） | `instanceId`、`redis.address`、`internalToken` 非空白；`timeout=500`、`connectTimeout=500`、`retryAttempts=0`；`heartbeatIntervalMs < leaseTtlMs`；正式 Topic/Tag/pg_/cg_ 字符串必须精确等于本方案约定值（防误改）；`upstream429Factor`、`upstream429MinFactor`、`upstream429RecoverStep` 用 `BigDecimal.compareTo` 判断在允许区间；`adminToken` 生产非空检查 | 直接抛 `IllegalStateException` 终止 JVM 启动，错误详情只打本地启动日志 |
| `ChatRequestValidator`：Controller 解析后、Key 鉴权/准入前（JSON 语法错由解析入口直接映射） | `model` 非空白、`messages` 非空数组、`stream` 若出现必须为布尔、`max_tokens` 若出现必须为正整数、单请求字符数与 `max_tokens` 不超硬上限；不在此校验模型权限与额度（由后续步骤给专门码） | `100006`（HTTP 400），字段非法不调用下游 |
| `AdminRequestValidator`：每个 `/admin/api/*` 写接口进入 Service 前显式调用；组服务内 RLock 内复检容量和 | 名称长度与字符集、ID 正数、额度与周期非负；百分比逐个用 `BigDecimal` 校验在 `[0, 100]`，并对同模型其他组百分比求和用 `BigDecimal.add` 后判断是否 `> 100`（锁内重算防并发超配）；名称/挂载重复、资源存在、删除保护由 Service 查库/快照后抛出明确业务结果 | 参数格式错误 `400001`、百分比总和超限 `400002`、重复 `400003`、不存在 `400004`、删除保护 `400005`；`RLock.tryLock` 未拿到锁 `400006` |

**BigDecimal 数值规范**：所有业务数字计算（组容量 `ceil`、容量百分比累加、RPM→微秒间隔、TPM 速率与回填、预估字节 `/ 3.2`、TPM 预占退还、上游 429 降容与恢复步进、QPS 阈值比较）全部使用 `BigDecimal`，禁止先转 `double` 或 `float` 再算；金额/系数常量如 `new BigDecimal("0.80")` 从字符串构造，禁止 `new BigDecimal(0.8)`。主键、计数结果与毫秒时间戳最终写入 Redis/MySQL 时通过 `longValueExact()` 收敛为整数。`reportUpstream429(long modelId)` 返回 `BigDecimal` 最新系数；`ServiceQpsGuard` 对外只暴露 `BigDecimal` 入参/返回值，仅调用 Guava `setRate` 的一行内部转换 `double`。

#### 3. 跨模块接口与 DTO 字段表（只保留 2 个纯 Java interface）

`com.shoebill.ratelimiter.RateLimiterFacade`：入队投递方法内部若 MQ 发送失败先自动执行票据回滚，随后原样抛出 MQ 客户端异常，不包装自定义异常；所有 Redis/MQ 异常均直接向调用方传播。

```java
package com.shoebill.ratelimiter;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

public interface RateLimiterFacade {
    AcquireDecision acquireOrEnqueue(AcquireCommand command);
    AcquireDecision acquireOrEnqueueWithPublish(AcquireCommand command, String modelCode, String groupName);
    CancelResult cancelTicket(String requestId, String targetState);
    void releaseAndSettle(LeaseHandle lease, long actualTokens);
    void promoteToFormalLease(LeaseHandle lease);
    int renewLeases(List<LeaseHandle> activeLeases);
    BigDecimal reportUpstream429(long modelId);
    QuotaResult quota(QuotaCommand command);
    void shutdown(Duration timeout);
}
```

`com.shoebill.reporter.ShoebillReporter`：方法全部非阻塞写内存仪表或读内存快照（`getLiveStatus` 供管理端实时表按需查 Redis，不在 Prometheus 抓取回调中查 Redis）。

```java
package com.shoebill.reporter;

import java.util.List;

public interface ShoebillReporter {
    void recordRequest(RequestMetricEvent event);
    void recordServiceQpsRejected();
    void recordQueueEnqueued(String modelCode, String groupName, String triggerCondition);
    void recordUpstream429(String modelCode, String providerName);
    void refreshCapacityGauges(List<CapacityGaugeRow> rows);
    LiveStatusView getLiveStatus();
}
```

以上接口引用的 DTO 均为不可变值对象（字段私有 `final`、构造器一次性赋值、无 Setter，可用静态工厂或紧凑构造器做非空规范化），字段契约如下表：

| 所属模块与 DTO 名称 | 字段名与 Java 类型 | 口径说明 |
|---|---|---|
| `ratelimiter`：`AcquireCommand` | `requestId: String`；`userId, groupId, modelId, estTokens, userConcLimit, totalModelConc: long`；`groupPercent: BigDecimal`；`groupRpm, groupTpm, userQueueLimit, maxWaitSeconds: long`；`ingressUrl: String` | ID 对应 MySQL `BIGINT`；`groupPercent` 为 `0~100` 的 `BigDecimal`；`groupRpm/groupTpm=0` 表示不限；`ingressUrl` 为接入实例内网根地址（无尾斜杠） |
| `ratelimiter`：`LeaseHandle` | `requestId: String`；`userId, groupId, modelId, estTokens, groupTpm: long` | 释放租约与 TPM 多退少补凭据；`groupTpm=0` 表示该组不限 TPM |
| `ratelimiter`：`AcquireDecision` | `decision: String`；`triggerCondition: String`；`errorCode: String`；`lease: LeaseHandle` | `decision` 取 `DIRECT_GRANTED` / `ENQUEUED` / `REJECT_SINGLE_OVER_TPM` / `REJECT_QUEUE_FULL`；后两者 `errorCode` 分别为 `"200002"`、`"200003"`（其他场景为 `null`）；`DIRECT_GRANTED` 时 `lease` 非空 |
| `ratelimiter`：`CancelResult` | `code: String`；`state: String` | `code` 为内部状态结果（`CANCELLED_IN_QUEUE` / `ALREADY_GRANTED`），不进对外 `error.code`；`state` 为票据最新状态 |
| `ratelimiter`：`QuotaCommand` | `mode: String`；`userId, quotaLimit, periodMs, initWindowStartMs, initUsed, tokens: long` | `mode` 取 `check`（只查不扣）、`deduct`（实扣）、`reset`（重置窗口） |
| `ratelimiter`：`QuotaResult` | `ok: boolean`；`quotaLimitMicro, usedAfterMicro, remainingMicro, windowStartMs, resetMs: long` | `ok=false` 时由网关组装 `100005`，并把 `microToUsd(remainingMicro)` 填进 `remaining_quota_usd`、`resetMs` 格式化成 `reset_time` |
| `reporter`：`RequestMetricEvent` | `modelCode, groupName, providerName, disposition, rejectReason, triggerCondition, outcomeClass: String`；`queueWaitMs, execDurationMs: long`；`isUpstreamCompleted: boolean` | 未识别的 model/group/provider 统一传 `"unknown"`，绝不塞用户输入原文；`rejectReason`/`triggerCondition` 无值传 `"none"`；直连时 `queueWaitMs=0` 不写排队 Histogram |
| `reporter`：`CapacityGaugeRow` | `modelCode, groupName, instanceId: String`；`modelConfiguredConc, modelAvailableConc, modelActiveConc, groupConfiguredConc, groupAvailableConc, groupActiveConc, instanceQueuedRequests: long` | 每 2s 由任务刷新到 `AtomicReference`，Gauge 抓取时只读内存；涉及百分比计算先转 `BigDecimal`，仅 Micrometer Gauge 注册函数边界转 `double` |
| `reporter`：`LiveStatusView` 及行对象 | `updatedTime: String`；`groups: List<GroupLiveRow>`；`users: List<UserLiveRow>`。其中 `GroupLiveRow(modelCode, groupName: String; configuredConc, availableConc, activeConc, queuedCount: long)`；`UserLiveRow(userId: long; modelCode, groupName: String; activeConcurrency, queuedCount: long)` | 仅供管理后台实时并发/排队表使用；允许在管理接口线程内查 Redis ZSET 与 5s TTL 的实例排队快照 |

#### 4. 完整配置文件（全部 `.properties`）

**加载与密钥边界**：`backend/src/main/resources/application.properties` 入库，保存完整非敏感默认值，并通过 `spring.config.import` 依次可选导入 classpath 与 `./config/` 下的 `application-local.properties`（后导入者覆盖同名键）。本地模板中的真实密码/Token 文件与外部 `./config/application-local.properties`（以及 `backend/config/application-local.properties`）必须在忽略规则中配置（本任务仅写入 `.git/info/exclude`，不修改 `.gitignore`）；生产也支持标准环境变量覆盖（如 `SPRING_DATASOURCE_PASSWORD`、`SHOEBILL_SECURITY_ADMIN_TOKEN`、`SHOEBILL_SECURITY_INTERNAL_TOKEN`）。MySQL `gateway_settings` 的 7 项动态参数优先于启动默认值：启动加载 DB 快照后覆盖内存快照，并把 `service_qps_limit` 以 `BigDecimal` 传给 `ServiceQpsGuard`。

**完整 `backend/src/main/resources/application.properties`（入库模板）**：

```properties
# ===== HTTP 服务、平台线程与优雅停机 =====
server.port=8080
server.shutdown=graceful
server.tomcat.threads.max=200
server.tomcat.connection-timeout=5s
server.compression.enabled=false
spring.application.name=shoebill-gateway
spring.threads.virtual.enabled=false
spring.lifecycle.timeout-per-shutdown-phase=20s
spring.config.import[0]=optional:classpath:application-local.properties
spring.config.import[1]=optional:file:./config/application-local.properties
spring.mvc.async.request-timeout=0

# ===== MySQL 与 HikariCP（Fail-Closed：取连接与校验均最多等 500ms）=====
spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver
spring.datasource.url=jdbc:mysql://127.0.0.1:3306/shoebill_gateway?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
spring.datasource.username=root
spring.datasource.password=
spring.datasource.hikari.pool-name=shoebill-hikari
spring.datasource.hikari.maximum-pool-size=30
spring.datasource.hikari.minimum-idle=5
spring.datasource.hikari.connection-timeout=500
spring.datasource.hikari.validation-timeout=500
spring.datasource.hikari.idle-timeout=600000
spring.datasource.hikari.max-lifetime=1700000

# ===== Jackson、MyBatis、Actuator 与 Prometheus =====
spring.jackson.date-format=yyyy-MM-dd HH:mm:ss
spring.jackson.time-zone=Asia/Shanghai
spring.jackson.default-property-inclusion=non_null
mybatis.mapper-locations=classpath*:mapper/*.xml
mybatis.type-aliases-package=com.shoebill.gateway.mapper.entity
mybatis.configuration.map-underscore-to-camel-case=true
mybatis.configuration.default-fetch-size=200
mybatis.configuration.default-statement-timeout=3
mybatis.configuration-properties.jdbcDateTimeFormat=yyyy-MM-dd HH:mm:ss
management.endpoints.web.exposure.include=health,info,prometheus
management.endpoints.web.base-path=/actuator
management.endpoint.health.probes.enabled=true
management.metrics.tags.application=shoebill-gateway

# ===== 实例、安全与 Redisson（500ms / 0 重试）=====
shoebill.instance.id=gw-local-1
shoebill.instance.ingress-url=
shoebill.security.admin-token=
shoebill.security.internal-token=change-me-internal
shoebill.redis.address=redis://127.0.0.1:6379
shoebill.redis.password=
shoebill.redis.database=0
shoebill.redis.timeout=500
shoebill.redis.connect-timeout=500
shoebill.redis.retry-attempts=0
shoebill.redis.lease-ttl-ms=90000
shoebill.redis.handoff-lease-ms=15000
shoebill.redis.heartbeat-interval-ms=30000
shoebill.redis.command-timeout-guard-ms=550

# ===== Redis Pub/Sub（RTopic）通知与 30s 全量指纹兜底 =====
shoebill.pubsub.config-reload-channel=shoebill:pubsub:config_reload
shoebill.pubsub.lite-active-channel=shoebill:pubsub:lite_active
shoebill.pubsub.fingerprint-fallback-seconds=30

# ===== 限流参数（比例为 BigDecimal 字符串绑定，避免二进制浮点）=====
shoebill.ratelimiter.default-service-qps=500
shoebill.ratelimiter.default-max-exec-seconds=600
shoebill.ratelimiter.default-max-wait-seconds=60
shoebill.ratelimiter.default-user-queue-limit=100
shoebill.ratelimiter.non-cancellable-hard-cap-seconds=600
shoebill.ratelimiter.starvation-protect-seconds=10
shoebill.ratelimiter.starvation-threshold-ms=10000
shoebill.ratelimiter.queue-heartbeat-interval-seconds=5
shoebill.ratelimiter.gcra-recover-unused-ttl-ms=120000
shoebill.ratelimiter.upstream-429-cooldown-ms=2000
shoebill.ratelimiter.upstream-429-factor=0.80
shoebill.ratelimiter.upstream-429-min-factor=0.50
shoebill.ratelimiter.upstream-429-recover-after-ms=60000
shoebill.ratelimiter.upstream-429-recover-step=0.10
shoebill.ratelimiter.tokenizer-max-exact-chars=100000
shoebill.ratelimiter.token-estimate-byte-divisor=3.2

# ===== 上游客户端与平台线程池 =====
shoebill.upstream.connect-timeout-ms=15000
shoebill.upstream.io-executor-threads=32
shoebill.upstream.stream-writer-threads=32
shoebill.scheduler.admission-pool-size=64
shoebill.scheduler.callback-pool-size=64
shoebill.scheduler.heartbeat-pool-size=4
shoebill.record-writer.queue-capacity=50000
shoebill.record-writer.batch-size=50
shoebill.record-writer.graceful-shutdown-seconds=15

# ===== RocketMQ：2 个正式 Topic（独立 pg_/cg_）+ Day 1 测试专用项 =====
shoebill.rocketmq.endpoints=127.0.0.1:8081
shoebill.rocketmq.access-key=
shoebill.rocketmq.secret-key=
shoebill.rocketmq.enable-ssl=false
shoebill.rocketmq.wait-topic=topic_ratelimit_wait
shoebill.rocketmq.wait-tag=tag_enqueue
shoebill.rocketmq.wait-producer-group=pg_ratelimit_wait
shoebill.rocketmq.wait-consumer-group=cg_ratelimiter_ratelimit_wait_enqueue
shoebill.rocketmq.quota-topic=topic_user_quota
shoebill.rocketmq.quota-tag=tag_sync
shoebill.rocketmq.quota-producer-group=pg_user_quota
shoebill.rocketmq.quota-consumer-group=cg_gateway_user_quota_sync
shoebill.rocketmq.lite-selective=true
shoebill.rocketmq.idle-unsubscribe-seconds=60
shoebill.rocketmq.verify-topic=topic_ratelimit_verify
shoebill.rocketmq.verify-consumer-group=cg_verify_ratelimit_verify_enqueue

# ===== Grafana 与日志 =====
shoebill.grafana.embed-url=
logging.level.root=info
logging.level.com.shoebill=info
```

**完整 `backend/src/main/resources/application-local.properties`（本地敏感覆盖模板，不填真实生产密钥）**：

```properties
# 只覆盖本机差异项；真实本地文件须加入 .gitignore。生产环境优先用环境变量或外部 ./config/ 文件覆盖。
server.port=8080
spring.threads.virtual.enabled=false
spring.datasource.url=jdbc:mysql://127.0.0.1:3306/shoebill_gateway?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
spring.datasource.username=shoebill_dev
spring.datasource.password=replace-with-local-mysql-password
spring.datasource.hikari.connection-timeout=500
shoebill.instance.id=gw-dev-alice
shoebill.instance.ingress-url=http://192.168.1.23:8080
shoebill.redis.address=redis://127.0.0.1:6379
shoebill.redis.password=replace-with-local-redis-password
shoebill.redis.timeout=500
shoebill.redis.connect-timeout=500
shoebill.redis.retry-attempts=0
shoebill.security.admin-token=replace-with-local-admin-secret
shoebill.security.internal-token=replace-with-local-32-byte-random-secret
shoebill.ratelimiter.upstream-429-factor=0.80
shoebill.ratelimiter.upstream-429-min-factor=0.50
shoebill.rocketmq.endpoints=127.0.0.1:8081
shoebill.rocketmq.access-key=replace-with-local-rmq-access-key
shoebill.rocketmq.secret-key=replace-with-local-rmq-secret-key
```

配置补充约定：`shoebill.redis.password` 是 `RedissonConfig` 唯一读取的 Redis 密码键，不要只写到 Spring Data Redis 键下。`upstream-429-factor`、`upstream-429-min-factor`、`upstream-429-recover-step`、`default-service-qps`、`token-estimate-byte-divisor` 在 `ShoebillProperties` 中一律声明为 `BigDecimal`。`topic_ratelimit_verify` 与 `cg_verify_ratelimit_verify_enqueue` 两个键仅供 `VerifyLiteTopicRunner` 在独立测试 profile 下读取，普通启动路径不会为其创建常驻消费者。Redisson `RTopic` 订阅在客户端启动成功后立即挂接 `shoebill:pubsub:config_reload` 与 `shoebill:pubsub:lite_active`：前者触发按版本号拉取最新 `ConfigSnapshot` 并以 `BigDecimal` 热刷 `ServiceQpsGuard`；后者维护本实例 `subscribeLite` 活跃集合（60s 空闲退订），两者都由每 30s 的定时任务计算全量内容指纹（对规范化排序后的配置项/活跃订阅列表做 SHA-256），与本地指纹不一致即全量对齐，弥补 Pub/Sub 消息不持久化的窗口。

---

## 2. 数据模型、额度计数与配置热更新

> 本章契约基于 Java 21、原生 MyBatis（接口 + XML）、MySQL 8.0、Redis/Redisson 与 RocketMQ 5.x。业务规则、表结构、容量折算和异常边界均在此定稿；所有跨表完整性与额度精度由 Java 业务层负责。

### ① 业务场景与具体数字例子

管理员创建「算法组」（`id = 2`），把 `gpt-x`（模型 `id = 10`，总并发 20、总 RPM 120、总 TPM 100,000）按 **70%** 挂载给它，把张三（`user_id = 501`）放入组 2，设置 **2,000,000 token / 5h** 固定窗口额度（起点 `2026-12-29 10:00:00`），并签发 2 把网关 Key。

- **权限只看组挂载**：网关用 Key 的 SHA-256 哈希查内存 `ConfigSnapshot`，得到 `userId = 501`、`groupId = 2`。`api_keys` 没有模型白名单列，张三能否调用 `gpt-x` 只看 `groupId + ":" + modelId` 是否存在于 `byGroupModel` 且组、用户、Key 状态均正常。
- **容量按比例硬隔离**：组 2 配置并发为 `ceil(20 × 70 / 100) = 14`，组 RPM 为 `120 × 70 / 100 = 84`，组 TPM 为 `100,000 × 70 / 100 = 70,000`。组间容量互不借用；上游发生 429 后只缩并发、不改 RPM/TPM。
- **额度先预检、后实扣、异步落库**：张三在 `15:02:10` 发起请求，输入预估 420 token、`max_tokens` 为 1,000，预估需求 1,420；原窗口截止于 `15:00:00`，Lua 先把窗口一次顺延到 `2026-12-29 15:00:00`、用量清零，再检查剩余额度。本次上游实际消耗 **1,420 token**，终态在 Redis Hash `shoebill:user_quota:501` 中把 `quota_used` 原子加到 1,420，热路径不等 MySQL 更新。
- **同一用户消息严格有序**：扣减后发送 RocketMQ FIFO 消息，Topic=`topic_user_quota`、Tag=`tag_sync`、`messageGroup = "501"`。张三下一笔再扣 20,000 token 后发出 `quotaUsed = 21420`；两条消息进入同一队列，即使前一条网络重投，MySQL 里的旧快照也不会覆盖新快照。
- **并发改比例串行裁判**：组 A 已占某模型 70%，组 B 当前占 10%。管理员甲把 B 改为 40%，管理员乙同时给组 C 新增 30%。未加锁时两人各自查到其他组之和都是 80%（或 70%）并同时写库，可能形成超配。两人必须争抢同一把模型锁 `shoebill:lock:admin:model:10`：甲先把 B 更新为 40%（总和 110% 会在锁内被直接拒绝）；若甲改为 20%，总和为 `70 + 20 = 90%` 成功，乙随后拿锁查到其他组之和已为 90%，加 C 的 30% 得 120%，在 Java 内存中拒绝、不写 MySQL。

### ② 数据写入、额度异步同步与配置热更新流程图

```mermaid
flowchart TD
  subgraph ADMIN["管理写入：串行求和校验与提交后广播"]
    A1["管理端提交组模型挂载或修改"] --> A2["参数范围预检并获取 Redisson RLock<br/>shoebill:lock:admin:model:模型ID<br/>等待500ms 硬租期3000ms"]
    A2 -->|"未抢到锁或中断"| A3["返回 HTTP 409<br/>业务码 400006"]
    A2 -->|"抢到锁"| A4["普通 SELECT 读取该模型全部挂载<br/>Java 排除本组旧值后求和并校验不超过100"]
    A4 -->|"校验失败"| A5["抛 BizException 400001至400005<br/>不写库并安全释放锁"]
    A4 -->|"校验通过"| A6["普通 INSERT 或 UPDATE 并提交事务<br/>finally 安全 unlock"]
    A6 --> A7["本机立即重建 ConfigSnapshot<br/>并通过 RTopic 发布配置重载通知"]
  end

  subgraph QUOTA["额度预检、窗口顺延、FIFO 回写与幂等兜底"]
    Q1["请求前 Lua 预检剩余额度<br/>只检查不预扣"] --> Q2["Redis Hash 保存当前窗口起点与已用额度<br/>PERSIST 保持永不过期"]
    Q2 -->|"终态结算"| Q3["Lua 原子跨周期顺延窗口并 HINCRBY 实扣<br/>返回最新窗口起点和 quota_used"]
    Q3 --> Q4["异步非阻塞发送 topic_user_quota<br/>Tag=tag_sync messageGroup=String.valueOf(userId)"]
    Q4 --> Q5["Broker 按 messageGroup Hash 到固定队列<br/>同用户严格有序 不同用户跨队列并行"]
    Q5 --> Q6["消费组 cg_gateway_user_quota_sync 消费<br/>按窗口新旧与 quota_used 单调性普通 UPDATE"]
  end

  subgraph USAGE["使用记录微批落库与优雅停机"]
    R1["请求终态 finalizeOnce 生成唯一 UsageRecord"] --> R2["UsageRecordWriter.offer 非阻塞写入有界队列"]
    R2 --> R3["单写者线程按1至50条微批 INSERT<br/>整批失败降级逐条重试一次"]
    R3 --> R4["SmartLifecycle 逆相序最后停机<br/>停止接收并 drain 队列 预算15秒"]
  end

  subgraph CONFIG["全实例配置热更新与定时兜底"]
    C1["RTopic shoebill:pubsub:config_reload<br/>所有在线订阅实例均收到广播"] --> C2["重新普通 SELECT 读取配置表<br/>计算全量内容指纹"]
    C3["30秒定时全量读取与指纹比对兜底"] --> C2
    C2 -->|"指纹变化"| C3N["构造新的不可变快照<br/>AtomicReference 一次原子替换<br/>Guava RateLimiter.setRate 刷新单机 QPS"]
  end

  A7 -->|"发布 RTopic 消息"| C1
```

- 三条主链路互不占用同一线程池：管理写操作在同步 Servlet 线程毫秒级完成；请求热路径只做内存快照查询、Redis Lua 与非阻塞投递；MySQL 额度回写、使用记录微批和快照重建都在后台执行。
- 管理写库与远程广播绝不包在同一个数据库事务里：必须先提交本地事务、释放管理锁，再刷新本机快照并广播，避免其他实例读到未提交数据。

### ③ 精确 DDL、原生 MyBatis 与 Java 业务实现契约

#### 1. MySQL 8.0 建表 6 条铁律

1. **类型统一**：所有表固定 `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`；所有主键 `id`、所有逻辑关联 `*_id`、计数、Token 与毫秒时长列统一使用有符号 `BIGINT`，严禁无符号整数列，严禁主外键混用 32 位与 64 位整数。百分比与开关标志严格沿用下方 DDL 的 `INT`、`TINYINT`。
2. **0 物理外键**：不建任何 `FOREIGN KEY` 或 `REFERENCES` 约束。跨表存在性、删除保护、软删与历史快照兼容全部由 Java 业务层维护；下方关联索引均为普通非唯一索引。
3. **0 数据库枚举**：状态、协议、周期、处置结果、拒绝原因与触发条件全部存 `VARCHAR(16/32/48)` 可读英文码，不使用数据库枚举列类型；Java 侧以 `enum` 常量和业务显式校验约束取值，新增原因码不改表结构。
4. **时间列统一**：字段只命名为 `create_time`、`update_time`、`quota_window_start_time`、`finish_time`，类型全部为不带小数秒的 `DATETIME`，格式统一 `yyyy-MM-dd HH:mm:ss`；全库与 JDBC URL 固定东八区 `Asia/Shanghai`。禁止任何 `*_at` 旧式列名，Java 实体统一 `LocalDateTime`，Jackson 格式固定 `yyyy-MM-dd HH:mm:ss`。
5. **MySQL 不做业务裁判、不加业务行锁**：DDL 只保留类型、非空与默认值等结构约束；不建 `UNIQUE KEY`、不建 `CHECK` 约束，所有查询与更新 SQL 严禁出现 `FOR UPDATE` 排他锁读。名称查重、`SUM(capacity_percent) <= 100`、默认组防删、Key 防重全部由 Java 在 Redisson `RLock` 内完成。
6. **审计列与默认值一致**：除 `usage_records` 按到达时间显式写 `create_time` 外，各表 `create_time` 默认 `CURRENT_TIMESTAMP`、`update_time` 默认 `CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP`；显式更新业务字段的 SQL 同时维护 `update_time = CURRENT_TIMESTAMP`。以下恰好 9 段建表 DDL 与 1 段种子 SQL 可直接在 MySQL 8.0 执行。

#### 2. 9 张表全量 DDL 与 7 项初始化 SQL

##### 表 1：`user_groups`（用户组：权限与容量划分单元）

- `is_default = 1` 为内置默认组，未分配用户兜底进入默认组；默认组由 Java 禁止删除。
- `default_user_queue_limit` 为该组单用户默认排队上限，默认 100；组名查重由 Java 普通 `SELECT` 完成。

```sql
CREATE TABLE user_groups (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  name VARCHAR(64) NOT NULL COMMENT '用户组名称，由业务层查重',
  is_default TINYINT NOT NULL DEFAULT 0 COMMENT '是否内置默认组：1 是 0 否，业务层防删',
  default_user_queue_limit BIGINT NOT NULL DEFAULT 100 COMMENT '组默认单用户排队上限',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户组表：承载模型权限与容量百分比归属';

```

##### 表 2：`users`（用户与美元花费额度）

- `group_id` 逻辑关联 `user_groups.id`；`status` 取 `active` / `disabled`。额度挂在用户而非单把 Key 上，同一用户多把 Key 共用一个 Token 池。
- `quota_limit IS NULL` 表示不限额度（写入 Redis 时用 `-1` 编码）；`quota_period` 仅允许 `5h`、`1w`、`1m`，其中 `1m` 明确定义为固定 30 天而非自然月。
- `quota_window_start_time` 是管理员设置或重置额度时刻对应的当前窗口起点，`quota_used` 是由 FIFO 消费者回写的最新已用快照。

```sql
CREATE TABLE users (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  name VARCHAR(64) NOT NULL COMMENT '用户名称或业务标识',
  group_id BIGINT NOT NULL COMMENT '所属用户组 ID，关联 user_groups.id，由业务层维护',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 正常，disabled 停用',
  quota_limit DECIMAL(24, 6) NULL COMMENT '美元花费额度上限（USD），NULL 表示不限额度，基准 1.000000 美元',
  quota_period VARCHAR(16) NULL COMMENT '额度固定窗口周期：5h 或 1w 或 1m（30 天），NULL 表示未启用',
  quota_window_start_time DATETIME NULL COMMENT '当前额度窗口起点时间 yyyy-MM-dd HH:mm:ss',
  quota_used DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '当前窗口已花费金额快照（USD），由异步消息回写',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_group_id (group_id),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户表：保存用户分组与美元花费额度配置快照';

```

##### 表 3：`api_keys`（网关 Key：只存 SHA-256 哈希与前缀）

- `key_hash` 存完整明文的 SHA-256 十六进制（64 字符），`key_prefix` 仅供界面展示；明文只在签发成功的当次响应返回一次。
- `status` 取 `active`、`disabled`、`deleted`，删除采用软删以保留历史使用记录关联；模型权限一律由所属用户组决定。

```sql
CREATE TABLE api_keys (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  user_id BIGINT NOT NULL COMMENT '所属用户 ID，关联 users.id，由业务层维护',
  name VARCHAR(64) NOT NULL COMMENT 'Key 备注名称',
  key_prefix VARCHAR(16) NOT NULL COMMENT 'Key 前缀，用于界面展示辨识',
  key_hash CHAR(64) NOT NULL COMMENT '网关 Key 的 SHA-256 十六进制哈希，不存明文',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active、disabled、deleted',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_key_hash (key_hash),
  KEY idx_user_status (user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='网关 Key 表：仅存哈希与前缀，模型权限归口用户组';

```

##### 表 4：`providers`（上游供应商）

- `protocol` 当前为 `openai_compatible`；`base_url` 不含 `/chat/completions` 路径，转发时由 HttpClient 拼接。
- `supports_cancel = 1` 表示上游支持中途取消；`0` 表示调用方断开或超时后需后台续读（Detach）直至结束或硬上限。

```sql
CREATE TABLE providers (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  name VARCHAR(64) NOT NULL COMMENT '供应商名称，业务层查重',
  protocol VARCHAR(32) NOT NULL DEFAULT 'openai_compatible' COMMENT '上游协议类型码，当前为 openai_compatible',
  base_url VARCHAR(255) NOT NULL COMMENT '上游 OpenAI 兼容接口基础 URL',
  supports_cancel TINYINT NOT NULL DEFAULT 1 COMMENT '是否支持中途取消：1 支持 0 不支持',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 启用，disabled 停用',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='上游供应商表：保存接入协议、地址与取消能力配置';

```

##### 表 5：`provider_keys`（上游真实密钥池）

- 一个供应商可配置多把上游 Key，`provider_id` 逻辑关联 `providers.id`；只有 `status = 'active'` 的 Key 进入内存快照轮询列表。
- 管理接口与日志只展示掩码（如 `****a1b2`），绝不回显 `api_key` 明文。

```sql
CREATE TABLE provider_keys (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  provider_id BIGINT NOT NULL COMMENT '所属供应商 ID，关联 providers.id，由业务层维护',
  name VARCHAR(64) NOT NULL COMMENT '上游 Key 备注名',
  api_key VARCHAR(512) NOT NULL COMMENT '上游真实密钥，管理接口严禁回显明文',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 启用，disabled 停用',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_provider_status (provider_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='上游密钥表：一个供应商可配置多把真实 Key 轮询使用';

```

##### 表 6：`models`（对外模型与模型级总容量）

- MVP 一个对外 `model_code` 只映射一个供应商 `provider_id`；`upstream_model` 是发给上游的真实模型名。
- `total_concurrency >= 1` 必填；`total_rpm` / `total_tpm` 为 `NULL` 表示不限。`max_output_tokens` 是调用方未传 `max_tokens` 时的估算兜底值。
- `max_exec_seconds` 默认 600；`max_wait_seconds` 默认 60（Java 校验范围 1~600）；`default_user_concurrency` 默认 50，仅作为默认组缺省参考。
- `input_price_per_million` / `cached_input_price_per_million` / `output_price_per_million`（均为 `DECIMAL(24,6)`，默认 `0.000000`，校验范围 `0 ~ 1,000,000`）：按供应商 + 模型配置未命中缓存输入、缓存命中输入、输出三项美元单价（USD / 1M Tokens，基准 `$1.00`）；仅用于终态计费与扣减用户美元额度，不影响 TPM 限流全量结算。

```sql
CREATE TABLE models (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  model_code VARCHAR(128) NOT NULL COMMENT '网关对外模型标识，业务层查重',
  provider_id BIGINT NOT NULL COMMENT '唯一对应的上游供应商 ID，关联 providers.id',
  upstream_model VARCHAR(128) NOT NULL COMMENT '转发给上游时使用的真实模型名称',
  total_concurrency BIGINT NOT NULL COMMENT '模型配置总并发阈值，最小为 1',
  total_rpm BIGINT NULL COMMENT '模型总 RPM 上限，NULL 表示不限',
  total_tpm BIGINT NULL COMMENT '模型总 TPM 上限，NULL 表示不限',
  max_output_tokens BIGINT NOT NULL COMMENT '默认最大输出 Token 数，用于未传 max_tokens 时估算',
  max_exec_seconds BIGINT NOT NULL DEFAULT 600 COMMENT '单请求最长执行秒数，默认 600 秒',
  default_user_concurrency BIGINT NOT NULL DEFAULT 50 COMMENT '默认组使用的单用户并发上限，最小 1',
  max_wait_seconds BIGINT NOT NULL DEFAULT 60 COMMENT '最长排队等待秒数，默认 60，最大 600',
  input_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '未命中缓存输入单价（美元/1M Tokens）',
  cached_input_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '缓存命中输入单价（美元/1M Tokens）',
  output_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '输出单价（美元/1M Tokens）',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 启用，disabled 停用',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_model_code (model_code),
  KEY idx_provider_id (provider_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='对外模型表：配置模型供应商映射与总并发、RPM、TPM 阈值';

```

##### 表 7：`group_models`（组挂载模型与百分比硬隔离）

- `group_id + model_id` 的业务唯一性由 `GroupAdminService` 在模型级 `RLock` 内查重保证；数据库只建普通联合索引 `idx_group_model`。
- `capacity_percent` 范围 1~100，同一 `model_id` 下所有组之和 `<= 100`；`user_concurrency_limit` 与 `user_queue_limit` 均要求不小于 1。

```sql
CREATE TABLE group_models (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  group_id BIGINT NOT NULL COMMENT '用户组 ID，关联 user_groups.id，由业务层维护',
  model_id BIGINT NOT NULL COMMENT '模型 ID，关联 models.id，由业务层维护',
  capacity_percent INT NOT NULL COMMENT '占模型总容量百分比（1~100），业务层校验总和不超过 100',
  user_concurrency_limit BIGINT NOT NULL COMMENT '单用户并发上限，最小为 1',
  user_queue_limit BIGINT NOT NULL DEFAULT 100 COMMENT '单用户排队上限，默认 100',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_group_model (group_id, model_id),
  KEY idx_model_id (model_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户组模型挂载表：按百分比硬隔离模型容量并配置单用户上限';

```

##### 表 8：`gateway_settings`（全局运行参数 KV 表）

7 项种子配置完整清单及生效方式如下；`setting_key` 的业务唯一性由初始化器先普通 `SELECT` 再决定是否 `INSERT` 保证，重启不得覆盖管理员已修改的值：

| `setting_key` | 默认值 | `value_type` | 业务含义与热生效动作 |
|---|---|---|---|
| `service_qps_limit` | `500` | `number` | 第一层单机 QPS 上限；快照替换后立即调用本机 Guava 限流器 `setRate` |
| `grafana_embed_url` | 空串 | `string` | Grafana 匿名只读大盘嵌入地址；为空时前端展示配置引导 |
| `default_max_exec_seconds` | `600` | `number` | 新建模型或未显式覆盖时的默认最长执行秒数 |
| `default_max_wait_seconds` | `60` | `number` | 新建模型或未显式覆盖时的默认最长排队秒数（1~600） |
| `default_user_queue_limit` | `100` | `number` | 新建组或组模型挂载时的默认单用户排队上限 |
| `non_cancellable_hard_cap_seconds` | `600` | `number` | 不支持取消的上游在调用方断开后后台续读的额外硬上限秒数 |
| `starvation_protect_seconds` | `10` | `number` | 排队饥饿保护阈值秒数；换算成毫秒传给准入 Lua |

```sql
CREATE TABLE gateway_settings (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  setting_key VARCHAR(64) NOT NULL COMMENT '配置键名，业务层查重',
  setting_value VARCHAR(1024) NOT NULL COMMENT '配置值字符串，按 value_type 解析',
  value_type VARCHAR(32) NOT NULL COMMENT '值类型：number 或 string',
  description VARCHAR(255) NOT NULL DEFAULT '' COMMENT '配置中文说明',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_setting_key (setting_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='网关全局运行参数表：存储支持热更新的 KV 配置';

```

空表首次初始化执行以下完整种子 SQL；非空环境由 Java `DataInitializer` 对每个键先普通 `SELECT`、不存在才逐条 `INSERT`：

```sql
-- 首次空表初始化语句（非空表请由 Java DataInitializer 先 SELECT 后 INSERT）
INSERT INTO gateway_settings (setting_key, setting_value, value_type, description) VALUES
  ('service_qps_limit', '500', 'number', '第一层单机 QPS 上限（每实例独立统计，超限直接 429 不排队）'),
  ('grafana_embed_url', '', 'string', 'Grafana 匿名只读嵌入 URL，为空时大盘页展示配置提示'),
  ('default_max_exec_seconds', '600', 'number', '默认单请求最长执行时间（秒），默认 600 秒'),
  ('default_max_wait_seconds', '60', 'number', '默认最长排队等待时间（秒），超时返回 429'),
  ('default_user_queue_limit', '100', 'number', '默认单用户排队上限，超出返回 429 排队已满'),
  ('non_cancellable_hard_cap_seconds', '600', 'number', '不支持取消上游的后台续读硬上限（秒），到期强制断开释放并发'),
  ('starvation_protect_seconds', '10', 'number', '策略 A 饥饿保护触发等待阈值（秒），默认 10 秒');

```

##### 表 9：`usage_records`（每次网关调用的使用记录）

- 关联列 `api_key_id`、`user_id`、`group_id`、`provider_id`、`model_id` 均可空：第 1 层 QPS 拒绝或 Key 认证失败时，未识别出的字段保持 `NULL`；`model_code` 未解析出时写空串。
- `disposition` 取 `direct_allow`、`queued_allow`、`rejected`、`caller_cancelled`、`exec_timeout`；`reject_reason` 含 `dependency_unavailable` 等内部原因码，额度不足原因独立记录，不计入触发限流次数；`trigger_condition` 只记 6 类模型层排队触发条件。
- 正常完成、上游错误、排队拒绝、排队取消在终态生成唯一记录；`supports_cancel = false` 的 Detach 请求在后台续读结束或硬上限掐断时只写一条终态，`exec_duration_ms` 记真实持有上游并发租约的总毫秒数。绝不记录提示词与模型回答正文。

```sql
CREATE TABLE usage_records (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  request_id VARCHAR(36) NOT NULL COMMENT '请求 UUID，业务层保证唯一',
  api_key_id BIGINT NULL COMMENT '网关 Key ID，未识别出 Key 时为 NULL',
  user_id BIGINT NULL COMMENT '用户 ID，未识别用户时为 NULL',
  group_id BIGINT NULL COMMENT '用户组 ID，未识别用户组时为 NULL',
  provider_id BIGINT NULL COMMENT '供应商 ID，未匹配模型时为 NULL',
  model_id BIGINT NULL COMMENT '模型 ID，未匹配模型时为 NULL',
  model_code VARCHAR(128) NOT NULL DEFAULT '' COMMENT '请求模型标识快照',
  create_time DATETIME NOT NULL COMMENT '请求到达时间 yyyy-MM-dd HH:mm:ss',
  finish_time DATETIME NULL COMMENT '记录终态生成时间 yyyy-MM-dd HH:mm:ss',
  disposition VARCHAR(32) NOT NULL COMMENT '处置结果：direct_allow、queued_allow、rejected、caller_cancelled、exec_timeout',
  reject_reason VARCHAR(48) NULL COMMENT '内部拒绝原因码，无则 NULL，故障统一记 dependency_unavailable',
  trigger_condition VARCHAR(48) NULL COMMENT '触发条件码（6 类之一），无则 NULL',
  queue_wait_ms BIGINT NOT NULL DEFAULT 0 COMMENT '排队等待毫秒数',
  exec_duration_ms BIGINT NOT NULL DEFAULT 0 COMMENT '放行后占用上游并发直至释放的毫秒数',
  input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '输入 Token 数',
  cached_input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '命中上游上下文缓存的输入 Token 数（已包含在 input_tokens 内）',
  output_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '输出 Token 数',
  cost_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '本次请求实际花费（USD），同时为扣减用户额度的金额',
  upstream_stopped TINYINT NULL COMMENT '取消或超时时上游是否停止：1 是 0 否 NULL 非此场景',
  is_success TINYINT NOT NULL DEFAULT 0 COMMENT '是否上游正常完成：1 是 0 否',
  instance_id VARCHAR(64) NOT NULL COMMENT '处理请求的网关实例 ID',
  PRIMARY KEY (id),
  KEY idx_request_id (request_id),
  KEY idx_create_time (create_time),
  KEY idx_user_time (user_id, create_time),
  KEY idx_group_model_time (group_id, model_id, create_time),
  KEY idx_key_time (api_key_id, create_time),
  KEY idx_disposition_time (disposition, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='使用记录表：每次请求终态异步写入，不存提示词内容';

```

**9 张表逻辑关系与枚举映射**（均靠 Java 维护）：

- `user_groups 1 ── N users 1 ── N api_keys`；`providers 1 ── N provider_keys`，`providers 1 ── N models`；`user_groups N ── N models` 由 `group_models` 连接。`usage_records` 中的 `*_id` 只是弱关联历史快照，源数据软删后报表仍可查。
- Java 枚举包含 `UserStatus`、`ApiKeyStatus`、`ResourceStatus`、`QuotaPeriod`（`FIVE_HOURS("5h", 18000000L)`、`WEEK("1w", 604800000L)`、`MONTH_30D("1m", 2592000000L)`）、`Disposition`、`RejectReason`、`TriggerCondition`。统一使用小写码 TypeHandler 把枚举映射为其 code 字符串（如 `active`、`5h`），禁止依赖 `name()` 默认大写落库。

#### 3. 原生 MyBatis Mapper + XML 编写规范与防踩坑清单

统一采用 Mapper 接口 + `backend/src/main/resources/mapper/*Mapper.xml`，**禁用 MyBatis-Plus、JPA 与注解拼动态 SQL**。Mapper 只负责参数绑定和 SQL 执行，所有业务判断放在 Service 层。

| Mapper 接口 | XML statement ID 与 SQL 契约 | 关键参数与返回规则 |
|---|---|---|
| `GroupModelMapper` | `selectByModelId`：`WHERE model_id = #{modelId,jdbcType=BIGINT} ORDER BY id ASC`，无锁读；`selectByGroupAndModel` 带 `LIMIT 1`；`insert` / `updateById` / `deleteById` 普通写；`selectAllForSnapshot` 全量读 | `insert` 设 `useGeneratedKeys="true" keyProperty="id"`；更新显式写 `update_time = CURRENT_TIMESTAMP` |
| `ModelMapper` / `UserGroupMapper` | `selectActiveById`、`selectById`、`selectActiveForSnapshot`、`selectByNameForCheck` 等普通 `SELECT` | 返回明确 Row/Record，不用 `SELECT *`，防止加列后映射漂移 |
| `UserQuotaMapper` | `selectQuotaById` 查 `id, group_id, status, quota_limit, quota_period, quota_window_start_time, quota_used`；`updateQuotaSnapshot` 同步更新 `quota_window_start_time` 与 `quota_used` 执行单调性普通 `UPDATE` | 所有可空字段绑定显式 `jdbcType`；更新返回影响行数供消费端判定 |
| `UsageRecordMapper` | `insert` 单条显式 20 列插入；`insertBatch` 用 `<foreach collection="list" item="r" separator=",">` 拼多行 VALUES | `createTime` 由 Java 在请求到达时生成，`finishTime` 在终态生成，不依赖入库时刻补到达时间 |
| `GatewaySettingMapper` | `selectAllForSnapshot` 全量读 7 项；`insertIfAbsent` 前由初始化器先普通 `SELECT` | `setting_value` 始终按字符串读出，Java 按 `value_type` 解析并校验范围 |

防踩坑清单（评审逐条检查）：

1. **显式 `jdbcType`**：所有 `BIGINT` 入参一律写 `#{userId,jdbcType=BIGINT}`、`#{modelId,jdbcType=BIGINT}` 等，尤其是可空的 `user_id`、`provider_id` 与 `quota_limit`；字符串写 `jdbcType=VARCHAR`，时间写 `jdbcType=TIMESTAMP`。显式 `jdbcType` 避免可空参数触发 `JdbcType OTHER` 绑定异常，也避免数据库隐式类型转换导致索引失效。
2. **时间映射**：实体字段类型统一 `java.time.LocalDateTime`，`resultMap` 中时间列写 `javaType="java.time.LocalDateTime" jdbcType="TIMESTAMP"`。JDBC URL 固定 `serverTimezone=Asia/Shanghai`，连接会话时区与 JVM 默认时区一致；格式化用 `DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")`，禁止毫秒或 ISO `T` 分隔符混入 Lua/消息契约。
3. **XML 映射与转义**：每个查询显式声明 `resultMap` 或明确 `resultType` 别名，下划线列到驼峰属性逐列映射；XML 内 `<`、`>`、`<=` 必须写成 `&lt;`、`&gt;`、`&lt;=` 或用 `<![CDATA[...]]>`，禁止把裸 `<` 写进比较 SQL 导致启动解析失败。
4. **批量与动态 SQL**：`insertBatch` 单批最多 50 行（500~1,000 参数以内，远低于驱动默认参数上限），显式列名清单与 VALUES 顺序一一对应；`<if test="... != null">` 只用于可选过滤条件，不能拼出半截 `WHERE` 或空 `SET`；更新语句必须带明确主键 `WHERE id = ...`。
5. **禁止锁读与隐式 DDL 副作用**：所有 XML 查询均为普通 `SELECT`（无排他锁子句）；不在 Mapper XML 里写建表、改表或清表语句；枚举参数指定统一的 code TypeHandler，可空枚举同样写 `jdbcType=VARCHAR`。

#### 4. `GroupAdminService`：Redisson `RLock` 串行求和与异常契约

并发反例：模型总容量按百分比切分，组 A 已占 70%，组 B 占 10%。管理员甲把 B 改成 20%，乙同时给 C 新增 30%。无锁时两人都读到其他组之和 80%，各自相加得 100% 并写入，最终总和变成 `20 + 30 + 70 = 120%`。固定模型锁后：甲先拿锁写入 B=20%，乙随后拿锁读到其他组之和变为 90%，计算 `90 + 30 = 120 > 100`，直接拒绝，MySQL 中仍是 90%。

`upsertGroupModel(cmd)` 严格按以下编号步骤执行（本地事务只包普通 MyBatis 读写，提交完成后才解锁并广播）：

1. **入参预检（抢锁前）**：`AdminRequestValidator` 校验 `capacityPercent` 不在 `1~100`、`userConcurrencyLimit < 1` 或 `userQueueLimit < 1` 时，统一抛 `BizException(400, "400001", ...)`。入参命令使用 Java `record`，ID 类型为 `long`。
2. **构造锁对象**：锁 Key 模板固定为 `shoebill:lock:admin:model:{modelId}`（实际值如 `shoebill:lock:admin:model:10`），通过 `redissonClient.getLock(lockKey)` 获取 `RLock`；不同模型使用不同锁互不阻塞。
3. **限时抢锁**：调用 `lock.tryLock(500, 3000, TimeUnit.MILLISECONDS)`，即最多等待 500ms、硬租期固定 3000ms。显式传入租期后 Redisson 看门狗**不会自动续期**；普通索引查询与单行写入在毫秒级完成，3s 足够。不得改成不传租期的重载。
4. **锁竞争分支**：`tryLock` 返回 `false` 时抛 `BizException(409, "400006", "该模型容量正在被其他管理员修改，请稍后重试")`。若等待期间抛 `InterruptedException`，先执行 `Thread.currentThread().interrupt()` 恢复中断标志，再抛同样的 `"400006"`（HTTP 409）。
5. **存在性校验（锁内普通 SELECT）**：`modelMapper.selectActiveById` 查不到或模型已停用、或 `userGroupMapper.selectById` 查不到组，抛 `BizException(404, "400004", ...)`，消息分别明确「模型不存在或已停用」或「用户组不存在」。不用外键异常充当业务判断。
6. **读取挂载与查重**：`groupModelMapper.selectByModelId(modelId)` 普通查询全部挂载（按 `id ASC`）。遍历收集 `group_id == cmd.groupId()` 的行；若发现多于 1 条历史脏数据，抛 `BizException(409, "400003", ...)` 拒绝自动合并，提示先清理重复挂载。
7. **Java 内存求和**：用 `BigDecimal otherSum = BigDecimal.ZERO` 累加**排除本组当前行**的所有 `capacityPercent`（因此编辑 B 时不会把 B 的旧 10% 重复计入）；`BigDecimal totalAfter = otherSum.add(BigDecimal.valueOf(cmd.capacityPercent()))`。若 `totalAfter.compareTo(BigDecimal.valueOf(100)) > 0`，抛 `BizException(400, "400002", ...)`，消息包含 `otherSum` 与本次最多可分配的 `100 - otherSum`。
8. **普通写库**：存在本组行则普通 `updateById` 更新 3 个业务字段与 `update_time`；不存在则普通 `insert`，`useGeneratedKeys` 回填 `id`。不使用 `ON DUPLICATE KEY UPDATE` 绕开锁内求和，不写任何排他锁 SQL。
9. **提交与解锁顺序**：本地事务先提交（方法外事务代理边界，或显式 `TransactionTemplate` 在锁内 `execute` 返回即提交）；随后在 `finally` 中仅当 `locked && lock.isHeldByCurrentThread()` 时调用 `unlock()`。`unlock` 失败只记内部告警日志，由 3000ms 硬租期兜底过期，绝不覆盖业务异常或原始基础设施异常。
10. **提交后刷新与广播**：写库成功且锁释放后调用 `snapshotStore.reloadNow()` 刷新本机，再通过 Redisson `RTopic` 发布 `shoebill:pubsub:config_reload` 广播。广播失败只记告警，不回滚已提交数据，由 30s 定时指纹比对兜底。

| HTTP 状态 | 对外 `error.code` | 抛出位置与业务处理 |
|---|---|---|
| 400 | `"400001"` | 参数校验失败：百分比非 1~100 整数、并发或排队上限小于 1 |
| 400 | `"400002"` | `BigDecimal` 求和判定 `otherSum + capacityPercent > 100` |
| 409 | `"400003"` | 组名/模型名重复，或锁内发现同组同模型多于一条重复挂载 |
| 404 | `"400004"` | 锁内普通查询发现模型不存在/停用或用户组不存在 |
| 400 | `"400005"` | 违反删除保护（如删除内置默认组或仍有成员/活跃模型引用的资源） |
| 409 | `"400006"` | `tryLock` 500ms 未抢到锁，或抢锁过程被中断（先恢复中断标志） |
| 503 | `"500001"` | Redis/Redisson 或 MySQL/JDBC/MyBatis 原始异常由顶层处理器统一映射 |

**异常直抛铁律（严禁包装）**：

- Service 只主动捕获并处理 `BizException`（原样 `throw`）与抢锁的 `InterruptedException`（转 `"400006"`）。对 `RedissonException`、连接超时异常、JDBC `SQLException` 及其 MyBatis/Spring 已转换出的 `DataAccessException`/`PersistenceException`，**绝不 `catch` 后包装成新的 `BizException` 或任何自定义依赖异常，必须保留原始抛出对象直接向上传播**。
- `finally` 中的解锁异常不能吞掉或替换主异常：主异常正在传播时只记录 `unlock` 告警。`BizException` 全局处理器统一返回 `{"error":{"code":ex.code,"message":ex.publicMessage}}`；顶层兜底处理器识别上述原始中间件/驱动异常（含其原因链）并转成 HTTP 503、`"code":"500001"` 与固定脱敏文案，完整堆栈、SQL、主机端口只写内部日志，对外响应绝不暴露 Redis/MySQL 产品名、地址、异常类名。

其他管理规则同样落 Java 层：删除组先普通 `SELECT` 查 `is_default = 1` 则拒绝（400）；组内非停用用户数非 0 时，只有请求显式 `migrateToDefault = true` 才把用户迁移到默认组，否则拒绝。新建组、模型、签发 Key 先普通 `SELECT` 查重；Key 明文用 `SecureRandom` 生成 24 字节随机数并做 Base64URL 编码（192 位熵），数据库只存 SHA-256 hex。

#### 5. `BigDecimal` 容量折算与 429 降容精确公式

全链路容量与比率计算只允许 `long` / `BigDecimal`，严禁二进制浮点类型参与公式；Java 方法返回值与 Redis Lua 传参均为整数（Lua 中由十进制整数定点运算保持同一取整顺序）。

**`BigDecimal` 4 条编码规范**：

1. **构造方式**：固定小数或外部字符串一律 `new BigDecimal("0.8")`；整数 `long` 用 `BigDecimal.valueOf(total)`；禁止从二进制浮点变量构造 `BigDecimal`，避免 `0.8` 变成无限循环尾差。
2. **每次除法与缩放显式指定 `RoundingMode`**：除以 100 直接用 `divide(BigDecimal.valueOf(100), 0, RoundingMode.CEILING/FLOOR)` 得整数标度结果；所有乘法结果在用于下一步前显式 `setScale(...)`，绝不调用无舍入模式的 `divide(divisor)`。
3. **比较只用 `compareTo`**：判断是否到 `1.0`、是否超限用 `factor.compareTo(BigDecimal.ONE) >= 0`，不用 `equals`（避免标度 `1.0` 与 `1.000000` 被误判为不等）。
4. **统一换算与溢出保护**：百分比先把 `pct` 转 `BigDecimal` 再相乘，除法取整后调 `longValueExact()`；所有结果经 `Math.max(1L, ...)` 保底至少 1，`totalRate` 为 `NULL` 或 `<= 0` 时率类限额返回 `0` 代表「不限」。`factor` 在 Redis 中以标度 6 的十进制字符串（如 `"0.640000"`）传递，Java 端用 `new BigDecimal(str)` 读取。

| 指标 | 精确定义（内部全部使用 `BigDecimal` 与指定 `RoundingMode`） | 边界规则 |
|---|---|---|
| 组配置并发 `groupConfiguredConc` | `max(1, divide(totalConc × pct, 100, scale=0, CEILING).longValueExact())` | 不按降容变化；如 `totalConc=20, pct=70` 得 14 |
| 模型有效并发 `effectiveModelConc` | `max(1, (totalConc × factor).setScale(0, FLOOR).longValueExact())` | 先对模型维度向下取整 |
| 组有效并发 `effectiveGroupConc` | `max(1, divide(effectiveModelConc × pct, 100, scale=0, CEILING).longValueExact())` | 必须基于上一步已取整的 `effectiveModelConc`，不可直接 `ceil(total × factor × pct / 100)` |
| 组 RPM / TPM `groupRate` | `totalRate` 为空或 `<=0` 返回 0；否则 `max(1, divide(totalRate × pct, 100, scale=0, FLOOR).longValueExact())` | 上游 429 降容不改 RPM/TPM；如 `1000 × 33%` 向下取整为 330 |
| 降容因子 `factor` | 有效 429（距上次有效 429 已满 2s 冷却期）按 `curFactor × new BigDecimal("0.8")` 后 `setScale(6, RoundingMode.HALF_UP)`；与 `0.500000` 比较取较大者 | `minFactor = 0.500000`（最多降到配置的一半）；冷却期内新 429 不重复乘。静默满 60s 后按 `anchor + (quietMs - 60000) / 60000 × 0.1` 惰性恢复（除法与结果均 `scale=6, HALF_UP`），到 `1.000000` 封顶 |

数字对照表：模型总并发 **20**、总 RPM **120**、总 TPM **100,000**，组 A **70%**、组 B **30%**。

| 项目 | 正常（`factor=1.000000`） | 首次 429（`factor=0.800000`） | 第二次有效 429（`factor=0.640000`） | 计算过程 |
|---|---|---|---|---|
| 模型实时可用总并发 | **20** | **16** | **12** | `floor(20×1)=20`、`floor(20×0.8)=16`、`floor(20×0.64)=floor(12.8)=12` |
| 组 A 有效并发 | **14** | **12** | **9** | `ceil(20×0.7)=14`；`ceil(16×0.7)=ceil(11.2)=12`；`ceil(12×0.7)=ceil(8.4)=9` |
| 组 B 有效并发 | **6** | **5** | **4** | `ceil(20×0.3)=6`；`ceil(16×0.3)=ceil(4.8)=5`；`ceil(12×0.3)=ceil(3.6)=4` |
| 组 A RPM / TPM | 84 / 70,000 | **84 / 70,000（不变）** | **不变** | RPM/TPM 只按配置百分比向下取整 |
| 组 B RPM / TPM | 36 / 30,000 | **36 / 30,000（不变）** | **不变** | 同上 |

- **顺序敏感反例**：`totalConc = 25`、`pct = 50%`、`factor = 0.5` 时，模型有效并发为 `floor(25×0.5)=12`，组有效并发是 `ceil(12×0.5)=6`；若错误地直接算 `ceil(25×0.5×0.5)=ceil(6.25)=7`，Java 展示值就会与 Redis 放行闸不一致。因此 Java 监控展示、后台可用并发预估与 Lua 脚本必须共用上述「先模型 `FLOOR`、后组 `CEILING`」口径。
- **求和舍入说明**：各组有效并发独立向上取整且至少为 1，因此降容时各组值之和可能略大于模型有效并发（例如 9+4=13 > 12）；实际放行仍由 Redis 的模型级闸与组级闸原子校验共同约束，配置端展示以单行公式结果为准。
- **惰性恢复取值一致性**：Lua 内同样用整数或定点字符串处理，Java 展示侧不直接信任未刷新的缓存 `factor` 字段；容量监控每 2s 读取 `anchor_factor` 与 `last_429_ms` 后按同一 `currentFactor(anchor, last429, nowMs)` 公式计算（参数转为标度 6 的 `BigDecimal`），保证监控曲线与准入闸平滑一致、不出现 Java 与 Lua 两套结果。

#### 6. 用户额度固定窗口顺延与 RocketMQ FIFO 回写 MySQL

**固定窗口与预检/实扣规则**：

- 周期毫秒数固定：`5h = 18,000,000 ms`、`1w = 604,800,000 ms`、`1m = 2,592,000,000 ms`（30 天，界面注明「1 个月（按 30 天固定周期）」）。窗口从管理员设置/重置额度时刻起算，不按自然整点切分，也不使用任何定时清零任务。
- 窗口顺延公式（Lua 内整数运算）：令 `elapsed = nowMs - windowStartMs`，当 `elapsed >= periodMs` 时，`k = floor(elapsed / periodMs)`（Lua 用 `math.floor(elapsed / periodMs)`），新起点 `newWindowStartMs = windowStartMs + k × periodMs`，`used` 重置为 `0`，下一个重置点为 `newWindowStartMs + periodMs`。例如起点 `10:00:00`、5h 周期，请求发生在 `15:02:10`，距起点 `18,130,000 ms`，`k = floor(18,130,000 / 18,000,000) = 1`，窗口直接跨到 `2026-12-29 15:00:00`，下次重置 `20:00:00`，无需循环逐周期推进。
- Redis Hash Key 为 `shoebill:user_quota:{userId}`，字段：`window_start_ms`、`period_ms`、`quota_limit`（MySQL `NULL` 映射为 `-1` 表示不限）、`quota_used`、`updated_ms`；Lua 每次写后执行 `PERSIST`，使 `TTL` 为 `-1`（额度永不因缓存过期丢失）。Hash 不存在时先普通 MyBatis `SELECT` 读取 `users` 的 `quota_limit, quota_period, quota_window_start_time, quota_used` 换算后传给 Lua，由 Lua 内 `EXISTS` 判断原子初始化，防并发冷启动重复覆盖。
- **请求前预检**：Redis 存微美元整数（`1 USD = 1,000,000 micro-USD`，字段 `quota_limit_micro` / `quota_used_micro`）。`quota_limit_micro = -1` 直接通过；否则仅要求 `quota_limit_micro - quota_used_micro > 0`（剩余额度 > `$0` 即放行，避免 `max_tokens` 虚高误杀小对话）。**只检查不预扣**；允许最后一笔请求轻微超支，超支后下一笔返回 HTTP 403、`error.code="100005"`（内部 `reject_reason='insufficient_quota'`），附带 `remaining_quota_usd` 与 `reset_time`（`yyyy-MM-dd HH:mm:ss`），不进入排队、不计入触发限流指标。
- **Lua 模式与返回值契约**：`quota_check_and_inc.lua` 支持 `mode = check / deduct / reset`，入参依次为 `mode, quotaLimit, periodMs, initWindowStartMs, initUsed, tokens`；返回固定 6 元整数数组 `{okFlag, quotaLimit, usedAfter, maxAvailable, windowStartMs, resetMs}`。不限额度时 `maxAvailable = -1, resetMs = -1`；否则 `maxAvailable = max(0, limit - used)`、`resetMs = windowStartMs + periodMs`。`reset` 模式原子覆盖 `limit/period/start/used` 并 `PERSIST`。
- **终态实扣**：上游正常完成或按取消/超时结算口径确定实际应扣美元花费 `cost_usd` 后，Lua 先按当前时刻执行窗口顺延（跨窗口时旧窗口用量不带入新窗口），再 `HINCRBY quota_used_micro` 实扣（`delta_micro <= 0` 不加用量）。未识别用户、额度为 `NULL`（不限）的用户不发额度回写消息（但 `usage_records.cost_usd` 与 Prometheus `shoebill_cost_usd_total` 仍照常记录）；调用方排队取消未发起上游调用时 `cost_usd = 0.000000`、不扣额度。
- **管理员设置/重置额度顺序**：先普通 MyBatis `UPDATE users SET quota_limit=?, quota_period=?, quota_window_start_time=当前东八区秒级时间, quota_used=0 WHERE id=?` 提交数据库，再调用 Lua `mode = reset`（`initWindowStartMs` 为该设置时刻毫秒、`initUsed = 0`）覆盖 Redis Hash。若 Redis 更新失败按 Fail-Closed 返回 503（由顶层依赖异常映射为 `500001`），避免 DB 与 Redis 长期分裂；成功后触发快照刷新与 `RTopic` 广播。

**RocketMQ `topic_user_quota` FIFO 消息契约**：

| 契约项 | 固定值与规范 |
|---|---|
| Topic 与类型 | `topic_user_quota`，Broker 侧创建为 **FIFO** 顺序类型（普通 Topic 不支持顺序语义，部署前置检查必须校验 Topic 消息类型） |
| Tag 与过滤 | Tag 固定 `tag_sync`；消费者订阅过滤表达式固定 `tag_sync`（按 Tag 过滤） |
| 生产者分组 | `pg_user_quota`；生产者实例绑定该分组配置，关闭纳入应用生命周期 |
| 消费者分组 | `cg_gateway_user_quota_sync`；所有网关实例共用此消费组，集群消费分摊不同分区队列，不广播重复回写 |
| 消费客户端 | 官方 5.x **`PushConsumer`**（非 Lite 消费者），失败返回 `ConsumeResult.FAILURE` 走标准重投，成功/过期重复返回 `ConsumeResult.SUCCESS`；不使用 `ConsumeResultSuspend` |
| 分区路由键 | 发送端设置 `messageGroup = String.valueOf(userId)`（例如用户 501 固定为字符串 `"501"`），**不得留空、不得用 requestId 或随机数** |

消息体 JSON（UTF-8）示例：

```json
{
  "userId": 501,
  "windowStartTime": "2026-12-29 15:00:00",
  "quotaUsed": 21420,
  "eventTimeMs": 1766985730000
}
```

**发送端：局部有序与热路径解耦步骤**：

1. 扣减 Lua 返回的 `windowStartMs` 是 epoch 毫秒，先按 `Asia/Shanghai` 转成 `LocalDateTime` 并格式化为秒级 `windowStartTime`；`quotaUsed` 为本次扣减后的最新快照值（不是增量）。
2. 热路径线程只把消息对象非阻塞投递到有界发送缓冲区（队列满时记错误并转入下方兜底重发，绝不阻塞 SSE 关闭、并发释放与租约清理）。
3. **同用户发送顺序保真**：Broker 按 `messageGroup` 的 Hash 把 `"501"` 固定路由到 `topic_user_quota` 的同一个分区队列，不同 `userId` 散列到不同队列并行消费。但异步 `send` 若在客户端并发发出，网络到达先后仍可能颠倒；因此客户端对同一 `userId` 使用串行发送链（单线程分区内按序提交或前一条异步回调后再发下一条），同一用户先发 `quotaUsed=1420` 再发 `21420`，不同用户独立推进。
4. 发送失败的消息进入有界内存重试队列按退避重试，保留原 `messageGroup`；另有每 30s 一次的活跃用户额度快照兜底任务读取当前 Hash 快照重发。重发与重投天然安全，因为消费端做单调性幂等判断。客户端停机时在关闭 `PushConsumer`/`Producer` 前先停止接收新的业务结算并尽量排空本地重试队列（受总停机预算约束）。

**消费端：FIFO 消费与至少一次投递的幂等兜底步骤**：

1. 消费端按 `tag_sync` 订阅 `topic_user_quota`，消费线程池规模可配为 16（用于不同分区队列并行）。FIFO 语义保证同一分区队列前一条消息未返回 `ConsumeResult.SUCCESS` 前，下一条不会并发插队；因此同一 `userId` 在稳态下严格串行到达业务逻辑，而不同用户互不阻塞。
2. 解析 UTF-8 JSON 得到 `userId, windowStartTime, quotaUsed, eventTimeMs`。若格式损坏或字段类型非法（重投也不可能成功的确定性坏消息），记录错误与告警指标后返回 `SUCCESS` 丢弃，避免毒丸消息永久卡死该用户队列；数据库连接失败、超时等临时异常返回 `FAILURE` 由 Broker 重投。
3. 通过 `UserQuotaMapper.selectQuotaById` 执行普通 `SELECT id, status, quota_window_start_time, quota_used FROM users WHERE id = #{userId,jdbcType=BIGINT}`。用户不存在或已逻辑删除时直接返回 `SUCCESS`（ACK 丢弃，不重投）。
4. 把库内 `quota_window_start_time`（`LocalDateTime`）格式化为 `yyyy-MM-dd HH:mm:ss` 后比较（该固定格式下字符串字典序与时间先后完全一致，也可转 epoch 秒比较）。注意：新窗口的 `quotaUsed` 可能比旧窗口累计值更小，只要窗口起点更新就必须接受，不能用跨窗口的 `quota_used` 大小误判。
5. **窗口更新**：消息 `windowStartTime` 晚于库内值（或库内为 `NULL`），执行普通 `UPDATE users SET quota_window_start_time = #{windowStartTime,jdbcType=TIMESTAMP}, quota_used = #{quotaUsed,jdbcType=BIGINT}, update_time = CURRENT_TIMESTAMP WHERE id = #{id,jdbcType=BIGINT}`，并附带下方单调性 `WHERE` 条件；影响行数为 0 说明已有更新快照落库，同样视为成功并 ACK。
6. **同窗口推进**：窗口起点相等且 `msg.quotaUsed > db.quotaUsed`，执行普通 `UPDATE users SET quota_used = #{quotaUsed,jdbcType=BIGINT}, update_time = CURRENT_TIMESTAMP WHERE id = #{id,jdbcType=BIGINT} AND quota_used < #{quotaUsed,jdbcType=BIGINT}`。影响行数 0 或 1 都返回 `SUCCESS`。
7. **过期/重复消息**：消息窗口早于库内窗口，或窗口相等但 `msg.quotaUsed <= db.quotaUsed`，不执行任何写 SQL，直接返回 `SUCCESS`。
8. **为什么 FIFO 仍保留单调性普通 UPDATE**：顺序消息保证同一队列的正常投递次序，但 RocketMQ 语义仍是**至少一次投递**——网络超时会导致 Broker 重投同一消息，消费 rebalance、人工重置位点或历史消息重放都可能再次投递旧快照。基于 `(quota_window_start_time, quota_used)` 单调性的普通 `UPDATE` 与消息顺序是正交的两道防线：前者防乱序到达，后者防重复与重放覆盖。`WHERE` 中的原子单调守卫（`quota_window_start_time IS NULL OR quota_window_start_time < 新起点 OR (相等 AND quota_used < 新用量)`）确保即使极端运维并发触发重放，旧值也无法回写覆盖新值。全流程不使用 `FOR UPDATE` 显式锁读。

#### 7. `UsageRecordWriter`：有界队列、单写者微批与优雅停机排空

| 契约项 | 固定设计 |
|---|---|
| 队列与容量 | `ArrayBlockingQueue` 有界队列，默认容量 `10,000`（可配置，必须 > 0）；拒绝无界队列导致堆内存膨胀 |
| 接收接口 `enqueue` / `offer` | 请求终态线程只调用非阻塞 `offer(record)`；`running = false` 或队列满时不阻塞热路径，记录内部 WARN/ERROR 日志并累加丢弃指标（标签仅 `instance_id` 等低基数维度） |
| 单写者线程 | 固定 1 个非守护线程，线程名 `gateway-usage-writer`，保证批内顺序与无并发 JDBC 写冲突；`SmartLifecycle` `isAutoStartup() = true` |
| 微批策略 | `poll(500, MILLISECONDS)` 取首条（超时醒来自查 `running` 标志），再 `drainTo(batch, batchSize - 1)` 凑满 `1~50` 条（默认 50）调用 `insertBatch`；单条用 `insert` |
| 失败降级 | 整批插入异常时记错误日志，对批内每条降级单独 `insert` 重试一次；单条仍失败则记录 `request_id` 与异常堆栈并计数丢弃，不无限重试卡死后续记录与停机 |
| 幂等口径 | `finalizeOnce` 在请求上下文中用 `AtomicBoolean` 保证每个请求只组装并入队一次终态；`request_id` 为 UUID（36 字符），数据库 `idx_request_id` 为普通索引，防重由 Java 状态机完成 |

**`SmartLifecycle` 停机契约（`gracefulShutdownSeconds = 15`）**：

1. Spring `DefaultLifecycleProcessor` 启动时按 phase 从小到大执行 `start`，停机时按 phase **从大到小逆相序执行 `stop`**，即相序值越小越晚停。`UsageRecordWriter.getPhase()` 必须返回很小的固定值（契约固定 `Integer.MIN_VALUE + 100`），并确保所有请求生产者、排队消费者与租约心跳 Bean 的 phase 都大于它，从而保证 `UsageRecordWriter` 在业务请求、排队票据、租约心跳之后**最后停机**（不能误用大相序值，否则会在入口未关时提前停写）。
2. `stop(Runnable callback)` 首先用 `AtomicBoolean running` 做 `true -> false` CAS（重复调用幂等），此后 `enqueue` 一律拒绝新记录；向队列投递唤醒标记（队列满投递失败也无妨，工作循环每次写批后检查 `!running && queue.isEmpty()`，不把退出完全押在哨兵入队成功上）。
3. 工作线程收到退出信号后进入 `drainAll`：持续抽干队列并按最多 50 条一批写入，直到队列为空且当前批写完才退出。`stop` 线程对 `worker.join(...)` 的等待上限取 `min(15秒, 停机总预算剩余毫秒数)`。
4. 超时线程仍存活则记 ERROR 并调用 `worker.interrupt()` 触发最后收尾，无论何种分支都必须在 `finally` 语义下调用 `callback.run()`，让 Spring 继续销毁数据源与连接池。若停机中断发生在 JDBC 写入中，记录未完成批次数量并放弃超预算重试。
5. `stop()` 无参重载委托给 `stop(() -> {})`；停机期间禁用默认守护线程行为，避免主线程退出时 JVM 直接杀掉尚未落库的写者，同时保证超预算时进程最终可退出。

**`SIGTERM` 后逆相序停机顺序（严格按序）**：

1. 健康检查置为 `OUT_OF_SERVICE`，第一层 `ServiceQpsFilter` 对新流量拒绝并返回 503，配合容器摘流与 Spring `graceful` Web 停机停止接收新请求。
2. 停止新的排队消费回调并关闭排队 `LitePushConsumer`；扫描 `PendingRequestRegistry` 中仍为 `QUEUED` 的票据调用 `cancel_ticket.lua` 标记取消，清理排队心跳任务。
3. 对 `supports_cancel = true` 的在跑请求主动取消上游并执行并发释放与结算；对 `supports_cancel = false` 的 Detach 请求在剩余预算内继续读完，预算将尽时强制断开并按已读/兜底口径结算、释放租约。所有请求终态在此步进入 `UsageRecordWriter` 队列。
4. 在途租约全部结算释放后，才停止 `LeaseHeartbeat`（提前停心跳会导致仍在续读或收尾的租约提前过期）。
5. 最后执行 `UsageRecordWriter.stop(callback)` 排空微批落库；Spring 在其 `stop` 回调完成后才继续销毁 HikariDataSource、RedissonClient 与 RocketMQ 客户端 Bean。

#### 8. `ConfigSnapshot` 不可变原子替换、`RTopic` 热更新与 30s 兜底

| 快照索引 | Key 形式 | Value（不可变 `record` 或不可变集合） | 热路径读取方 |
|---|---|---|---|
| `byKeyHash` | 64 位 SHA-256 hex `key_hash` | `KeyIdentity(apiKeyId, userId, groupId, keyStatus, userStatus)`，只含 `active` 且用户非停用记录（停用状态也可按需保留以区分 401 原因） | Key 认证与身份解析，纯内存 Map 查询 |
| `byModelCode` | `model_code` | `ModelPolicy(modelId, ..., maxWaitSeconds, inputPricePerMillion, cachedInputPricePerMillion, outputPricePerMillion, status, activeUpstreamKeys)` | 模型存在性、上游 HttpClient 寻址、Token 估算与三项美元单价计费；上游 Key 列表已过滤 `active` 并 `List.copyOf` |
| `byGroupModel` | `groupId + ":" + modelId` | `GroupModelPolicy(capacityPercent, userConcurrencyLimit, userQueueLimit, groupRpm, groupTpm)`；`groupRpm/groupTpm` 由 `BigDecimal` 公式预折算 | 组模型权限判断与 Lua 准入参数；只挂载了模型的组才可调用 |
| `settings` | `setting_key` | 7 个固定键按 `value_type` 解析为 `Long` 或 `String`，并做启动级范围校验 | Guava 单机 QPS、Grafana URL、默认超时/排队参数、饥饿阈值秒数（传 Lua 前乘 1000 转毫秒） |

**不可变与原子替换契约**：

1. `GatewayConfigSnapshot` 用 Java `record` 声明，所有嵌套 `Map`、`List`、`Set` 在构造器 compact 规范中用 `Map.copyOf` / `List.copyOf` / `Set.copyOf` 做防御性复制并包装为不可变集合；快照内部不持有任何 MyBatis 可变 Row 对象或 Hibernate/MyBatis-Plus 代理对象。
2. 容器固定为单个 `AtomicReference<GatewayConfigSnapshot>`。重建过程先在局部变量中完成全表普通 `SELECT`、索引组装与参数校验，构造出完整 `newSnapshot`；任何查询失败或配置非法（如 `service_qps_limit <= 0`）都抛异常中止重建、保留旧快照继续服务，绝不把半成品发布给请求线程。
3. 替换用 `current.set(newSnapshot)` 一次原子完成；请求入口第一行读取一次 `GatewayConfigSnapshot snap = current.get()` 并在整个请求生命周期持有该引用跑完，杜绝「前半段读旧组比例、后半段读新 RPM」的撕裂视图。

**热更新双通道（Redisson `RTopic` 广播 + 30s 全量指纹兜底）**：

1. **触发与广播**：管理端写库事务提交并释放业务锁后，先执行 `reloadNow()` 立即替换本机快照并刷新本机 Guava 速率，再通过 `RedissonClient.getTopic("shoebill:pubsub:config_reload", StringCodec.INSTANCE)` 调用 `publish(message)`。消息为轻量 JSON 字符串，包含 `event`（固定 `"config_reload"`）、`changedKeys`（变更配置键或表名摘要）、`sourceInstance`、`fingerprint` 与 `occurredAtEpochMs`，不放敏感 Key 明文或上游密钥。
2. **全实例扇出语义**：`RTopic` 基于 Redis Pub/Sub，**每个在线订阅连接都会收到同一条消息**，不存在消费组内互相抢消息的问题（这与 RocketMQ 集群消费语义不同，本方案故意用 `RTopic` 做广播）。所有实例启动时用同一 `RTopic` 注册监听器，收到消息后异步提交到单线程快照刷新执行器调用 `reloadNow()`。
3. **防并发重建踩踏与旧结果回盖**：快照刷新执行器固定为单线程（或用 `AtomicBoolean rebuilding` 合并重复触发并补跑一次最新读取），广播风暴只合并为顺序重建。构造期间记录读库完成序号或单调递增的本地重建代次，较慢的旧读取结果不得覆盖更新的已完成快照。
4. **Guava QPS 刷新**：`reloadNow()` 完成 `current.set(newSnapshot)` 后，比较新旧 `service_qps_limit`；若不同（或定时任务发现 Guava 当前速率与快照不一致），调用 `ServiceQpsGuard.updateQps(snapshot.serviceQpsLimit())`，内部执行 `rateLimiter.setRate(newQps)`。Guava `RateLimiter` 自身线程安全，旧请求在旧速率状态机收尾，新请求立即按新速率发放令牌。`grafana_embed_url` 等纯展示配置随快照被下次请求自然读取；`starvation_protect_seconds` 在下一次 Lua 调用参数中生效。
5. **广播失败容错**：本机 `reloadNow` 或 `publish` 失败只记录告警与指标，不向上抛成管理接口 500 去诱导用户重复提交已落库事务；本机已刷新成功而广播失败时，其他实例最迟在下一个 30s 周期收敛。
6. **30s 全量指纹比对兜底**：后台 `@Scheduled(fixedDelay = 30000)` 定时任务读取 `user_groups`、`users`（组/状态）、`api_keys`、`providers`、`provider_keys`、`models`、`group_models`、`gateway_settings` 全部快照相关行（普通 `SELECT`，不加锁），按表名与主键 `id` 升序排列所有行的规范化业务字段（字段名、值、`NULL` 标记固定分隔，排除 `update_time` 等无业务变化噪音），计算 SHA-256 十六进制全量指纹。
7. 定时任务将算出的指纹与当前已应用快照的 `fingerprint` 比较（字符串 `equals`）：相同则什么都不做，避免每 30s 无意义抖动 Map 与重置限流器；不同（说明广播丢失、实例断连重连或漏订阅）则构造新不可变快照、原子替换并按第 4 步刷新 Guava 速率，同时更新当前指纹。快照启动首次加载也在 Spring 就绪对外放流量前同步完成，启动失败直接终止启动，不带空权限表接客。

---

## 3. 两层限流、Redisson Fail-Closed 与 7 个 Redis Lua 原子核心
> 本章结构：① 业务场景与限速数字例子 → ② 两层限流流程、12 步判定优先级与 Lua 流程图 → ③ 第一层 Filter、Redisson、原始异常 Fail-Closed、Key 总表与 7 个 Lua 完整契约。
### ① 业务场景与限速数字例子
模型 `gpt-x` 总并发 **20**，算法组占 **70%**，组并发上限 **14**、组 RPM **84**、组 TPM **70,000**（初始满桶，回填速率 `70,000 / 60 = 1,166.67 token/s`），本机 `service_qps_limit = 500`。
- **第一层单机 QPS**：压测用 10,000 把伪造 Key 以 2,000 QPS 猛刷本实例，最外层 Guava 内存令牌桶只放 500 个/秒，其余约 1,500 个/秒直接 HTTP 429（`code="200001"`），全程不查 Redis、不算 Key 哈希、不反序列化 Body。
- **GCRA 微秒级平滑**：组 RPM=120 → 间隔 `60,000,000 / 120 = 500,000` µs（500ms）。`t=0ms` 第 1 个请求放行并写 `tat_us` 偏移；`t=10ms` 第 2 个请求算出计划时间 `500ms > now` 判满且**绝不回写 `tat_us`**；`t=500ms` 再试 `nowUs >= tatUs` 放行并推进到 `1,000ms`，猛刷拒绝不会无限推迟节奏。
- **连续 TPM 多退少补**：桶余额 35,000 时放行预估 `estTokens=5,000` 的请求，预扣后剩 **30,000**；上游返回权威 `total_tokens=1,420`，释放结算退回 `5,000-1,420=3,580`，余额变 **33,580**（实际消耗超过预估则补扣，允许为负）。
- **Lua 原子性**：实例 A、B 同时看到组并发仅剩最后 1 个名额（`ZCARD=13 < 14`），两台各发 `EVALSHA`，Redis 单线程执行保证只有先执行的脚本完成 `ZADD`，后到的看到 `ZCARD=14`，全局绝不放出第 15 个并发。
### ② 两层限流流程与 Lua 流程图
#### 2.1 两层限流关系流程图
```mermaid
flowchart TD
  REQ["POST /v1/* 到达"] --> F1{"第 1 层 ServiceQpsFilter<br/>Guava tryAcquire 零网络 IO"} ; F1 -->|"false"| R1["HTTP 429 code=200001<br/>不鉴权不解析 Body"]
  F1 -->|"true"| AUTH["Key 鉴权 → 模型 → 组权限<br/>jtokkit 估算与额度预检"] ; AUTH --> F2{"第 2 层 acquire_or_enqueue.lua<br/>并发 / GCRA RPM / 连续 TPM"}
  F2 -->|"DIRECT_GRANTED"| UP["直连上游 HttpClient"] ; F2 -->|"ENQUEUED"| QUE["写票据并发排号 MQ<br/>SseEmitter(0L) / DeferredResult(0L)"]
  F2 -->|"REJECT_QUEUE_FULL"| R2["HTTP 429 code=200003（内部 queue_full）"] ; F2 -->|"REJECT_SINGLE_OVER_TPM"| R3["HTTP 429 code=200002"]
```
#### 2.2 全链路 12 步判定优先级表（命中即停）
| 顺序 | 判定条件 | 结果与对外 `error.code`（6 位数字字符串） | 内部 `reject_reason` / `trigger_condition` | `outcome_class` |
|---|---|---|---|---|
| **1** | **第一层单机 QPS 超限**（最外层 Filter 第 1 顺位） | HTTP `429` `code="200001"` | `reject_reason='service_rate_limit'`，无 `trigger_condition` | `failed` |
| **2** | 网关 Key 无效/停用/软删或用户停用 | HTTP `401` `code="100001"`（带 `WWW-Authenticate: Bearer`） | `reject_reason='invalid_key'` | `excluded` |
| **3** | 模型不存在或已停用 | HTTP `404` `code="100003"` | `reject_reason='model_not_found'` | `excluded` |
| **4** | 用户组未挂载该模型（含占比为 0 已删挂载） | HTTP `403` `code="100004"` | `reject_reason='model_forbidden'`（与额度不足严格区分） | `excluded` |
| **5** | 剩余美元额度 `<= $0`（只预检不预扣） | HTTP `403` `code="100005"`（附 `remaining_quota_usd`、`reset_time`） | `reject_reason='insufficient_quota'`，`trigger_condition=NULL` | `excluded` |
| **6** | 组启用 TPM 且单次 `estTokens > groupTpm`（整分钟攒满也不够） | HTTP `429` `code="200002"` | `reject_reason='single_request_over_tpm'` | `failed` |
| **7** | 自己已有排队请求（`waiters:u:{u}` 非空） | 排自己队尾；超 `user_queue_limit` 则 HTTP `429` `code="200003"` | `trigger_condition='user_already_queued'`；拒绝时 `reject_reason='queue_full'` | 入队看终态；拒绝为 `failed` |
| **8** | 单用户并发达到 `user_concurrency_limit` | 入队（`user_concurrency_limit`），超上限 HTTP `429` `code="200003"` | `trigger_condition='user_concurrency_limit'` | 同上 |
| **9** | 有活跃饥饿预留锁或 `ZCARD(pub_waiters) > 0`（公共容量排队者存在） | 入队防插队，超上限 HTTP `429` `code="200003"` | `trigger_condition='instance_public_queued'`（预留锁等待同此码） | 同上 |
| **10** | 组实时有效并发满（含上游 429 降容折算） | 入队（`group_concurrency_full`），超上限 HTTP `429` `code="200003"` | `trigger_condition='group_concurrency_full'` | 同上 |
| **11** | 组 RPM GCRA 未到点 | 入队（`group_rpm_full`），超上限 HTTP `429` `code="200003"` | `trigger_condition='group_rpm_full'` | 同上 |
| **12** | 组 TPM 桶当前余额 `< estTokens` | 入队（`group_tpm_full`），超上限 HTTP `429` `code="200003"` | `trigger_condition='group_tpm_full'` | 同上 |
| — | 全部通过且无锁无公共排队者 | `DIRECT_GRANTED` 直接放行（无错误码） | 无 | 看上游最终结果 |
> **内外编码分离口径**：对外 `error.code` **一律为 6 位纯数字字符串**；snake_case 字符串只作脚本内部状态/原因标识或落库、Prometheus 的 `reject_reason`/`trigger_condition`。脚本返回 `REJECT_QUEUE_FULL`（Lua 返回元组中的内部原因字符串绝不作为对外码）固定映射为 HTTP 429 + `"200003"` + 落库 `reject_reason='queue_full'`；`REJECT_SINGLE_OVER_TPM` 映射 `"200002"`；排队超时对外（非流式 HTTP 429 或流内 SSE 错误帧）固定 `code="200004"`、message `"Queue wait timeout exceeded."`，内部 `reject_reason='queue_timeout'`。
### ③ 第一层 Filter、Redisson 客户端、Key 总表与 7 个 Lua 脚本
#### 3.1 第一层单机 QPS：`OncePerRequestFilter` + Guava `RateLimiter` 规格
Spring MVC 的 `@RequestBody` Jackson 解析晚于所有 Servlet Filter；`ServiceQpsFilter` 标为 `@Order(Ordered.HIGHEST_PRECEDENCE)` 后，在拦截器、鉴权与 Body 解析前即可完成限流。以下用规格表替代 Java 源码（`ServiceQpsGuard` 位于 `ratelimiter` 纯 Java 叶子模块、零 Servlet 依赖；`ServiceQpsFilter` 位于 `gateway.web`）：

| 组件 | 规格项 | 硬性契约 |
|---|---|---|
| `ServiceQpsFilter` | 注解与继承 | `@Component` + `@Order(Ordered.HIGHEST_PRECEDENCE)`，继承 `OncePerRequestFilter`，是 `/v1/*` 最外层第一道关卡 |
| `ServiceQpsFilter` | 拦截范围 | `shouldNotFilter` 仅当 URI 不以 `/v1/` 开头时返回 `true`（放行 `/v1/chat/completions`、`/v1/models`）；`/internal/ratelimiter/grant` 回程、`/admin/api/*`、`/actuator/prometheus` 一律不拦，防回程死循环 |
| `ServiceQpsFilter` | 拒绝动作 | `qpsGuard.tryAcquire()` 为 `false` 时调用 `reporter.recordServiceQpsRejected()`，直接写状态 `429`、`application/json`（UTF-8）响应体 `{"error":{"code":"200001","message":"Too many requests on this instance, please try again later."}}` 并 `return`，不调 `filterChain.doFilter` |
| `ServiceQpsGuard` | 精度与类型 | 外部构造速率与 `updateRate` 入参全部使用 `BigDecimal`（拒绝 `null` 或 `signum() <= 0`），内部持有一个 `RateLimiter`；**仅在 Guava 边界**调用 `RateLimiter.create(initialQps.doubleValue())` 与 `rateLimiter.setRate(newQps.doubleValue())`，`currentRate()` 用 `BigDecimal.valueOf(rateLimiter.getRate())` 返回，业务与配置模型不出现 `double`/`float` 速率字段 |
| `ServiceQpsGuard` | 非阻塞与热更新 | `tryAcquire()` 仅委托 `rateLimiter.tryAcquire()`（零等待、不 park 线程，每实例独立不按 IP/Key 分桶）；热更新由 `ConfigSnapshot` 收到 `shoebill:pubsub:config_reload` 广播或 30s 全量哈希轮询发现 `service_qps_limit` 变化时触发，传 `BigDecimal` 新 QPS |
#### 3.2 Redisson 连接、LuaScriptExecutor 与原始异常 Fail-Closed 契约
**Redisson 客户端硬指标**（显式构造 `Config`，Spring Bean `destroyMethod="shutdown"`；单机用 `useSingleServer()`，主从架构可配主写入口同参，禁用跨槽 Redis Cluster）：

| 参数 | 设定值 | 作用 |
|---|---|---|
| `timeout` / `connectTimeout` | `500` ms / `500` ms | 单命令响应与建连握手硬上限，超时立即失败进入 Fail-Closed |
| `retryAttempts` | `0` | 热路径命令失败不在客户端自动重试，防抖动堆积雪崩；断链恢复交给连接池后台重连与 30s 探活 |
| `connectionPoolSize` / `minimumIdleSize` | `64` / `8` | 连接池上限 64、最小空闲 8 |
| `pingConnectionInterval` | `30000` ms（30s） | 空闲连接每 30s 探活，快速剔除断链；另设非空密码 `setPassword`、逻辑库 `setDatabase` |
**`LuaScriptExecutor` 规格（不贴 Java 源码，按以下 5 步实现）**：
1. 脚本清单位于 `backend/src/main/resources/lua/`：`acquire_or_enqueue.lua`、`grant_queued.lua`、`cancel_ticket.lua`、`release_and_settle.lua`、`renew_leases.lua`、`record_upstream_429.lua`、`quota_check_and_inc.lua`。内部维护 `ConcurrentHashMap<String, String> scripts`（脚本正文）与 `shaCache`（SHA1）。
2. **启动 SHA1 预载**：初始化回调（`SmartInitializingSingleton` / `@PostConstruct`）逐个按 UTF-8 读取脚本正文并调 `redissonClient.getScript().scriptLoad(body)`，缓存返回的 40 位 SHA1；启动期 Redis 暂不可用时打完整堆栈 `log.error` 并留空该项（不伪造成功），运行期首次调用用 `computeIfAbsent` 懒加载 `scriptLoad` 补齐。
3. **运行时优先 `evalSha`**：调用 `RScript.evalSha(RScript.Mode.READ_WRITE, sha, returnType, keys, args)`；注意 `keys` 实参类型必须是 `List<Object>`（不可传 `keys.toArray()`），第 5 个参数起为变长 `Object...` 对应 Lua `ARGV`。6 个返回数组的脚本传 `ReturnType.MULTI`，`renew_leases.lua` 返回单整数传 `ReturnType.INTEGER`。
4. **`NOSCRIPT` 回退自愈**：捕获 `evalSha` 异常后沿 `Throwable.getCause()` 链检查消息是否含 `"NOSCRIPT"`（Redis 重启清空脚本缓存所致）；命中则立即回退执行一次 `RScript.eval(RScript.Mode.READ_WRITE, body, returnType, keys, args)`（`EVAL` 本身会把脚本重新装入 Redis），随后重新 `scriptLoad` 刷新 `shaCache` 并返回结果。
5. **非 `NOSCRIPT` 异常零包装直抛**：`evalSha` 的非 `NOSCRIPT` 异常、或 `eval` 回退自身抛出的异常，一律原样 `throw`（不打乱类型），由最外层统一收敛。
**原始异常直抛 + 顶层统一包装契约（Fail-Closed 与脱敏红线）**：
1. **内部各层原样向上抛**：`ratelimiter`、`gateway`、Redisson、原生 MyBatis 与 RocketMQ Producer 各层遇到 `org.redisson.RedissonException`、`org.springframework.dao.DataAccessException`、`org.apache.ibatis.exceptions.PersistenceException`、`java.sql.SQLException`、RocketMQ `org.apache.rocketmq.client.apis.ClientException` 以及基础设施调用超时异常（`java.util.concurrent.TimeoutException`、内部中间件 `SocketTimeoutException` 等）时，**严禁 catch 后包装成任何自定义依赖包装异常类**；要么不捕获直接透传，要么仅在 `finally` 清理后原样重抛原始异常对象。（上游模型推理自身的连接/首包超时走第 5 章上游 502/504 业务口径，不混入 503。）
2. **同步顶层 `@RestControllerAdvice`**：用 `@ExceptionHandler` 显式列出上述原始异常类，捕获后 SLF4J `log.error("Dependency unavailable, requestId={}", requestId, ex)` 打**完整异常对象与堆栈**，记内部 `usage_records.reject_reason='dependency_unavailable'` 与 Prometheus `reject_reason="dependency_unavailable"`（指标/落库失败不得阻断响应），返回 **HTTP `503`**、`Content-Type: application/json`，响应体一字不差为 `{"error":{"code":"500001","message":"Service temporarily unavailable, please try again later."}}`。
3. **异步 `SseEmitter` / `DeferredResult` 顶层收敛器**：异步执行链最外层（统一 `exceptionally` 兜底、异步错误回调与全局异步异常解析器）捕获同一原始异常列表，打完整堆栈并记内部 `reject_reason='dependency_unavailable'`。尚未发出 HTTP 200 头时，通过 `DeferredResult.setResult(...)` 或容器异步错误分派返回上述 HTTP `503` 固定 JSON；**已发 HTTP 200 SSE 头**时状态码不可改，改向流内写一帧 `data: {"error":{"code":"500001","message":"Service temporarily unavailable, please try again later."}}\n\n` 后执行 `complete()` 关流（写入加请求级锁与 `streamEnded` 原子标记防重复）。
4. **脱敏红线与 `BizException`**：对外 JSON、SSE 错误帧与 Header 严禁出现 Redis/MySQL/RocketMQ 产品名、地址端口、SQL/错误码、Java 异常类名、`ex.getMessage()` 或堆栈；管理接口 `/admin/api/*` 同样适用 HTTP `503` + `code="500001"`。业务 `BizException` 不在 503 之列，由独立 handler 按全局 6 位数字错误码字典返回其自身 `httpStatus`、6 位字符串 `code` 与脱敏 message（如 `100005` 另附 `remaining_quota_usd` 与 `reset_time`，字典里另含 `100002` 管理端未授权等）；未被识别的非依赖未知程序异常由顶层兜底映射 HTTP `500` + `code="500002"`、`message="Internal server error."`。两个收敛点均用请求级 `AtomicBoolean` 保证只结算一次、只发一次终态。
#### 3.3 Redis Key 命名总表与 Redisson `RTopic` 通道
> `{g}`、`{u}`、`{m}` 在 Java 中替换为纯十进制数字 ID。限流 Redis 用单机/主从逻辑库（非跨槽 Redis Cluster），避免多 KEY Lua 跨槽报错。全部 13 个 `shoebill:*` 存储 Key 与 2 个 `RTopic` 广播通道如下：

| 用途 | Redis Key 模板 / 通道名 | 类型 | TTL / 过期策略 | 成员或字段说明 |
|---|---|---|---|---|
| 单用户并发租约 | `shoebill:conc:u:{u}:g:{g}:m:{m}` | ZSET | Key 无 TTL；成员 score = 租约到期毫秒 | member = `reqId`；直连写 `now+90000`，队头放行先写 `now+15000` 交接短租约，确认后扩为 90000 |
| 组并发租约 | `shoebill:conc:g:{g}:m:{m}` | ZSET | 同上 | member = `reqId`，与单用户租约成对写入、成对 `ZREM` |
| 全局单用户排队集合 | `shoebill:waiters:u:{u}` | ZSET | Key 无 TTL；成员 score = `deadline_ms + 5000` | member = `reqId`；score 为防宕机泄漏宽限清理时间（超 deadline 再留 5s 供墓碑识别），`ZCARD` 判 `user_queue_limit` |
| 公共容量排队集合 | `shoebill:pub_waiters:g:{g}:m:{m}` | ZSET | Key 无 TTL；成员 score = `deadline_ms + 5000` | member = `reqId`；只放因公共容量不足等待的请求（含个人并发排队后卡在组容量的队头）；`ZCARD == 0` 是直连准入硬条件 |
| 排队票据 Hash | `shoebill:ticket:{reqId}` | HASH | `EXPIRE maxWaitSeconds + 120`（秒） | 字段：`state`（`WAITING`/`GRANTED`/`CANCELLED`/`TIMED_OUT`/`RELEASED`）、`user_id`、`group_id`、`model_id`、`est_tokens`、`enqueued_at_ms`、`deadline_ms`、`ingress_url`、`granted_at_ms` |
| 策略 A 饥饿预留锁 | `shoebill:reserve:g:{g}:m:{m}` | HASH | `PEXPIRE 3000` 物理 TTL + 字段 `expire_at_ms` 双保险 | 字段：`holder_req_id`（当前独占持有人）、`expire_at_ms`（`now_ms + 3000`）；持有人每次处理续期到 `now_ms + 3000` |
| 组 RPM GCRA 时间 | `shoebill:rpm:g:{g}:m:{m}` | STRING | `PX 120000`（120s 无请求自动清理） | 微秒整数 `tat_us`，用 `string.format('%.0f', ...)` 写入严禁科学计数法 |
| 组 TPM 连续桶 | `shoebill:tpm:g:{g}:m:{m}` | HASH | Key 无 TTL | `tokens`（可用余额，6 位小数字符串，允许负数）、`last_refill_ms`（上次回填毫秒） |
| 上游 429 降容状态 | `shoebill:downscale:m:{m}` | HASH | Key 无 TTL | `factor`（缓存展示值）、`anchor_factor`（锚点因子 0.5~1.0）、`last_429_ms`（最近有效 429 毫秒） |
| 用户额度实时 Hash | `shoebill:user_quota:{u}` | HASH | **永不过期**（每次写后 `PERSIST`） | `window_start_ms`、`period_ms`、`quota_limit`（-1 不限）、`quota_used`、`updated_ms` |
| 结算防重守卫 | `shoebill:settle_guard:{reqId}` | STRING | `PX 86400000`（24h） | `SET NX` 原子占位，保证同一请求的 TPM 多退少补只执行一次，即使租约已过期被清 |
| 多实例排队快照（辅助） | `shoebill:inst_queue:{instanceId}` | STRING | `EX 5` | 各实例每 1s 自报非空排队聚合 JSON 供后台汇总；报表 Gauge 另由 2s 任务读 ZSET |
| 模型占比管理锁 | `shoebill:lock:admin:model:{modelId}` | STRING（Redisson `RLock` 结构） | 显式 `3000ms` 租期 | Redisson `RLock` 管理，业务层 `tryLock(500, 3000, MILLISECONDS)` |
| 配置热更新广播通道 | `shoebill:pubsub:config_reload` | Redisson `RTopic`（Pub/Sub 通道，非存储 Key） | 无 TTL、消息不持久化 | 管理端写库并本机刷新后 publish 版本号/时间戳；各实例收到后原子重建配置快照并按需刷新 QPS，30s 全量哈希轮询兜底离线丢失 |
| LiteTopic 活跃广播通道 | `shoebill:pubsub:lite_active` | Redisson `RTopic`（Pub/Sub 通道，非存储 Key） | 无 TTL、消息不持久化 | 实例新订阅或活跃某排队通道时广播 `g:m:u` 标识，各实例收到后做幂等 `subscribeLite` 与活跃集合登记，支撑 `LITE_SELECTIVE` 同步；断线重连后定时对齐全量活跃集合 |
- **两个排队 ZSET 的 score 不存 `enqueued_at_ms` 的原因**：出队顺序由 RocketMQ LiteTopic `q:{groupId}:{modelId}:{userId}` 的单通道 FIFO 保证（消息体自带 `reqId`），ZSET 只承担活跃排队人数与公共排队存在性计数；进程崩溃后未 `ZREM` 的残留成员会因 `score = deadline_ms + 5000` 在 5s 宽限后被脚本开头的 `ZREMRANGEBYSCORE` 自动清掉，杜绝宕机计数泄漏。正常取消/放行立即 `ZREM`，业务零延迟释放。
#### 3.4 写 Lua 前的 4 条公共编码铁律
1. **时间一律取 Redis 服务器时钟**：脚本开头执行 `local t = redis.call('TIME'); local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000); local now_us = now_ms * 1000`（纯本地时钟脚本除外，也不得混用 Java 传入时间与 Redis 时间比较），防多实例时钟漂移误清租约或打乱 GCRA。
2. **大整数与浮点格式化**：微秒时间戳约 `1.77e15` 在 Lua 5.1 double 精确整数范围（`9.007e15`）内，但 `tostring` 可能输出科学计数法，写回 STRING 一律用 `string.format('%.0f', math.floor(val))`；TPM 余额统一 `string.format('%.6f', tokens)`。
3. **返回值绝不出现 `nil` 或 `false` 空洞**：Redis Lua 数组遇到第一个 `nil` 会截断。所有脚本返回**固定长度、固定位置类型**的多值数组，空字符串用 `''` 占位。
4. **先判后改、拒绝绝不推进配额**：GCRA 不满足不更新 `tat_us`；并发/RPM/TPM 任一不满足不写并发 ZSET、不扣 TPM（TPM 懒回填只固化时间自然增长的 token，不算推进配额）；`renew_leases.lua` 必须带 `ZADD ... 'XX'`，只更新已存在成员，绝不复活已释放或已超时清理的请求。
#### 3.5 脚本 1：`acquire_or_enqueue.lua`（直连准入或原子发号入队）
**白话例子**：组有效并发 14、当前 5、公共队列为空、无锁，张三并发 1/5、GCRA 到点、TPM 40,000、预估 5,000 → 原子写 90s 双租约、推进 `tat_us`、扣 TPM 至 35,000，返回 `DIRECT_GRANTED`。若组并发已满而 `ZCARD(waiters:u:501)=3 < 100`，写 `ticket`（`TTL = maxWaitSeconds + 120`）并入队返回 `ENQUEUED`；已排满 100 个则返回 `REJECT_QUEUE_FULL`（Java 映射 HTTP 429 `code="200003"`，不发 MQ）。若 Java 收到 `ENQUEUED` 后发 RocketMQ 抛原始异常，先在 catch 块调 `cancel_ticket.lua` 撤销刚建票据（防「Redis 有队、Broker 无消息」幽灵票据），随后**原样重抛原始异常**交顶层收敛为 503。
```mermaid
flowchart TD
  A["TIME 取时、清过期 ZSET/锁<br/>算降容后 effGroupConc"] --> B{"estTokens > groupTpm（启用时）？"} ; B -->|"是"| R0["返回 REJECT_SINGLE_OVER_TPM"]
  B -->|"否"| D{"无锁且 pubCount=0 且 userWait=0？"} ; D -->|"否"| Q1["记 fail_reason 与是否公共原因"] ; D -->|"是"| E["按序查：个人并发→组并发→GCRA→TPM"]
  E -->|"全过"| G["写双并发 now+90s、推 tat_us、扣 TPM<br/>返回 DIRECT_GRANTED"] ; E -->|"任一未过（记对应原因；GCRA 不动；TPM 仅固化回填）"| Q1 ; Q1 --> F{"userWait < userQueueLimit？"}
  F -->|"否"| RF["返回 REJECT_QUEUE_FULL"] ; F -->|"是"| W["写 ticket=WAITING+TTL、ZADD waiters<br/>公共原因加 pub_waiters → ENQUEUED"]
```
| 契约项 | 定义 |
|---|---|
| **KEYS**（固定 9 个） | `KEYS[1]` 用户并发 ZSET；`KEYS[2]` 组并发 ZSET；`KEYS[3]` `shoebill:waiters:u:{u}`；`KEYS[4]` `shoebill:pub_waiters:g:{g}:m:{m}`；`KEYS[5]` 预留锁 HASH；`KEYS[6]` GCRA STRING；`KEYS[7]` TPM HASH；`KEYS[8]` 降容 HASH；`KEYS[9]` 票据 `shoebill:ticket:{reqId}` |
| **ARGV**（固定 14 个） | `1 reqId`、`2 userId`、`3 groupId`、`4 modelId`、`5 estTokens`、`6 userConcLimit`、`7 totalModelConc`、`8 groupPercent`、`9 groupRpm`（0 不限）、`10 groupTpm`（0 不限）、`11 userQueueLimit`、`12 maxWaitSeconds`、`13 ingressUrl`、`14 handoffReserved`（预留传 `'0'`） |
| **返回**（固定 4 元数组 `{code, arg2, arg3, arg4}`） | 直连 `{'DIRECT_GRANTED', 'none', 0, effGroupConc}`；入队 `{'ENQUEUED', triggerCondition, 0, effGroupConc}`；队满 `{'REJECT_QUEUE_FULL', 'user_queue_full', 0, triggerCondition}`（内部元组值，对外映射 `"200003"`）；超 TPM `{'REJECT_SINGLE_OVER_TPM', 'single_request_over_tpm', 0, 'group_tpm_full'}`（对外映射 `"200002"`） |
> 写 `pub_waiters` 精确口径：拒绝原因为 `group_concurrency_full`/`group_rpm_full`/`group_tpm_full`，或当时 `pubCount > 0`、有活跃预留锁时写入；纯粹因个人并发满（`user_concurrency_limit` 且 `pubCount == 0` 且无锁）只写 `waiters:u:{u}`，不挡同组其他用户直连。此类个人队头后续在 `grant_queued.lua` 卡到组容量时会补写进 `pub_waiters`。
```lua
-- acquire_or_enqueue.lua
local function current_factor(key, now_ms)
  local d = redis.call('HMGET', key, 'anchor_factor', 'last_429_ms')
  local anchor = tonumber(d[1] or '') or 1.0
  local last429 = tonumber(d[2] or '') or 0
  local f = anchor
  local quiet = now_ms - last429
  if last429 > 0 and quiet > 60000 then
    f = math.min(1.0, anchor + 0.1 * (quiet - 60000) / 60000.0)
  end
  return f
end
local function refill_tpm(key, now_ms, group_tpm)
  if group_tpm <= 0 then return 0 end
  local h = redis.call('HMGET', key, 'tokens', 'last_refill_ms')
  local tokens = tonumber(h[1] or '')
  local last_ms = tonumber(h[2] or '')
  if tokens == nil or last_ms == nil then
    return group_tpm
  end
  local elapsed = math.max(0, now_ms - last_ms)
  return math.min(group_tpm, tokens + elapsed * group_tpm / 60000.0)
end
local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local now_us = now_ms * 1000
local req_id = ARGV[1]
local user_id = ARGV[2]
local group_id = ARGV[3]
local model_id = ARGV[4]
local est_tokens = tonumber(ARGV[5])
local user_conc_limit = tonumber(ARGV[6])
local total_conc = tonumber(ARGV[7])
local group_pct = tonumber(ARGV[8])
local group_rpm = tonumber(ARGV[9])
local group_tpm = tonumber(ARGV[10])
local user_queue_limit = tonumber(ARGV[11])
local max_wait_sec = tonumber(ARGV[12])
local ingress_url = ARGV[13]
-- 1. 清理过期并发租约与过期排队记录（score = deadline_ms + 5000 已过宽限期）
redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now_ms)
redis.call('ZREMRANGEBYSCORE', KEYS[2], '-inf', now_ms)
redis.call('ZREMRANGEBYSCORE', KEYS[3], '-inf', now_ms)
redis.call('ZREMRANGEBYSCORE', KEYS[4], '-inf', now_ms)
-- 2. 检查预留锁（过期顺手 DEL）
local rh = redis.call('HMGET', KEYS[5], 'holder_req_id', 'expire_at_ms')
local r_holder = rh[1]
local r_exp = tonumber(rh[2] or '')
if r_holder == false or r_exp == nil or r_exp <= now_ms then
  redis.call('DEL', KEYS[5])
  r_holder = nil
end
-- 3. 组实时有效并发
local factor = current_factor(KEYS[8], now_ms)
local eff_model_conc = math.max(1, math.floor(total_conc * factor))
local eff_group_conc = math.max(1, math.ceil(eff_model_conc * group_pct / 100.0))
-- 4. 单次预估超整分钟 TPM：连排队的资格都没有，直接拒
if group_tpm > 0 and est_tokens > group_tpm then
  return { 'REJECT_SINGLE_OVER_TPM', 'single_request_over_tpm', 0, 'group_tpm_full' }
end
local user_conc = redis.call('ZCARD', KEYS[1])
local group_conc = redis.call('ZCARD', KEYS[2])
local pub_count = redis.call('ZCARD', KEYS[4])
local user_wait_count = redis.call('ZCARD', KEYS[3])
-- 5. 直连候选：无预留锁、无公共排队者、自己也没在排队
local fail_reason = nil
local is_public_cause = false
if r_holder ~= nil or pub_count > 0 or user_wait_count > 0 then
  if user_wait_count > 0 then
    fail_reason = 'user_already_queued'
  else
    fail_reason = 'instance_public_queued'
  end
  is_public_cause = true
else
  -- 严格按「单用户并发 -> 组并发 -> GCRA RPM -> 连续 TPM」顺序判定
  if user_conc >= user_conc_limit then
    fail_reason = 'user_concurrency_limit'
    is_public_cause = false
  elseif group_conc >= eff_group_conc then
    fail_reason = 'group_concurrency_full'
    is_public_cause = true
  else
    local rpm_ok = true
    local interval_us = 0
    local tat_us = now_us
    local sched_us = now_us
    if group_rpm > 0 then
      interval_us = 60000000.0 / group_rpm
      local cur_tat = tonumber(redis.call('GET', KEYS[6]) or '') or now_us
      tat_us = cur_tat
      sched_us = math.max(tat_us, now_us)
      if sched_us > now_us then
        rpm_ok = false
      end
    end
    if not rpm_ok then
      fail_reason = 'group_rpm_full'
      is_public_cause = true
    else
      local tpm_ok = true
      local tpm_tokens = group_tpm
      if group_tpm > 0 then
        tpm_tokens = refill_tpm(KEYS[7], now_ms, group_tpm)
        -- 固化已流逝时间的自然回填，不预扣
        redis.call('HSET', KEYS[7], 'tokens', string.format('%.6f', tpm_tokens),
                   'last_refill_ms', string.format('%.0f', now_ms))
        if tpm_tokens < est_tokens then
          tpm_ok = false
        end
      end
      if not tpm_ok then
        fail_reason = 'group_tpm_full'
        is_public_cause = true
      else
        -- 全部满足：原子落写直连副作用
        local expire_ms = now_ms + 90000
        redis.call('ZADD', KEYS[1], expire_ms, req_id)
        redis.call('ZADD', KEYS[2], expire_ms, req_id)
        if group_rpm > 0 then
          redis.call('SET', KEYS[6], string.format('%.0f', math.floor(sched_us + interval_us)), 'PX', 120000)
        end
        if group_tpm > 0 then
          redis.call('HSET', KEYS[7], 'tokens', string.format('%.6f', tpm_tokens - est_tokens),
                     'last_refill_ms', string.format('%.0f', now_ms))
        end
        return { 'DIRECT_GRANTED', 'none', 0, eff_group_conc }
      end
    end
  end
end
-- 6. 需要入队：先查全局单用户排队上限
if user_wait_count >= user_queue_limit then
  return { 'REJECT_QUEUE_FULL', 'user_queue_full', 0, fail_reason }
end
local deadline_ms = now_ms + max_wait_sec * 1000
local z_score = deadline_ms + 5000
local ticket_ttl_sec = math.ceil(max_wait_sec) + 120
redis.call('HMSET', KEYS[9],
  'state', 'WAITING',
  'user_id', user_id,
  'group_id', group_id,
  'model_id', model_id,
  'est_tokens', string.format('%.0f', est_tokens),
  'enqueued_at_ms', string.format('%.0f', now_ms),
  'deadline_ms', string.format('%.0f', deadline_ms),
  'ingress_url', ingress_url
)
redis.call('EXPIRE', KEYS[9], ticket_ttl_sec)
redis.call('ZADD', KEYS[3], z_score, req_id)
if is_public_cause then
  redis.call('ZADD', KEYS[4], z_score, req_id)
end
return { 'ENQUEUED', fail_reason, 0, eff_group_conc }
```
#### 3.6 脚本 2：`grant_queued.lua`（消费队头原子放行 + 策略 A 严格独占饥饿保护）
**两条场景规则**：① 张三单用户并发满（2/2）排在队头 → 脚本**先查个人并发**，直接返回 `SUSPEND_USER_CONC` 挂起 **300ms**，连预留锁都不查、更不创建 `reserve`，李四其他队列正常放行零株连。② 组公共容量不足时李四小请求只排 3s → 普通挂起 **250ms**；队头王五已排 **10.2s**（超默认 `starvation_threshold_ms=10,000`）且无他人锁 → 原子写 `reserve`（`holder=王五reqId`、`expire_at_ms=now+3000`、物理 TTL 3s），返回 **100ms** 持有人短挂起；接下来他人消息全部得 `SUSPEND_RESERVED` 挂起 **200ms** 让路，王五每 100ms 重试续锁 3s，容量够了即拿 `GRANTED` 并删锁，取消/超时也当场 `DEL` 锁恢复公平。
**两条铁律**：① **墓碑幂等**：ticket 不存在或 `state != 'WAITING'` 时顺手清 ZSET 与自身锁，返回 `DROP_ACK`，消费者直接 `ConsumeResult.SUCCESS` 丢弃绝不重试。② **15s 交接短租约**：放行只写 `now_ms + 15000`，须接入实例 A 的 `/internal/ratelimiter/grant` 确认 CAS 接手存活后才扩为 90s。消费者收到 `EXPIRED_ACK` 时，非流式返回 HTTP 429 `code="200004"`，已发 200 头的流式发 `"200004"` 错误帧后关流。
```mermaid
flowchart TD
  S["消费队头读 ticket"] --> T{"state == WAITING？"} ; T -->|"否"| DA["清 ZSET 与自身锁 → DROP_ACK"] ; T -->|"是"| D{"now_ms >= deadline_ms？"}
  D -->|"是"| EX["置 TIMED_OUT 清排队与自身锁 → EXPIRED_ACK"] ; D -->|"否"| UC{"先查个人并发 < 上限？"} ; UC -->|"否"| SU["SUSPEND_USER_CONC 300ms（绝不碰组锁）"] ; UC -->|"是"| RS{"预留锁校验"}
  RS -->|"他人锁"| SR["SUSPEND_RESERVED 200ms 让路"] ; RS -->|"无锁或本人"| RN["本人锁续 3s，查组并发/GCRA/TPM"] ; RN --> GC{"组容量全过？"}
  GC -->|"全过"| G["置 GRANTED、清排队/锁、写 15s 短租约<br/>推 RPM 扣 TPM → GRANTED + ingress_url"] ; GC -->|"不足：补入 pub_waiters"| SC{"达饥饿阈值且无锁？"}
  SC -->|"是"| NW["写本人 3s reserve → SUSPEND_GROUP_CAP（100ms,1）"] ; SC -->|"否"| OG["SUSPEND_GROUP_CAP（本人锁 100ms,1；否则 250ms,0）"]
```
| 契约项 | 定义 |
|---|---|
| **KEYS**（固定 9 个） | `KEYS[1]` 票据 `shoebill:ticket:{reqId}`；`KEYS[2]` 用户并发 ZSET；`KEYS[3]` 组并发 ZSET；`KEYS[4]` `waiters:u`；`KEYS[5]` `pub_waiters`；`KEYS[6]` `reserve`；`KEYS[7]` GCRA RPM STRING；`KEYS[8]` TPM HASH；`KEYS[9]` 降容 HASH |
| **ARGV**（固定 8 个） | `1 reqId`、`2 userConcLimit`、`3 totalModelConc`、`4 groupPercent`、`5 groupRpm`（0 不限）、`6 groupTpm`（0 不限）、`7 starvationThresholdMs`（默认 `10000`）、`8 handoffLeaseMs`（固定 `15000`） |
| **返回**（固定 4 元 `{code, text, num1, num2}`） | `DROP_ACK`/`EXPIRED_ACK` → 消费者 `SUCCESS`；`SUSPEND_USER_CONC`（`num1=300`）、`SUSPEND_RESERVED`（`num1=200`）→ Java 转 `ConsumeResultSuspend.of(Duration.ofMillis(num1))`；`SUSPEND_GROUP_CAP`（`text` 为组原因，`num1=100,num2=1` 持有人或 `num1=250,num2=0` 普通）；`GRANTED`（`text=ingress_url`、`num1=now_ms`、`num2=15000`）
```lua
-- grant_queued.lua
local function current_factor(key, now_ms)
  local d = redis.call('HMGET', key, 'anchor_factor', 'last_429_ms')
  local anchor = tonumber(d[1] or '') or 1.0
  local last429 = tonumber(d[2] or '') or 0
  local f = anchor
  local quiet = now_ms - last429
  if last429 > 0 and quiet > 60000 then
    f = math.min(1.0, anchor + 0.1 * (quiet - 60000) / 60000.0)
  end
  return f
end
local function refill_tpm(key, now_ms, group_tpm)
  if group_tpm <= 0 then return 0 end
  local h = redis.call('HMGET', key, 'tokens', 'last_refill_ms')
  local tokens = tonumber(h[1] or '')
  local last_ms = tonumber(h[2] or '')
  if tokens == nil or last_ms == nil then
    return group_tpm
  end
  local elapsed = math.max(0, now_ms - last_ms)
  return math.min(group_tpm, tokens + elapsed * group_tpm / 60000.0)
end
local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local now_us = now_ms * 1000
local req_id = ARGV[1]
local user_conc_limit = tonumber(ARGV[2])
local total_conc = tonumber(ARGV[3])
local group_pct = tonumber(ARGV[4])
local group_rpm = tonumber(ARGV[5])
local group_tpm = tonumber(ARGV[6])
local starvation_ms = tonumber(ARGV[7])
local handoff_lease_ms = tonumber(ARGV[8])
local th = redis.call('HMGET', KEYS[1], 'state', 'enqueued_at_ms', 'deadline_ms', 'est_tokens', 'ingress_url')
local state = th[1]
-- 1. 幂等清理：票据不存在或已不是 WAITING
if state ~= 'WAITING' then
  redis.call('ZREM', KEYS[4], req_id)
  redis.call('ZREM', KEYS[5], req_id)
  local cur_holder = redis.call('HGET', KEYS[6], 'holder_req_id')
  if cur_holder == req_id then
    redis.call('DEL', KEYS[6])
  end
  return { 'DROP_ACK', '', 0, 0 }
end
local enqueued_at_ms = tonumber(th[2] or '0')
local deadline_ms = tonumber(th[3] or '0')
local est_tokens = tonumber(th[4] or '0')
local ingress_url = th[5] or ''
-- 2. 排队超时原子作废
if now_ms >= deadline_ms then
  redis.call('HSET', KEYS[1], 'state', 'TIMED_OUT')
  redis.call('ZREM', KEYS[4], req_id)
  redis.call('ZREM', KEYS[5], req_id)
  local cur_holder = redis.call('HGET', KEYS[6], 'holder_req_id')
  if cur_holder == req_id then
    redis.call('DEL', KEYS[6])
  end
  return { 'EXPIRED_ACK', '', 0, 0 }
end
-- 3. 清理过期并发租约后，【先查单用户并发】（关键：在个人并发检查前绝不触碰组级预留锁）
redis.call('ZREMRANGEBYSCORE', KEYS[2], '-inf', now_ms)
redis.call('ZREMRANGEBYSCORE', KEYS[3], '-inf', now_ms)
local u_conc = redis.call('ZCARD', KEYS[2])
if u_conc >= user_conc_limit then
  return { 'SUSPEND_USER_CONC', 'user_concurrency_limit', 300, 0 }
end
-- 4. 检查策略 A 饥饿预留锁
local rh = redis.call('HMGET', KEYS[6], 'holder_req_id', 'expire_at_ms')
local holder = rh[1]
local hexp = tonumber(rh[2] or '')
if holder == false or hexp == nil or hexp <= now_ms then
  redis.call('DEL', KEYS[6])
  holder = nil
end
if holder ~= nil and holder ~= req_id then
  return { 'SUSPEND_RESERVED', holder, 200, 0 }
elseif holder == req_id then
  local next_exp = now_ms + 3000
  redis.call('HSET', KEYS[6], 'expire_at_ms', string.format('%.0f', next_exp))
  redis.call('PEXPIRE', KEYS[6], 3000)
end
-- 5. 组公共容量三项检查（全过之前绝不扣减）
local factor = current_factor(KEYS[9], now_ms)
local eff_model_conc = math.max(1, math.floor(total_conc * factor))
local eff_group_conc = math.max(1, math.ceil(eff_model_conc * group_pct / 100.0))
local g_conc = redis.call('ZCARD', KEYS[3])
local group_fail = nil
local interval_us = 0
local sched_us = now_us
local tpm_tokens = group_tpm
if g_conc >= eff_group_conc then
  group_fail = 'group_concurrency_full'
else
  if group_rpm > 0 then
    interval_us = 60000000.0 / group_rpm
    local tat_us = tonumber(redis.call('GET', KEYS[7]) or '') or now_us
    sched_us = math.max(tat_us, now_us)
    if sched_us > now_us then
      group_fail = 'group_rpm_full'
    end
  end
  if group_fail == nil and group_tpm > 0 then
    tpm_tokens = refill_tpm(KEYS[8], now_ms, group_tpm)
    redis.call('HSET', KEYS[8], 'tokens', string.format('%.6f', tpm_tokens),
               'last_refill_ms', string.format('%.0f', now_ms))
    if tpm_tokens < est_tokens then
      group_fail = 'group_tpm_full'
    end
  end
end
-- 6. 组容量不足：尝试策略 A 饥饿保护，否则普通短挂起
if group_fail ~= nil then
  local z_score = deadline_ms + 5000
  -- 从个人并发排队升级为组公共容量等待时，加入公共集合防新请求插队
  redis.call('ZADD', KEYS[5], z_score, req_id)
  if (now_ms - enqueued_at_ms) >= starvation_ms and holder == nil then
    local next_exp = now_ms + 3000
    redis.call('HMSET', KEYS[6],
      'holder_req_id', req_id,
      'expire_at_ms', string.format('%.0f', next_exp)
    )
    redis.call('PEXPIRE', KEYS[6], 3000)
    return { 'SUSPEND_GROUP_CAP', group_fail, 100, 1 }
  end
  if holder == req_id then
    return { 'SUSPEND_GROUP_CAP', group_fail, 100, 1 }
  end
  return { 'SUSPEND_GROUP_CAP', group_fail, 250, 0 }
end
-- 7. 全过：原子写 GRANTED + 15s 交接短租约 + 推进 GCRA + 预扣 TPM
local handoff_expire = now_ms + handoff_lease_ms
redis.call('HSET', KEYS[1],
  'state', 'GRANTED',
  'granted_at_ms', string.format('%.0f', now_ms)
)
redis.call('ZREM', KEYS[4], req_id)
redis.call('ZREM', KEYS[5], req_id)
if holder == req_id then
  redis.call('DEL', KEYS[6])
end
redis.call('ZADD', KEYS[2], handoff_expire, req_id)
redis.call('ZADD', KEYS[3], handoff_expire, req_id)
if group_rpm > 0 then
  redis.call('SET', KEYS[7], string.format('%.0f', math.floor(sched_us + interval_us)), 'PX', 120000)
end
if group_tpm > 0 then
  redis.call('HSET', KEYS[8], 'tokens', string.format('%.6f', tpm_tokens - est_tokens),
             'last_refill_ms', string.format('%.0f', now_ms))
end
return { 'GRANTED', ingress_url, math.floor(now_ms), handoff_lease_ms }
```
#### 3.7 脚本 3：`cancel_ticket.lua`（排队取消 / 排队超时原子作废）
**白话例子**：张三排了 4.8s 点「停止生成」，SSE 心跳写失败或 `onError` 触发调本脚本传 `targetState='CANCELLED'`：若 `state == 'WAITING'`，原子置 `CANCELLED`、从 `waiters` 与 `pub_waiters` 移除、若本人持锁当场 `DEL`，返回 `CANCELLED_IN_QUEUE`；Broker 残留旧消息之后再被投递，`grant_queued.lua` 见非 `WAITING` 直接 `DROP_ACK`。排满 `max_wait_seconds` 传 `'TIMED_OUT'` 同理，随后按流式/非流式发 `"200004"` 排队超时错误。**竞态安全**：若脚本读到已是 `'GRANTED'`，绝不 `ZREM` 并发租约也不退 TPM，返回 `ALREADY_GRANTED`；接入实例本地已置取消/超时则在 `/internal/ratelimiter/grant` 回调或取消分支走 `release_and_settle.lua` 收尾，不漏释放已授予租约。
```mermaid
flowchart TD
  A["进入 cancel_ticket"] --> B{"ticket.state == WAITING？"} ; B -->|"是"| C["HSET state=targetState<br/>ZREM 两个排队 ZSET"] ; C --> D{"reserve 持有人 == reqId？"}
  D -->|"是"| E["DEL reserve"] ; D -->|"否"| F["不动他人锁"] ; E --> G["返回 CANCELLED_IN_QUEUE"] ; F --> G ; B -->|"否"| H["不动并发/TPM（MISSING 清残留排队）<br/>返回 ALREADY_GRANTED + 当前态"]
```
| 契约项 | 定义 |
|---|---|
| **KEYS**（4 个） | `KEYS[1]` `shoebill:ticket:{reqId}`；`KEYS[2]` `shoebill:waiters:u:{u}`；`KEYS[3]` `shoebill:pub_waiters:g:{g}:m:{m}`；`KEYS[4]` `shoebill:reserve:g:{g}:m:{m}` |
| **ARGV**（2 个） | `ARGV[1] = reqId`，`ARGV[2] = targetState`（只接受 `'CANCELLED'` 或 `'TIMED_OUT'`，其他非法值脚本兜底归一为 `'CANCELLED'`） |
| **返回**（固定 2 元数组） | `{'CANCELLED_IN_QUEUE', targetState}` 或 `{'ALREADY_GRANTED', currentStateOrMissing}` |
```lua
-- cancel_ticket.lua
local req_id = ARGV[1]
local target_state = ARGV[2]
if target_state ~= 'CANCELLED' and target_state ~= 'TIMED_OUT' then
  target_state = 'CANCELLED'
end
local state = redis.call('HGET', KEYS[1], 'state')
if state == 'WAITING' then
  redis.call('HSET', KEYS[1], 'state', target_state)
  redis.call('ZREM', KEYS[2], req_id)
  redis.call('ZREM', KEYS[3], req_id)
  local holder = redis.call('HGET', KEYS[4], 'holder_req_id')
  if holder == req_id then
    redis.call('DEL', KEYS[4])
  end
  return { 'CANCELLED_IN_QUEUE', target_state }
end
-- 票据已不存在时也幂等清一下可能残留的 ZSET 成员，但不碰并发租约
if state == false then
  redis.call('ZREM', KEYS[2], req_id)
  redis.call('ZREM', KEYS[3], req_id)
  return { 'ALREADY_GRANTED', 'MISSING' }
end
return { 'ALREADY_GRANTED', tostring(state) }
```
#### 3.8 脚本 4：`release_and_settle.lua`（正常完成 / 执行取消 / 回程失败回滚：释放并发 + TPM 多退少补）
**白话例子**：① **多退**：放行预扣 5,000 后桶剩 35,000，结束权威 `actualTokens=1,420`，先自然回填（假设 +3,000 → 38,000）再加差额 `5,000-1,420=3,580` 并封顶 `groupTpm` → **41,580**，同时双并发 ZSET 各 `ZREM` R1。② **少补**：预估 5,000 实际用 6,000，差额 `-1,000`，桶只剩 500 也允许扣成 **-500**，后续请求按缺口自然回补。③ **回程失败全额退**：B 写 15s 短租约并预扣 5,000 后，回程调 A 返回 `410 Gone` 或连接失败，B 立即传 `actualTokens=0` 调本脚本：并发 `ZCARD` 当场 -1、5,000 全退；A 之后迟到的 30s 心跳因 `renew_leases.lua` 用 `ZADD XX` **无法复活已删租约**。④ **防重幂等**：`SET settle_guard 1 NX PX 86400000` 一次性占位（而非只看 `ZREM` 返回值），超时定时器与流结束回调撞车只生效第一次，重复调用返回 `releasedFlag=0` 绝不双退。
```mermaid
flowchart TD
  A["调 release_and_settle"] --> B{"SET settle_guard NX PX 86400000 成功？"} ; B -->|"否"| ID["返回 {0, 当前余额} 不重复退"] ; B -->|"是"| Z["ZREM 双并发，ticket 置 RELEASED"]
  Z --> C{"groupTpm > 0？"} ; C -->|"否"| N["不动 TPM"] ; C -->|"是"| R["回填后加 (est-actual) 封顶 groupTpm<br/>写回 6 位小数 tokens 与时间"] ; R --> OK["返回 {1, tokensAfterStr}"]
  N --> OK
```
| 契约项 | 定义 |
|---|---|
| **KEYS**（5 个） | `KEYS[1]` 用户并发 ZSET；`KEYS[2]` 组并发 ZSET；`KEYS[3]` 组 TPM HASH；`KEYS[4]` `shoebill:settle_guard:{reqId}`；`KEYS[5]` `shoebill:ticket:{reqId}` |
| **ARGV**（4 个） | `ARGV[1]=reqId`、`ARGV[2]=groupTpm`（0 不限）、`ARGV[3]=estTokens`、`ARGV[4]=actualTokens`（回程失败/未发到上游传 `0`；上游已收输入但取消零输出免扣场景传输入预估 token） |
| **返回**（固定 2 元数组） | `{ releasedFlag(0/1), tokensAfterStr(6 位小数字符串) }` |
```lua
-- release_and_settle.lua
local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local req_id = ARGV[1]
local group_tpm = tonumber(ARGV[2])
local est_tokens = tonumber(ARGV[3])
local actual_tokens = tonumber(ARGV[4])
local got = redis.call('SET', KEYS[4], '1', 'NX', 'PX', 86400000)
if not got then
  local cur = tonumber(redis.call('HGET', KEYS[3], 'tokens') or '') or 0
  return { 0, string.format('%.6f', cur) }
end
redis.call('ZREM', KEYS[1], req_id)
redis.call('ZREM', KEYS[2], req_id)
if redis.call('EXISTS', KEYS[5]) == 1 then
  redis.call('HSET', KEYS[5], 'state', 'RELEASED')
end
local after = 0
if group_tpm > 0 then
  local h = redis.call('HMGET', KEYS[3], 'tokens', 'last_refill_ms')
  local tokens = tonumber(h[1] or '')
  local last_ms = tonumber(h[2] or '')
  if tokens == nil or last_ms == nil then
    tokens = group_tpm
  else
    local elapsed = math.max(0, now_ms - last_ms)
    tokens = math.min(group_tpm, tokens + elapsed * group_tpm / 60000.0)
  end
  after = math.min(group_tpm, tokens + (est_tokens - actual_tokens))
  redis.call('HSET', KEYS[3],
    'tokens', string.format('%.6f', after),
    'last_refill_ms', string.format('%.0f', now_ms)
  )
end
return { 1, string.format('%.6f', after) }
```
#### 3.9 脚本 5：`renew_leases.lua`（交接确认扩租 + 30s 心跳续租）
**白话例子**：`grant_queued.lua` 写的 15s 短租约，在 A 收到 `/internal/ratelimiter/grant` 并 CAS 接手成功后立即调本脚本（`leaseTtlMs=90000`）扩成 `now+90,000ms`。若 R1 已正常 `release_and_settle` 从 ZSET 删除，迟到的旧心跳包执行 `ZADD XX CH` 发现成员不存在直接跳过、**绝不重插复活**；`CH` 返回真实修改的成员对数供 Java 核对丢租告警。
```mermaid
flowchart LR
  H["每 30s 心跳或接手扩租<br/>收集 activeFormalLeases（含 Detach）"] --> K["按 ZSET 去重 KEYS，ARGV 传 ttl 与 (keyIdx,reqId)"] ; K --> L["ZADD KEYS[keyIdx] XX CH now+ttl reqId"]
  L --> R["返回真实更新对数 renewedPairsCount"]
```
| 契约项 | 定义 |
|---|---|
| **KEYS**（可变 N 个） | 本批涉及的用户并发 ZSET 与组并发 ZSET 去重列表（每批最多 500 对租约关系） |
| **ARGV** | `ARGV[1] = leaseTtlMs`（正式租约 `90000`）；自 `ARGV[2]` 起每 2 个一组 `(keyIdxStr, requestId)` |
| **返回**（单整数） | `renewedPairsCount`（真实更新成员对数，一对租约对应用户/组两个 ZSET，健康期望值 `2 × activeLeaseCount`） |
```lua
-- renew_leases.lua
local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local ttl_ms = tonumber(ARGV[1]) or 90000
local expire_ms = now_ms + ttl_ms
local renewed = 0
local i = 2
while i <= #ARGV do
  local key_idx = tonumber(ARGV[i])
  local req_id = ARGV[i + 1]
  if key_idx ~= nil and req_id ~= nil then
    renewed = renewed + redis.call('ZADD', KEYS[key_idx], 'XX', 'CH', expire_ms, req_id)
  end
  i = i + 2
end
return renewed
```
**`LeaseHeartbeat` 规格（放 `ratelimiter` 内，不碰 Servlet）**：内部维护 `ConcurrentHashMap<String, LeaseHandle> activeFormalLeases`（键 `requestId`），A 直连放行或确认接手时 `put`，`releaseAndSettle` 成功或 Detach 完成结算时 `remove`；**Detach 后台续读期间租约绝不能移出 Map**，否则 90s 租约先于流结束过期。用 `ScheduledExecutorService.scheduleAtFixedRate` 每 30s 对快照归组（≤500 对/批）调脚本；单次 500ms 超时仅打内部 `warn` 下轮再试（30s 间隔对 90s TTL 有 3 倍余量），不抛给业务线程。
#### 3.10 脚本 6：`record_upstream_429.lua`（2s 冷却、×0.8 降容、60s 无 429 后惰性线性恢复）
**白话例子**：模型总并发 20、初始 `factor=1.0`：`0s` 首个上游 429 → `max(0.5, 1.0×0.8)=0.8`，记 `anchor_factor=0.8`、`last_429_ms=now`；`0.5s`、`1.9s` 密集 429 距上次有效 429 不足 **2s 冷却期**，保持 `0.8` 不再乘；`2.3s` 再 429 → `0.64`，`5s` 再 429 → `0.512`，最低不低于 **`0.5`**。从最后有效 429 静默 **60s** 期间停在 `anchor_factor`，满 60s 后按 `(quietMs-60000)/60000 × 0.1` 每分钟恢复 10% 直至 `1.0`（如锚点 0.64 时再过 60s 到 0.74，约 216s 爬回 1.0，纯惰性计算无定时广播）。
```mermaid
flowchart TD
  A["上游 429 调脚本读 Hash"] --> B["算惰性恢复 curFactor"] ; B --> C{"距 last_429 < 2000ms 冷却？"} ; C -->|"是"| CD["仅刷缓存 factor，changed=0"]
  C -->|"否"| UP["newFactor=max(0.5, cur*0.8)<br/>写 anchor/factor/last_429，changed=1"] ; CD --> G["统一折算组有效并发 max(1, ceil(max(1,floor(total*f))*pct/100))"] ; UP --> G
```
| 契约项 | 定义 |
|---|---|
| **KEYS**（1 个） | `KEYS[1] = shoebill:downscale:m:{m}` |
| **ARGV**（6 个，传 `'0'` 用默认） | `cooldownMs`（默认 `2000`）、`factorStep`（默认 `0.8`）、`minFactor`（默认 `0.5`）、`recoverAfterMs`（默认 `60000`）、`recoverStep`（默认 `0.1`）、`reserved`（传 `'0'`） |
| **返回**（固定 3 元数组） | `{ factorStr(6 位小数), changed(0/1), nextAllowedDownscaleAtMs }` |
```lua
-- record_upstream_429.lua
local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local cooldown_ms = tonumber(ARGV[1]); if not cooldown_ms or cooldown_ms <= 0 then cooldown_ms = 2000 end
local step = tonumber(ARGV[2]); if not step or step <= 0 then step = 0.8 end
local min_factor = tonumber(ARGV[3]); if not min_factor or min_factor <= 0 then min_factor = 0.5 end
local recover_after_ms = tonumber(ARGV[4]); if not recover_after_ms or recover_after_ms <= 0 then recover_after_ms = 60000 end
local recover_step = tonumber(ARGV[5]); if not recover_step or recover_step <= 0 then recover_step = 0.1 end
local d = redis.call('HMGET', KEYS[1], 'anchor_factor', 'last_429_ms')
local anchor = tonumber(d[1] or '') or 1.0
local last429 = tonumber(d[2] or '') or 0
local cur = anchor
if last429 > 0 and (now_ms - last429) > recover_after_ms then
  cur = math.min(1.0, anchor + recover_step * (now_ms - last429 - recover_after_ms) / 60000.0)
end
if last429 > 0 and (now_ms - last429) < cooldown_ms then
  redis.call('HSET', KEYS[1], 'factor', string.format('%.6f', cur))
  return { string.format('%.6f', cur), 0, math.floor(last429 + cooldown_ms) }
end
local new_factor = math.max(min_factor, cur * step)
redis.call('HSET', KEYS[1],
  'anchor_factor', string.format('%.6f', new_factor),
  'factor', string.format('%.6f', new_factor),
  'last_429_ms', string.format('%.0f', now_ms)
)
return { string.format('%.6f', new_factor), 1, math.floor(now_ms + cooldown_ms) }
```
> **并发 Gauge 读取细节**：每 2s 容量同步任务若只读缓存字段 `factor`，60s 静默恢复期它尚未被新请求刷新。因此同步任务读 `anchor_factor` 与 `last_429_ms` 后在 Java 用同一 `currentFactor(anchor, last429, nowMs)` 公式实时计算（或跑一段只读脚本），保证 `shoebill_model_available_concurrency` Gauge 平滑上升而非按请求跳格。
#### 3.11 脚本 7：`quota_check_and_inc.lua`（额度固定窗口原子顺延、预检与完成后实扣）
**白话例子**：张三额度 **1,000,000 token / 5h**，窗口 `10:00:00` 起、已用 `20,000`，当前 `12:00:00`：`mode='check'`、`tokens=estTokens=5,000` 预检返回 `okFlag=1`、`maxAvailable=980,000`、`resetMs` 对应 `15:00:00`，**`quota_used` 仍为 20,000 不预扣**（两并发同看剩 1,000 都过属 PRD 接受的少量超用）。完成后实际消耗 1,420 走 `mode='deduct'`、`tokens=1420` → `HINCRBY quota_used 1420` 得 `21,420` 并 `PERSIST`。若下次请求在 `15:02:10` 已跨点：`nowMs >= windowStartMs + periodMs` 时算 `k = floor((now-start)/period)`，一步把 `window_start_ms` 顺延至当前窗口并清零 `used`，跨多个空周期也绝不逐格循环。
```mermaid
flowchart TD
  A["进入 quota_check_and_inc"] --> B{"Hash 不存在或 mode==reset？"} ; B -->|"是"| C["HSET 初值/重置值并 PERSIST"] ; C --> D{"mode==reset？"} ; D -->|"是"| RR["返回 1 与新窗口信息"]
  D -->|"否"| E{"now >= start+period？"} ; B -->|"否"| E ; E -->|"是"| F["k=floor((now-start)/period)<br/>start+=k*period，used=0"] ; E -->|"否"| H["按 mode 分支"] ; F --> H
  H -->|"check"| J["判 limit==-1 或 limit-used>=tokens<br/>写回窗口不扣 used，返回 okFlag"]
  H -->|"deduct"| K["HINCRBY used tokens 并写回窗口 PERSIST<br/>返回 1、usedAfter、maxAvailable、start、resetMs"]
```
| 契约项 | 定义 |
|---|---|
| **KEYS**（1 个） | `KEYS[1] = shoebill:user_quota:{userId}` |
| **ARGV**（6 个） | `1 mode`（`'check'`/`'deduct'`/`'reset'`）、`2 quotaLimit`（`-1` 不限）、`3 periodMs`（5h=`18000000`、1w=`604800000`、1m=`2592000000`）、`4 initWindowStartMs`、`5 initUsed`、`6 tokens`（check 传 `estTokens`、deduct 传实扣 token、reset 传 `0`） |
| **返回**（固定 6 元整数数组） | `{ okFlag(1/0), quotaLimit, usedAfter, maxAvailable, windowStartMs, resetMs }`；不限额度 `maxAvailable=-1`、`resetMs=-1`，有周期时 `resetMs = windowStartMs + periodMs` |
```lua
-- quota_check_and_inc.lua
local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local mode = ARGV[1]
local limit = tonumber(ARGV[2]) or -1
local period_ms = tonumber(ARGV[3]) or 0
local init_start = tonumber(ARGV[4]) or now_ms
local init_used = tonumber(ARGV[5]) or 0
local tokens = tonumber(ARGV[6]) or 0
local function read_hash()
  local h = redis.call('HMGET', KEYS[1], 'window_start_ms', 'quota_limit', 'period_ms', 'quota_used')
  return tonumber(h[1] or '') or init_start,
         tonumber(h[2] or '') or limit,
         tonumber(h[3] or '') or period_ms,
         tonumber(h[4] or '') or 0
end
if redis.call('EXISTS', KEYS[1]) == 0 or mode == 'reset' then
  local start_ms = init_start
  local used = init_used
  redis.call('HMSET', KEYS[1],
    'window_start_ms', string.format('%.0f', start_ms),
    'quota_limit', string.format('%.0f', limit),
    'period_ms', string.format('%.0f', period_ms),
    'quota_used', string.format('%.0f', used),
    'updated_ms', string.format('%.0f', now_ms)
  )
  redis.call('PERSIST', KEYS[1])
  if mode == 'reset' then
    local max_av = limit == -1 and -1 or math.max(0, limit - used)
    local reset_ms = period_ms > 0 and (start_ms + period_ms) or -1
    return { 1, limit, used, max_av, math.floor(start_ms), math.floor(reset_ms) }
  end
end
local start_ms, cur_limit, cur_period, used = read_hash()
if period_ms > 0 then cur_period = period_ms end
if cur_limit ~= limit and mode ~= 'check' then cur_limit = limit end
if cur_period > 0 and now_ms >= start_ms + cur_period then
  local k = math.floor((now_ms - start_ms) / cur_period)
  start_ms = start_ms + k * cur_period
  used = 0
end
local max_av = cur_limit == -1 and -1 or math.max(0, cur_limit - used)
local reset_ms = cur_period > 0 and (start_ms + cur_period) or -1
if mode == 'deduct' then
  if tokens > 0 then
    used = redis.call('HINCRBY', KEYS[1], 'quota_used', math.floor(tokens))
  end
  max_av = cur_limit == -1 and -1 or math.max(0, cur_limit - used)
  redis.call('HMSET', KEYS[1],
    'window_start_ms', string.format('%.0f', start_ms),
    'period_ms', string.format('%.0f', cur_period),
    'updated_ms', string.format('%.0f', now_ms)
  )
  redis.call('PERSIST', KEYS[1])
  return { 1, cur_limit, math.floor(used), math.floor(max_av), math.floor(start_ms), math.floor(reset_ms) }
end
-- mode == 'check'：只预检不预扣
local ok_flag = 0
if cur_limit == -1 or (cur_limit - used) >= tokens then
  ok_flag = 1
end
redis.call('HMSET', KEYS[1],
  'window_start_ms', string.format('%.0f', start_ms),
  'period_ms', string.format('%.0f', cur_period),
  'updated_ms', string.format('%.0f', now_ms)
)
redis.call('PERSIST', KEYS[1])
return { ok_flag, cur_limit, math.floor(used), math.floor(max_av), math.floor(start_ms), math.floor(reset_ms) }
```
**实扣完成后回写 MySQL：`topic_user_quota` 分区有序同步（v0.4 口径）**：
1. **发送模型与分区有序 Topic**：`quota_check_and_inc.lua` 以 `mode='deduct'` 在 Redis 原子实扣后，Java 向 **`topic_user_quota`**（Broker 侧创建为 **FIFO 顺序类型**，部署前置校验 Topic 消息类型）发送回写消息：**Tag `tag_sync`**，生产者分组 `pg_user_quota`，分区有序键 `messageGroup=userId`（代码 `messageGroup = String.valueOf(userId)`，如 `"501"`，绝不传 `reqId` 或随机数）。消息体 UTF-8 JSON 为 `{"userId":501,"windowStartTime":"2026-12-29 15:00:00","quotaUsed":21420,"eventTimeMs":1766985730000}`：`windowStartMs` 按 `Asia/Shanghai` 转秒级 `windowStartTime`，`quotaUsed` 是脚本返回的 `usedAfter` **窗口累计快照绝对值**而非增量。
2. **局部有序发送、失败兜底与消费端单调落库**：热路径线程只非阻塞投递有界发送缓冲区，且同一 `userId` 走客户端**串行发送链**（前一条异步回调后再发下一条，防并发网络乱序）；发送失败/缓冲满**不回滚已完成用户响应、不重扣 Redis**，记错误告警进有界重试队列按退避重发（保留原 `messageGroup`），并由每 30s 活跃用户 Redis Hash 快照兜底任务重发。消费端用官方 5.x `PushConsumer`、专用共享消费组按 Tag `tag_sync` 订阅（非 Lite、不用 `ConsumeResultSuspend`）：同一 `messageGroup` 固定哈希进同一分区队列串行消费，不同用户并行；按 `yyyy-MM-dd HH:mm:ss` 字典序做单调性普通 `UPDATE`（窗口更晚则更新 `quota_window_start_time` 与 `quota_used`；同窗口仅当 `msg.quotaUsed > db.quotaUsed` 执行 `SET quota_used=#{quotaUsed} WHERE id=#{id} AND quota_used<#{quotaUsed}`；旧窗口、`<=`、用户不存在/已删或确定性毒丸坏消息直接返回 `ConsumeResult.SUCCESS` ACK；临时 SQL/超时异常原样抛出由消费回调捕获返回 `FAILURE` 标准重投，不用 `FOR UPDATE`）。
> **管理员重置额度顺序**：先普通 MyBatis `UPDATE users SET quota_limit=?, quota_period=?, quota_window_start_time=当前东八区时间, quota_used=0 WHERE id=?`，再调本 Lua `mode='reset'` 覆盖 Redis Hash（`initWindowStartMs=设置时刻毫秒`、`initUsed=0`），最后向 `shoebill:pubsub:config_reload` 发布配置刷新广播。若 Redis 更新失败抛原始 `RedissonException` 走 Fail-Closed 返回 HTTP `503`（`code="500001"`），避免静默不一致；下一次 `reset` 或冷启动会重新对齐 DB 与 Redis。

---

## 4. RocketMQ 5.5 排队、分布式漏桶矩阵与跨实例回程

> 本章只定义 RocketMQ 5.5 排号、用户额度回写、跨实例放行与订阅维护契约。所有 Java 组件均以职责、配置项、SDK 方法签名、JSON 载荷和分支执行流描述，落地时按规格实现，不在方案中粘贴类源码。

### 4.1 两个正式 Topic 的用途、命名与预创建清单

网关正式业务**只保留两个 RocketMQ Topic**，分别承担「排队排号」和「用户额度回写 MySQL」；配置热更新与活跃通道通知不再占用 MQ Topic，统一走 Redis Redisson `RTopic` 广播并配 30s 全量比对兜底。

1. **`topic_ratelimit_wait`（排队排号，类型 `LITE`）**
   - Tag 固定为 `tag_enqueue`；生产者组 `pg_ratelimit_wait`；共享消费组 `cg_ratelimiter_ratelimit_wait_enqueue`（消费组 `lite.bind.topic` 指向该父 Topic）。
   - `liteTopic = "q:" + groupId + ":" + modelId + ":" + userId`，例如 `q:2:10:501`。**绝不拼实例 ID**：同一用户的排号单进入同一二级通道严格 FIFO；不同用户通道彼此隔离，张三队头挂起不影响李四。
   - 生产者：接入实例在 `acquire_or_enqueue.lua` 返回 `ENQUEUED` 后投递一张几百字节的「排号单」。消费者：所有网关实例以同一消费组通过 `LitePushConsumer` 抢消费，组成跨机分布式漏桶矩阵；抢到名额后按票据里的 `ingress_url` 回调持有客户端 Socket 的接入实例 A。
2. **`topic_user_quota`（用户额度回写，类型 `FIFO` 顺序消息）**
   - Tag 固定为 `tag_sync`；生产者组 `pg_user_quota`；消费组 `cg_gateway_user_quota_sync`；不使用 `liteTopic`。
   - 发送时**必须显式调用 `MessageBuilder.setMessageGroup(String.valueOf(userId))`**，Broker 按 `messageGroup` Hash 分区，使同一 `userId` 的额度回写消息固定进入同一队列并局部有序消费，不同 `userId` 之间允许并行与交错。
   - 生产者：请求终态结算在 Redis 完成额度扣减后发送增量回写消息。消费者：各实例共享 `cg_gateway_user_quota_sync` 使用官方 `PushConsumer` 消费，把已用量按窗口与单调版本条件幂等写回 MySQL `users`，承担削峰填谷与故障补写，不阻塞 Token 推流。

| Topic | 类型 / Tag | 分区或通道键 | 生产者组 / 消费者组 | 消费方式与核心保证 |
|---|---|---|---|---|
| `topic_ratelimit_wait` | `LITE` / `tag_enqueue` | `liteTopic = q:{groupId}:{modelId}:{userId}` | `pg_ratelimit_wait` / `cg_ratelimiter_ratelimit_wait_enqueue` | `LitePushConsumer`；同 LiteTopic FIFO，容量不足只 `ConsumeResultSuspend` 当前通道 |
| `topic_user_quota` | `FIFO` / `tag_sync` | `messageGroup = String.valueOf(userId)`，按 userId Hash 选队列 | `pg_user_quota` / `cg_gateway_user_quota_sync` | `PushConsumer` 顺序监听；同 userId 局部有序、跨 userId 并行，消费端仍需窗口与版本幂等 |

预创建要求：在 RocketMQ 控制台或 `mqadmin` 预先创建上述两个 Topic、两个正式消费组及 `pg_ratelimit_wait`、`pg_user_quota` 所需权限；确认 `topic_ratelimit_wait` 类型为 `LITE`、绑定消费组开启 Lite 能力，`topic_user_quota` 类型为 `FIFO`。第 7 章测试专用的 `topic_ratelimit_verify` 与正式 Topic 物理隔离。

### 4.2 业务例子、分布式漏桶矩阵与回程状态机

张三（`userId=501`）一次提交 50 个请求，李四（`userId=502`）随后提交 1 个请求，争用组 2、模型 10 的容量，集群实例 A/B/C 地址分别为 `http://10.0.0.11:8080`、`http://10.0.0.12:8080`、`http://10.0.0.13:8080`。

- 张三的排号单依次写入 `q:2:10:501`，李四写入 `q:2:10:502`。张三的队头被实例 C 抢到但因组容量不足挂起 250ms，只暂停 `q:2:10:501` 的拉取；李四的通道照常消费。
- 张三某条排号单被实例 C 的 Lua 放行后，C 调票据记录的 `ingress_url`（实例 A）交接名额。A 在本地 CAS 从 `QUEUED` 切到 `RUNNING`、把 15s 交接短租约扩为 90s 后回 HTTP 200；随后 A 直接请求上游并把 SSE 帧从本机内存写给张三，**Token 不经过 C，也不绕 MQ**。

```mermaid
flowchart LR
  subgraph PROD["生产者侧：任意接入实例"]
    PA["acquire_or_enqueue 返回 ENQUEUED<br/>Producer.send 到 topic_ratelimit_wait<br/>liteTopic = q:g:m:u"]
  end
  subgraph BROKER["RocketMQ 5.5 LITE 父 Topic"]
    L1["通道 q:2:10:501<br/>M1 → M2 严格 FIFO"]
    L2["通道 q:2:10:502<br/>M20 → M21 独立 FIFO"]
    L3["通道 q:2:10:503<br/>M30 独立 FIFO"]
  end
  subgraph CG["共享消费组 cg_ratelimiter_ratelimit_wait_enqueue"]
    W1["实例 1 LitePushConsumer"]
    W2["实例 2 LitePushConsumer"]
    W3["实例 3 LitePushConsumer"]
  end
  subgraph ING["持连接实例与 Lua 名额"]
    G["grant_queued.lua 原子判定"]
    OK["POST 回程 ingress_url<br/>A 本地 CAS 接手后直连上游"]
    SUS["ConsumeResultSuspend<br/>只挂起当前 LiteTopic"]
  end
  PA --> L1
  PA --> L2
  PA --> L3
  L1 --> W2
  L2 --> W1
  L3 --> W3
  W2 --> G
  W1 --> G
  W3 --> G
  G --> OK
  G --> SUS
  SUS --> L1
```

**两层票据状态严格分离**：
- Redis `ticket.state`（Lua 跨实例维护）：`WAITING` → `GRANTED` / `CANCELLED` / `TIMED_OUT` → `RELEASED`。
- 接入实例 A 本地 `PendingRequest.LocalState`（`AtomicReference` CAS）：`QUEUED` → `RUNNING` → `FINISHED`，或 `QUEUED` → `CANCELLED` / `TIMED_OUT`。

```mermaid
stateDiagram-v2
  [*] --> QUEUED: Lua 返回 ENQUEUED 并登记本地票据
  QUEUED --> RUNNING: 回程到达且未过 deadline 时 CAS 成功
  QUEUED --> CANCELLED: 心跳写失败或容器 onError 触发取消
  QUEUED --> TIMED_OUT: deadline 定时器到点
  RUNNING --> FINISHED: 正常完成或异常收尾 finalizeOnce
  CANCELLED --> [*]
  TIMED_OUT --> [*]
  FINISHED --> [*]
```

```mermaid
sequenceDiagram
  autonumber
  participant C as 客户端
  participant A as 接入实例 A 持 Socket
  participant R as Redis Lua 与票据
  participant MQ as topic_ratelimit_wait
  participant B as 消费实例 B
  participant U as 上游模型
  C->>A: POST /v1/chat/completions stream=true
  A->>R: acquire_or_enqueue.lua 写 WAITING 票据与 ingress_url
  A->>MQ: 发送排号单 liteTopic=q:2:10:501
  A-->>C: 首行 keepalive 提交 HTTP 200 并每 5s 心跳
  MQ-->>B: LitePushConsumer 投递 reqId
  B->>R: grant_queued.lua 写 15s 短租约并预扣 estTokens
  R-->>B: GRANTED + ingress_url
  B->>A: POST /internal/ratelimiter/grant 超时 300ms
  alt A 本地 QUEUED 且未超时 CAS 成功
    A->>R: renew_leases.lua ZADD XX 扩为 90s
    A-->>B: HTTP 200 accepted=true
    B-->>MQ: ConsumeResult.SUCCESS
    A->>U: HttpClient.sendAsync include_usage=true
    U-->>A: 上游行事件
    A-->>C: 内存直推 SSE 零 MQ 绕路
  else A 已取消或超时或 CAS 失败
    A-->>B: HTTP 410 Gone
    B->>R: release_and_settle.lua actualTokens=0 全额回滚
    B-->>MQ: ConsumeResult.SUCCESS
  else A 宕机 连接拒绝或 300ms 超时
    B->>R: release_and_settle.lua actualTokens=0 全额回滚
    B-->>MQ: ConsumeResult.SUCCESS
  end
```

### 4.3 官方 `rocketmq-client-java:5.2.2` 与回程组件结构化契约

#### 4.3.1 `RocketMqClientSupport` 与入队投递编排

| 项目 | 精确规格 |
|---|---|
| SDK 入口 | `ClientServiceProvider.loadService()`；`ClientConfiguration.newBuilder().setEndpoints(endpoints).enableSsl(ssl)`；仅当 `ak` 非空白时追加 `.setCredentialProvider(new StaticSessionCredentialsProvider(ak, sk))`，最后 `.build()` |
| Producer 构建 | `provider.newProducerBuilder().setClientConfiguration(clientConfig).setTopics("topic_ratelimit_wait", "topic_user_quota").build()`（`setTopics` 传变长参数；构建失败抛内部启动异常并终止启动） |
| LITE 发送方法 `sendLite(parentTopic, liteTopic, tag, jsonBody)` | `provider.newMessageBuilder().setTopic(parentTopic).setLiteTopic(liteTopic).setTag(tag).setBody(jsonBody.getBytes(StandardCharsets.UTF_8)).build()`；同步调用 `producer.send(message)` 取得 `SendReceipt` 即视为 Broker 受理；**任何 `ClientException` 不包装，原样向上抛出** |
| FIFO 发送方法 `sendQuota` | MessageBuilder 设置 `.setTopic("topic_user_quota").setTag("tag_sync").setMessageGroup(String.valueOf(userId)).setBody(...)` 后 `producer.send(message)`；严禁漏传 `messageGroup` |
| 暴露与关闭 | 暴露只读 `clientConfig()` 与 `producer()`；容器销毁时关闭 `producer`，在途异步任务先停止再关闭连接 |

`WaitMessage` JSON 字段（消费端只信 `requestId` 定位 Redis 票据，票据快照负责退款参数一致性）：

```json
{"requestId":"7f2b9c10-....","userId":501,"groupId":2,"modelId":10,"estTokens":5000,"groupTpm":60000,"enqueuedAtMs":1766985600000,"deadlineMs":1766985660000}
```

`RateLimiterFacadeImpl.acquireOrEnqueueWithPublish(cmd, modelCode, groupName)` 固定执行顺序：

1. 执行 `acquire_or_enqueue.lua`；若返回 `DIRECT_GRANTED` 或拒绝码，原样返回 `AcquireDecision`，不发排队消息。
2. 若 `enqueued() == true`，拼 `liteTopic` 与 `WaitMessage` JSON（`tag = tag_enqueue`）。开源选择性订阅模式下先调用 `waitConsumerRegistry.ensureSubscribed(liteTopic)`。
3. 在独立 `try` 块中执行 `sendLite("topic_ratelimit_wait", liteTopic, "tag_enqueue", body)`。发送成功后：通过 Redisson `RTopic("shoebill:pubsub:lite_active")` 异步广播活跃通道（失败只记 warn），再经窄回调 `RateLimitMetricsSink.onQueueEnqueued(...)` 记录入队指标（`ratelimiter` 模块不 import reporter）。
4. **catch 到官方 `ClientException` 时**：先在内部再套 `try/catch` 调 `cancelTicket(requestId, "CANCELLED")` 回滚 Redis 票据、排队 ZSET 与计数；回滚自身失败则记 error 日志并依赖 ZSET score 的 `deadline + 5000ms` 过期兜底。**随后在 catch 末尾原样 `throw` 原始 `ClientException`，禁止包装成自定义业务异常或 `RuntimeException`**。顶层 `GlobalErrorAdvice`（同步 Servlet 路径）或 `ChatAdmissionService` 外层兜底（异步线程路径）统一识别该原始异常并映射为 HTTP 503 `code="500001"`（已提交 SSE 头时发 `500001` 流内错误帧）。

#### 4.3.2 `WaitQueueConsumer` 监听与 SUSPEND 映射规格

- **Builder 精确方法链**：`provider.newLitePushConsumerBuilder().setClientConfiguration(cfg).setConsumerGroup("cg_ratelimiter_ratelimit_wait_enqueue").bindTopic("topic_ratelimit_wait").setConsumptionThreadCount(64).setEnableFifoConsumeAccelerator(false).setMessageListener(this::onMessage).build()`。平台消费线程固定 64；**不开** FIFO 加速（避免官方 Javadoc 提示的同通道并行重复消费风险）。
- 动态方法与读取：`consumer.subscribeLite(liteTopic)`、`consumer.unsubscribeLite(liteTopic)`、`messageView.getLiteTopic()`（`Optional<String>`）；关闭时调用 `consumer.close()`。
- `onMessage(MessageView view)` 只做「反序列化 → 读策略快照 → 一次 Redis Lua → 最多一次 300ms 回程 HTTP」，**严禁 `Thread.sleep`、严禁调上游模型、严禁返回 `ConsumeResult.FAILURE`**（`FAILURE` 会进入 Broker 重试并可能进死信，而 SUSPEND 只暂停对应 LiteTopic、不累加投递次数）。

`PolicyParams` 从本地 `ConfigSnapshot` 按 `(userId, groupId, modelId)` 读取，字段为 `userConcLimit`、`totalModelConc`、`groupPercent`、`groupRpm`、`groupTpm`、`starvationThresholdMs`。执行 `grant_queued.lua` 的 KEYS/ARGV 严格按固定顺序组装：

| 位置 | KEYS（1~9 顺序不可换） | 位置 | ARGV（1~8） |
|---|---|---|---|
| 1 | `shoebill:ticket:{requestId}` | 1 | `requestId` |
| 2 | `shoebill:conc:u:{userId}:g:{groupId}:m:{modelId}` | 2 | `userConcLimit` |
| 3 | `shoebill:conc:g:{groupId}:m:{modelId}` | 3 | `totalModelConc` |
| 4 | `shoebill:waiters:u:{userId}` | 4 | `groupPercent` |
| 5 | `shoebill:pub_waiters:g:{groupId}:m:{modelId}` | 5 | `groupRpm` |
| 6 | `shoebill:reserve:g:{groupId}:m:{modelId}` | 6 | `groupTpm` |
| 7 | `shoebill:rpm:g:{groupId}:m:{modelId}` | 7 | `starvationThresholdMs` |
| 8 | `shoebill:tpm:g:{groupId}:m:{modelId}` | 8 | `15000L`（15s 交接短租约） |
| 9 | `shoebill:downscale:m:{modelId}` | — | — |

Lua 通过 `LuaScriptExecutor` 调 Redisson `RScript.evalSha(RScript.Mode.READ_WRITE, sha, RScript.ReturnType.MULTI, keys, args)`（参数类型是 `List<Object>` 与变长 `Object...`）；捕获含 `NOSCRIPT` 的异常时先 `eval` 执行并刷新 `scriptLoad` 缓存。消费分支表：

| Lua 返回或异常 | `result[1..]` 含义 | 返回给 SDK 的精确结果与后续动作 |
|---|---|---|
| JSON 解析失败 | 非本格式脏消息 | 记 warn，返回 `ConsumeResult.SUCCESS` 丢弃，绝不堵塞通道 |
| `DROP_ACK` / `EXPIRED_ACK` | 票据不存在、已取消、已超时或墓碑（Lua 已清 ZSET） | `ConsumeResult.SUCCESS` |
| `SUSPEND_USER_CONC` | 仅单用户并发满 | `ConsumeResultSuspend.of(Duration.ofMillis(300))` |
| `SUSPEND_RESERVED` | 他人持有策略 A 预留锁 | `ConsumeResultSuspend.of(Duration.ofMillis(200))` |
| `SUSPEND_GROUP_CAP` | 组并发/RPM/TPM 不足，`result[2]` 为建议毫秒（100 或 250） | `ConsumeResultSuspend.of(Duration.ofMillis(Math.max(50L, ms)))` |
| `GRANTED` | `result[1]` 为 `ingressUrl` | 调 `callbackClient.confirmGrant(ingressUrl, requestId)`；为 true 返回 `SUCCESS`；为 false 立即执行下方回滚后仍返回 `SUCCESS` |
| Redis 超时/异常或未知码 | Redis 调用失败等 | 不盲目放行；记日志并返回 `ConsumeResultSuspend.of(Duration.ofMillis(500))`（未知码用 250ms） |

**回程失败全额回滚**：对 `release_and_settle.lua` 传 5 个 KEY（用户并发 ZSET、组并发 ZSET、组 TPM ZSET、`shoebill:settle_guard:{requestId}`、`shoebill:ticket:{requestId}`）与参数 `requestId, 入队时groupTpm, 消息体estTokens, 0L`。退款用消息体里的入队快照 `estTokens/groupTpm`，即使管理员中途改了 TPM 配置也分毫不差；回滚异常只记 error，由 15s 短租约自动过期兜底。SDK 的 `ConsumeResultSuspend` 最短挂起时间为 **50ms**，低于 50ms 会抛 `IllegalArgumentException`。

#### 4.3.3 `GrantCallbackClient` 与 `InternalGrantController` 回程交接规格

`GrantCallbackClient`（位于 `ratelimiter` 内部包，纯 JDK 21、零 Servlet 依赖）：

| 项目 | 契约 |
|---|---|
| HttpClient | `HttpClient.newBuilder().version(HTTP_1_1).connectTimeout(Duration.ofMillis(200)).build()`；实例级复用，不每次新建 |
| `confirmGrant(ingressUrl, requestId)` 请求 | 去掉 `ingressUrl` 末尾 `/` 后拼 `/internal/ratelimiter/grant`；Header `Content-Type: application/json`、`X-Internal-Token: <internalToken>`；`HttpRequest.Builder.timeout(Duration.ofMillis(300))`；POST JSON `{"requestId":"<uuid>","leaseTtlMs":90000}` |
| 发送与返回 | `httpClient.send(request, HttpResponse.BodyHandlers.discarding())`；**仅 `statusCode() == 200` 返回 true**，410/401/5xx 均 false |
| 异常 | `InterruptedException` 恢复 `Thread.currentThread().interrupt()` 后返回 false；连接拒绝、宕机、`HttpTimeoutException` 等记 warn 并返回 false，由监听器统一回滚 |

`InternalGrantController`（位于 `gateway` 模块，`POST /internal/ratelimiter/grant`）执行流：

1. **令牌常量时间校验**：读取 Header `X-Internal-Token`，与 `shoebill.security.internal-token` 的 UTF-8 字节用 `MessageDigest.isEqual` 比较；不匹配返回 HTTP 401 `{"accepted":false}`。
2. 查 `PendingRequestRegistry.get(requestId)`。若存在且状态已是 `RUNNING` 或 `FINISHED`，视为重复投递幂等成功，返回 `200 {"accepted":true,"duplicate":true,"requestId":"..."}`（Registry 对 `FINISHED` 保留 15 分钟内存墓碑），**绝不误释放正在跑或已跑完的租约**。
3. 若票据为 null、状态为 `CANCELLED/TIMED_OUT`、或 `now >= deadlineMs`（含 `FINISHED` 以外的过期未接手票据），触发一次本地清理（幂等 `cancel_ticket`）并返回 `410 {"accepted":false,"reason":"request_gone"}`。
4. 调 `pr.tryTransitionToRunning()`（内部先检查未过 `deadlineMs`，再 `AtomicReference.compareAndSet(QUEUED, RUNNING)`）。CAS 失败返回 `410`（`reason="already_taken_or_closed"`），由消费者回滚短租约。
5. CAS 成功后依次：取消排队心跳 Future 与排队 deadline Future → `rateLimiterFacade.promoteToFormalLease(lease)`（内部 `renew_leases.lua` 用 `ZADD XX` 把 15s 短租约扩到 `now+90000`）→ 注册 `LeaseHeartbeat`（每 30s 续租）→ `pr.startUpstreamAsync()` 异步发起上游调用（不阻塞回程应答）→ 返回 `200 {"accepted":true,"requestId":"..."}`。
6. 第 5 步扩租或启动抛异常：本机先调一次 `releaseAndSettle(lease, 0)` 并返回 `410 {"accepted":false,"reason":"takeover_failed"}`。B 收到非 200 也会调 `release_and_settle`；`settle_guard` 的 `SET NX` 与并发 `ZREM` 幂等性保证**只退款一次**。B 收到 410、连接拒绝或超时未拿到 200 时均回滚并返回 MQ `SUCCESS`，因此迟到心跳的 `ZADD XX` 不会复活已 `ZREM` 的成员。

#### 4.3.4 Redisson `RTopic` 热更新与 `LITE_SELECTIVE` / 通配订阅双兼容四步闭环

多实例配置热更新（`config_reload`）与开源 `LITE_SELECTIVE` 活跃通道通知（`lite_active`）**不再使用 MQ 事件 Topic**，改用两条 Redisson Pub/Sub 通道：

| 通道名 | Redisson API | JSON 载荷 | 接收端动作与兜底 |
|---|---|---|---|
| `shoebill:pubsub:config_reload` | `redissonClient.getTopic(name)`；发布 `topic.publish(jsonBytes)`；订阅 `topic.addListener(byte[].class, listener)` | `{"type":"config_reload","version":128,"source":"admin","occurredAtMs":1766985600000}` | 调 `configSnapshotStore.reloadNow()` 原子换快照；若 `service_qps_limit` 变化调 Guava `rateLimiter.setRate(newQps)`；另每 **30s** 全量读取 MySQL 配置版本/内容哈希与本地快照比对，不一致即重载 |
| `shoebill:pubsub:lite_active` | 同上，`RTopic` 天然向所有订阅实例广播，无消费组互抢 | `{"type":"lite_active","liteTopic":"q:2:10:501","groupId":2,"modelId":10,"userId":501,"expireAtMs":1766985665000}` | 驱动幂等 `subscribeLite` 并刷新 `lastActiveAt`；另每 **30s** 对本机 `QUEUED` 票据与共享等待集合做全量比对、补订阅并重播活跃通道 |

配置开关：`shoebill.rocketmq.lite-selective`（默认 `true` = 开源 `LITE_SELECTIVE`；`false` = 商业版/支持服务端的通配订阅兼容模式）。维护本地 `ConcurrentHashMap<String, ChannelSubState>`，记录 `subscribed`、`subscribing`、`lastActiveAt`，每个 `liteTopic` 一把 `ReentrantLock` 串行化订阅/退订。

1. **入队即本机订阅 + MQ 成功后广播**：入队实例在发排号单前 `ensureSubscribed(liteTopic)`（本机锁内若未订阅则 `consumer.subscribeLite`，成功写入状态表）；MQ `send` 成功后异步向 `shoebill:pubsub:lite_active` 发布 `lite_active` JSON。入队机自己也订阅，是因为通道名不含实例 ID，广播让所有存活实例加入同一共享消费组分流，避免流量只压在入队单机。广播失败只记 warn，本机仍可消费。
2. **全实例接收广播并幂等 `subscribeLite`**：所有实例启动时订阅上述两个 `RTopic`。收到 `lite_active` 后：若本地 `subscribed=true` 只刷新 `lastActiveAt`，不重复发 RPC；首次发现或退订后重新活跃时，在通道锁内调 `subscribeLite` 并更新状态。捕获 `org.apache.rocketmq.client.java.exception.LiteSubscriptionQuotaExceededException` 时**绝不循环狂刷**：扫描 `lastActiveAt` 最老且本机无在途票据的空闲通道，`unsubscribeLite` 腾配额后仅重试 1 次，仍失败记 error 等下一轮触发或兜底。Redisson 临时异常时本地记录 dirty 标记，靠 30s 比对补齐。
3. **空闲 60s 自动退订释放订阅配额**：共享 `ScheduledExecutorService` 每 **10s** 扫描状态表。收到该通道消息、收到 `lite_active`、或本机 `PendingRequestRegistry` 在该通道仍有 `QUEUED` 票据时刷新 `lastActiveAt`。仅当 `now - lastActiveAt > 60_000ms` 且本机无在途未终结票据时，在通道锁内再次确认并执行 `unsubscribeLite`、移除订阅状态。后续新消息或新广播会毫秒级重新订阅。
4. **30s 定时全量比对防丢兜底**：Pub/Sub 是即发即弃、不持久化，因此每 **30s** 执行一次全量对账——(a) 比对 MySQL 配置快照版本/哈希与本地快照并补做 `config_reload`；(b) 汇总本地 `QUEUED` 票据对应通道，与 Broker/本地已订阅集合比对补齐漏订阅，并向 `shoebill:pubsub:lite_active` 重播本机活跃 `(liteTopic, expireAtMs)` 列表；接收端幂等处理，瞬断广播在 30s 内自愈收敛。

**模式二（`lite-selective=false`，通配订阅兼容模式）**：启动时按所部署商业版产品**文档明确支持**的前缀通配规则（如 `q:` 前缀）配置自动订阅，不在代码里臆造通配符字符串；`ensureSubscribed` 仅做本地 Set 记录（或幂等加速订阅），空闲自动退订关闭，`lite_active` 只用于刷新活跃观测时间。无论哪种模式，Day 1 上午 `VerifyLiteTopicRunner` 都必须在真实目标 RocketMQ 上按当前开关实测通过。

#### 4.3.5 排队取消/超时统一清理流程（无残留、不重复退款）

所有排队清理只有一个入口（`ChatAdmissionService.cancelQueuedRequestAsync(pr, timeout)`）：

1. 先在本地 `markQueueCancelledOrTimedOut(timeout)` 做 `QUEUED → TIMED_OUT/CANCELLED` CAS；CAS 失败直接返回，保证多触发源只执行一次。
2. 取消 `queueHeartbeatFuture`、`queueDeadlineFuture`，停止向该流写心跳；Redis/MQ 网络调用放到 `admissionExecutor`，**绝不放在 `writeLock` 内执行**。
3. 调 `rateLimiterFacade.cancelTicket(requestId, TIMED_OUT 或 CANCELLED)`：
   - 返回 `CANCELLED_IN_QUEUE`：排队阶段从未预占并发/RPM/TPM，用户额度扣 0，不发额度回写消息；
   - 返回 `ALREADY_GRANTED`（消费者 Lua 刚写 15s 短租约、本机先超时/取消的极窄竞态）：立即 `releaseAndSettle(preGrantLease, 0)` 全额退短租约与预扣 TPM；消费者随后收到 410 再退时由 `settle_guard` 幂等挡住。
4. 非超时取消（客户端已断或停机）：只落一次 `usage_records`（`disposition='caller_cancelled'`、`reject_reason=NULL`、`cost_usd=0.000000`、`outcome_class='excluded'`），不往死 Socket 写数据。
5. 超时：流式在 `writeLock` 内写固定 `200004` 错误帧后 `emitter.complete()`；非流式 `deferredResult.setResult` HTTP 429 `code="200004"`。落一次 `rejected` / `reject_reason='queue_timeout'` / `failed`。

#### 4.3.6 为什么不对 `/v1/chat/completions` 做每个 Token 写 MQ 断点续传

明确不做「每个 Token 写 MQ、断线后换实例按 MQ offset 续播」，原因有三条硬约束：

1. **协议语义互斥**：OpenAI Chat Completions 生态与 PRD 5A 的约定是「客户端断开即取消」；只有 Responses API `background: true` 才是后台继续跑、事后按响应 ID 查询。断连后续跑既违背 SDK 取消语义又会白扣用户额度。
2. **延迟与流量放大数十到数百倍**：1,000 并发流、每流 40 chunk/s 即 40,000 msg/s。一个 chunk 仅 3~10 字节正文，一条带 Topic/Key/Header/索引的 MQ 消息数百字节，存储与网络开销放大几十到几百倍，且多出「网关 → MQ → 网关」一跳，首 Token 间隔与抖动显著恶化。
3. **标准 SDK 无续传协议**：`/v1/chat/completions` 客户端不支持用 `Last-Event-ID` 从第 N 个 chunk 恢复，断线重发就是新请求；强行缓存重放只会造成旧 Token 重复展示或重复计费。

**数据面铁律**：MQ 只传「几百字节排号单」和「低频额度回写增量」，配置与订阅通知走 Redis `RTopic`；Token 从上游到持 Socket 的接入实例 A 后**内存直推客户端，0 MQ 绕路**。

---

## 5. Web 异步接入、上游 HttpClient 推流、Token 计量与超时取消

### 5.1 业务场景与异步挂起时序

1. **流式排队**：组并发已满时，`ChatController` 在 **<1ms** 内返回 `SseEmitter(0L)`，Tomcat 平台工作线程立即回池。准入任务在 `admissionExecutor` 完成额度预检、入队 Lua 与 MQ 投递；投递成功后立即写 `: keepalive\n\n` 并 flush 提交 HTTP 200（`Content-Type: text/event-stream`），此后每 **5s** 发一次心跳注释。OpenAI SDK 会忽略 `:` 开头行。
   - 用户第 8.2s 关页面：最迟在下一次 5s 心跳写出抛 `IOException`（或容器 `onError/onCompletion` 更早触发）时执行 `cancel_ticket(CANCELLED)`，0 扣额。
   - 等到 `max_wait_seconds`（默认 60s）到期：因 HTTP 200 头已发，不能再改 429；流内写固定 `200004` 错误帧并 `complete()`。
2. **非流式排队**：Controller 返回 `DeferredResult<ResponseEntity<String>>(0L)`，排队期间**不发任何字节**；超时 `setResult` 严格返回 HTTP **429**、`code="200004"`。代价：客户端静默断开 TCP 时容器不会立即感知，要等超时或放行写出才发现；用 15s 交接短租约与 `max_exec_seconds` 双重兜底。
3. **慢思考与取消**：`HttpRequest` 不设固定短超时（TCP `connectTimeout` 15s），模型思考 200s 后吐字不会被误杀；业务最长执行由模型 `max_exec_seconds`（默认 600s）定时器控制。`supports_cancel=true` 时取消立即掐断 Socket，零输出免扣额度；`supports_cancel=false` 时调用方侧立即收尾，后台 Detach 静默续读到自然结束或额外 `non_cancellable_hard_cap_seconds`（默认 600s）硬上限，期间租约持续续命。

```mermaid
sequenceDiagram
  autonumber
  participant C as 调用方
  participant TC as Tomcat 平台线程
  participant AD as admissionExecutor
  participant HB as 共享心跳调度池
  participant R as Redis Lua 与 RocketMQ
  TC->>TC: Guava QPS + 内存快照鉴权/模型/组权限
  alt stream=true 且准入入队
    TC->>AD: 提交准入任务
    TC-->>C: 返回 SseEmitter(0L) 释放 Tomcat 线程
    AD->>R: 额度预检 + acquire_or_enqueue + MQ 排号单
    AD->>HB: MQ 成功后启动即时及每 5s keepalive 与 deadline 定时器
    HB-->>C: : keepalive 提交 HTTP 200
    alt 心跳写失败或 onError
      HB->>R: CAS 后 cancel_ticket(CANCELLED)
    else deadline 到点
      AD->>R: cancel_ticket(TIMED_OUT)
      AD-->>C: data 帧 code=200004 后 complete
    end
  else stream=false
    TC-->>C: 返回 DeferredResult(0L) 排队期零字节
    AD->>R: 额度预检 + acquire_or_enqueue + MQ 排号单
    AD-->>C: 超时 HTTP 429 code=200004
  end
```

### 5.2 为什么禁用虚拟线程仍能做到 0 工作线程等待

- Controller 返回 `SseEmitter` 或 `DeferredResult` 后，Spring MVC 执行 `request.startAsync()` 并立即把当前 Tomcat 工作线程归还线程池，HTTP 连接由 Servlet Async `AsyncContext` 保持；后续写响应由业务执行器完成。
- 排队等待由 Redis + RocketMQ + 共享 `ScheduledExecutorService` 定时器推进；上游等待由 JDK `HttpClient.sendAsync` 的非阻塞 NIO Selector 驱动，不需要「一条连接占一个平台线程」。
- JDK 21（Zulu `21.0.12`）虚拟线程在 `synchronized` 监视器与部分本地/IO 段会钉住载体平台线程（JEP 491 至 JDK 24 才解决 `synchronized` pinning）。SSE 序列化、`writeLock`、Jackson 与驱动同步块叠加容易钉死载体，因此 `application.properties` 与 `application-local.properties` 均写 `spring.threads.virtual.enabled=false`，`main` 启动时也 `System.setProperty` 同名属性，所有自建池全部使用有界平台线程池。

### 5.3 核心组件契约、Token 结算与错误映射

#### 5.3.1 `ChatController` 与 `PendingRequest` 结构化规格

`ChatController`（`gateway.web`，同步方法体只做微秒级内存预检与 Servlet Async 登记）：

| 方法 | 同步执行步骤与返回 |
|---|---|
| `GET /v1/models` | 读 Header `Authorization`；`admissionService.listAllowedModels` 按内存快照过滤 active 用户组挂载的 active 模型，返回 OpenAI `{"object":"list","data":[...]}`；Key 无效返回 401 `100001` |
| `POST /v1/chat/completions` | 1. 解析 `Map<String,Object>` body 与 `stream`；2. `precheckIdentityAndModel` 纯内存校验 Key、用户状态、模型存在与启用、组挂载权限，失败直接抛业务异常由 `GlobalErrorAdvice` 返回标准 HTTP 401/404/403（此时绝无任何 SSE 字节）；3. `stream=true` 设置 UTF-8、`text/event-stream`、`Cache-Control: no-cache`、`X-Accel-Buffering: no`，创建 `SseEmitter(0L)`，注册 `PendingRequest` 并向 `admissionExecutor` 提交准入后返回 emitter；4. `stream=false` 创建 `DeferredResult<ResponseEntity<String>>(0L)` 并提交准入后返回。`SseEmitter` 的 timeout 显式传 `0L`，由业务 deadline 接管 |

`PendingRequest` 字段与并发方法契约：

| 类别 | 字段 / 方法 | 规格 |
|---|---|---|
| 不可变标识 | `requestId`、`stream`、`enqueuedAtMs`、`deadlineMs` | `UUID.randomUUID().toString()`；`deadlineMs = enqueuedAtMs + maxWaitSeconds*1000` |
| 响应句柄 | `emitter`、`deferred`、`response` | `stream=true` 使用 `SseEmitter` 与 `HttpServletResponse`；`stream=false` 使用 `DeferredResult`；写出器经容器获取一次并复用 |
| 并发状态 | `AtomicReference<LocalState> state` 初值 `QUEUED`；`AtomicBoolean billingFinalized` | 本地状态枚举 `QUEUED/RUNNING/CANCELLED/TIMED_OUT/FINISHED`；`streamEnded` 防重复关流 |
| 写串行化 | `Object writeLock` | 心跳、上游 SSE 帧、`[DONE]`、错误帧与 `complete` 全部在 `synchronized(writeLock)` 短临界区执行并立即 flush；锁内禁止 Redis/MQ/HTTP |
| 任务句柄 | `volatile ScheduledFuture<?>` `queueHeartbeatFuture`、`queueDeadlineFuture`、`execTimeoutFuture`、`hardCapFuture`；`CompletableFuture<HttpResponse<Void>> upstreamFuture` | 取消用 `cancel(false)`（定时任务）或 `cancel(true)`（上游 HTTP Future） |
| 原子方法 | `tryTransitionToRunning()` | 先查 `now < deadlineMs`，再 CAS `QUEUED→RUNNING`；到点拒绝接手返回 false |
| 原子方法 | `markQueueCancelledOrTimedOut(boolean timeout)` | CAS `QUEUED→TIMED_OUT` 或 `CANCELLED`，只成功一次 |
| 原子方法 | `markFinishedOnce()` | 非 `QUEUED` 且非 `FINISHED` 时 CAS 到 `FINISHED` 并令 `billingFinalized` 首次 `false→true`；正常结束前调用它再 `emitter.complete()`，避免 `onCompletion` 误判取消 |

#### 5.3.2 `ChatAdmissionService` 准入、心跳与断连感知规格

- 准入入口（`submitStreamAdmission` / `submitNonStreamAdmission`）：把任务提交到有界平台线程池 `admissionExecutor`（队列有界，拒绝时按依赖/过载规则收尾为 503 或限流拒绝，不静默丢单）；任务最外层 `try/catch(Throwable)` 兜底，异步异常绝不指望抛给 Tomcat `@RestControllerAdvice`。
- 准入顺序：额度预检 Lua → `acquireOrEnqueueWithPublish` → 若 `DIRECT_GRANTED` 直接构建执行租约启动上游（流式收到上游首字节或响应头后提交 200；未发头错误走 HTTP 状态码）→ 若 `ENQUEUED` 且 MQ 已成功投递，启动排队心跳与 deadline 定时器并登记容器回调。
- 共享心跳池 `ScheduledThreadPoolExecutor`（平台守护线程，核心数按核数配置，全实例共享，禁止每请求建 `Thread`）：
  1. `scheduleAtFixedRate` 初始延迟 0、周期 `queueHeartbeatIntervalSeconds=5`：仅 `state==QUEUED` 时进入 `writeLock` 写 `: keepalive\n\n` 并 flush（首次立即提交 HTTP 200）。捕获写异常后**先退出写锁**再调 `cancelQueuedRequestAsync(pr, false)`。
  2. `schedule` 一次性 deadline 任务，延迟 `Math.max(1L, deadlineMs - System.currentTimeMillis())` 毫秒：触发 `cancelQueuedRequestAsync(pr, true)`。
  3. `emitter.onCompletion` / `onError`：若仍 `QUEUED` 触发非超时取消；`onTimeout`：若仍 `QUEUED` 触发超时取消（实际超时已由业务 deadline 控制，`0L` 下不应触发容器超时）。

流式排队超时精确 SSE 帧（一字不差，发完立即 `emitter.complete()`）：

```text
data: {"error":{"code":"200004","message":"Queue wait timeout exceeded."}}\n\n
```

非流式排队超时 HTTP 429 JSON：`{"error":{"code":"200004","message":"Queue wait timeout exceeded."}}`。5s 感知原理：SSE 单向空闲时服务端不易察觉 FIN，主动每 5s 写 socket 后，对端 RST 会使下一次或第二次写抛 `IOException`；Redis `waiters` ZSET score 的 `deadline + 5000ms` 与票据 `deadline_ms` 负责最终兜底清除漏网残留。

#### 5.3.3 `UpstreamHttpClientConfig`、`UpstreamRequestFactory` 与 `ChatStreamSession` 规格

`UpstreamHttpClientConfig` 共享 Bean 规格：

| Bean / 参数 | 规格 |
|---|---|
| `upstreamIoExecutor` | `Executors.newFixedThreadPool(props.upstream().ioExecutorThreads(), r -> ...)`，平台守护线程命名 `shoebill-http-client-io-<n>`（默认 32~64 线程）；`destroyMethod="shutdownNow"`；禁止 `ForkJoinPool.commonPool()` |
| `upstreamHttpClient` | 全局单例 `HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofMillis(15000)).executor(upstreamIoExecutor).followRedirects(HttpClient.Redirect.NEVER).build()`；永不每次请求新建 Client，防 Key 随重定向泄露；某上游明确要求 HTTP/2 时再按 Provider 单独建 Client |
| 上游 `HttpRequest` | URI 为 `baseUrl` 去尾 `/` + `/chat/completions`；Header `Authorization: Bearer <selectedUpstreamKey>`、`Content-Type: application/json`、`Accept: text/event-stream`（非流式 `application/json`）；**不调用 `.timeout(...)`**，避免 60/120s 把正常慢思考掐断；业务时长只由 `max_exec_seconds` 定时器控制 |
| 可选 JVM 参数 | `-Djdk.httpclient.keepalive.timeout=30`（秒）降低复用被上游提前关闭的陈旧连接导致的偶发 `IOException` |

`UpstreamRequestFactory` 与发起流程：

1. **多 Key 轮询**：按 `providerId` 在 `ConcurrentHashMap<Long, AtomicInteger>` 维护游标，`idx = Math.floorMod(cursor.getAndIncrement(), activeKeys.size())` 无锁 Round-Robin；active Key 列表为空时在未发头阶段按上游/配置不可用收敛（不换随机 Key 重试）。
2. **请求体改写**：复制原始 body（不污染原 Map），把 `model` 改为 `upstreamModel`；`stream=true` 时保留调用方已有 `stream_options` 其它键并强制合并 `"include_usage": true`。
3. **非流式读取方式**：MVP 统一复用 `fromLineSubscriber` 链路（也可单独用 `ofByteArray()`），在 `onComplete` 时拼接完整行缓冲并 `ObjectMapper.readTree` 解析 `choices` 与 `usage`，用 `deferred.setResult(ResponseEntity.status(status).contentType(APPLICATION_JSON).body(json))` 返回；保证 `onComplete` 刷新无换行尾块。
4. **流式发起**：使用 JDK 21 带队列上限的重载 `httpClient.sendAsync(request, HttpResponse.BodyHandlers.fromLineSubscriber(subscriber, upstreamIoExecutor, 256))`（队列容量 256 行，配合背压防内存膨胀）；`future.thenAccept(resp -> subscriber.onUpstreamHeaders(resp.statusCode()))` 把响应头状态交给状态码闸；`.exceptionally(...)` 仅对非主动取消传输失败调 `session.onUpstreamTransportFailure(err)` 并返回 null；同时注册 `max_exec_seconds` 业务执行超时 Future。严禁用同步 `httpClient.send` 卡住执行线程。

`ChatStreamSession`（执行期会话，不依赖 Servlet 调度逻辑）维护：`estimatedInputTokens`、`lastAuthoritativeTotalTokens`（每次见到非空 `usage` 覆盖，兼容累计 usage 上游）、`outputUtf8Bytes`/输出缓冲、`detachMode`、`callerFinished`（AtomicBoolean）、`leaseReleased`（AtomicBoolean）、`upstreamStoppedFlag`、`disposition` 与 `neverSentToUpstream`。`settleAndReleaseNow()` 第一行用 `leaseReleased.compareAndSet(false,true)` 保证并发租约与 TPM 只释放一次，再取消 `execTimeoutFuture/hardCapFuture`，执行 `releaseAndSettle(lease, tpmActual)`，当 `quotaDeduct > 0` 时提交 `quotaExecutor` 扣减 Redis 额度并发送 `topic_user_quota`（发送失败走有界重试与 30s 活跃用户额度快照对账兜底），最后写唯一一条 `usage_records`、上报 Micrometer 指标、从 `LeaseHeartbeat` 活跃 Map 注销。所有正常/异常/超时/取消分支汇入同一 `finalizeOnce()`。

#### 5.3.4 `SseLineSubscriber` 行解析、背压与状态码闸规格

实现接口 `java.util.concurrent.Flow.Subscriber<String>`，内部回调方法映射如下：

| 方法 / 内部状态 | 处理规则 |
|---|---|
| `onSubscribe(Subscription s)` | 保存 `subscription`，立即 `s.request(1)` 拉取第 1 行 |
| `onUpstreamHeaders(int statusCode)` | 与 `onNext` 共用内部监视器互斥：置 `headersReady=true`；若 `statusCode==429 || statusCode>=500`，置 `failedStatus=true`、`subscription.cancel()`、清空预头缓冲并调 `session.onUpstreamHttpError(statusCode)`（429 触发降容，上游错误绝不自动重试）；否则记录状态，按序回放 `preHeaderLines` 后清空，再 `request(1)` |
| `onNext(String line)` | 行尾 `\n`/`\r\n` 已被 JDK `fromLineSubscriber` 去掉。若 `!headersReady`：队列不足 512 行则暂存 `preHeaderLines`（超 512 行截断保护）并 `request(1)` 返回；若 `failedStatus` 直接返回；否则 `processLine(line)` 后 `request(1)` 拉下一行，不阻塞 IO 线程等客户端 Socket |
| `processLine` SSE 拼装 | `:` 开头注释行直接忽略；空行表示事件结束，若 `dataEventOpen` 则把累积 `dataLines` 交给 `dispatchSseData` 并清空；`data:` 前缀去掉后若首字符是空格再去 1 个空格，多条 `data:` 之间补 `\n`；`event:/id:/retry:` MVP 忽略 |
| `dispatchSseData(payload)` | 调 `session.onUpstreamSseData(payload)`：`[DONE]` 标记正常完成；非 `[DONE]` 解析 JSON，捕获 `usage`（非空即更新权威值），提取 `delta.content/reasoning_content/tool_calls` 累计 UTF-8 字节或文本用于兜底；非 Detach 模式才把原始标准 SSE 帧投递单请求串行写执行器（写时加 `writeLock`），Detach 模式只累计不转发 |
| `onError(Throwable)` | 非主动取消时调 `session.onUpstreamStreamError(t)` 走首包前/首包后错误映射与结算 |
| `onComplete()` | 先 `processLine("")` flush 最后一个未以空行结尾的事件，再调 `session.onUpstreamStreamComplete()` 做权威 usage 结算与正常关流 |
| 取消方法 | 先 `subscription.cancel()`，外层再 `upstreamFuture.cancel(true)` 双保险掐断底层交换与 Socket |

`request(1)` 的自然背压保证上游吐得再快也不会在 JVM 无界堆积；平台回调线程内严禁 `future.get()`、`join()`、`CountDownLatch.await()` 或 `sleep`。

#### 5.3.5 `TokenEstimator`（含 `BigDecimal` 规则）与结算对照表

铁律：`jtokkit` 只做**准入预估/预占**与**断流无 usage 兜底**；一旦拿到上游 `usage`（尾包或非流式 JSON），用户额度扣减与 TPM 修正严格以**上游权威 `usage`** 为准。

`TokenEstimator`（`jtokkit` 原生 API）：`Encodings.newDefaultEncodingRegistry()` 获取 `EncodingRegistry`，`registry.getEncoding(EncodingType.CL100K_BASE)` 获取单例 `Encoding`。

| 计算项 | 精确规则 |
|---|---|
| 纯文本 `estimateTextTokens(text)` | null 或空返回 0；`text.length() <= 100_000` 用 `encoding.encode(text).size()` 精确计算；`> 100_000` 先取 `long utf8Bytes = text.getBytes(StandardCharsets.UTF_8).length`，再用 **`BigDecimal.valueOf(utf8Bytes).divide(new BigDecimal("3.2"), 0, RoundingMode.CEILING).longValueExact()`** 计算 `ceil(utf8Bytes / 3.2)`，禁止用 `double`/`float` 除法后强转 |
| 输入预估 `estimateInputTokens(parts)` | 抽取所有字符串 `message.content` 与多模态数组中的 `text` 片段；结构开销固定为 `parts.size() * 4L + 3L`（每条消息 4 + 引导 3）。拼接文本总长度 `<= 100_000` 时对各文本调精确编码求和并加结构开销；总字符数 `> 100_000` 时，对**整体拼接文本 UTF-8 字节数**用上述 `BigDecimal` + `RoundingMode.CEILING` 公式算一次近似值，再加 `parts.size()*4L + 3L`，禁止逐条编码绕过 100k 阈值 |
| `estTokens` 与预占 | `estOutput = max_tokens`（非 null 优先），否则 `max_completion_tokens`（非 null 次优先），都未传取模型 `max_output_tokens`；`estTokens = inputEst + estOutput`，用于额度预检、单次超组 TPM 判断与 TPM 桶预占 |
| 权威结算（美元三项单价 + 缓存） | `actualInput = prompt_tokens`（缺失用 `inputEst`）；`cachedInput` 依次解析 `prompt_tokens_details.cached_tokens` / `prompt_cache_hit_tokens` / `cache_read_input_tokens` 并钳制在 `[0, actualInput]`；`actualOutput = completion_tokens`（缺失用 `0`）；`actualTotal = total_tokens`（缺失用 `actualInput + actualOutput`）。**TPM 限流仍按 `tpmActual = actualTotal` 保守结算；实际花费由 `TokenSettlementMath` 按 `BigDecimal` 向上取整至 6 位小数计算**：`costUsd = ceil(((actualInput - cachedInput) * inputPrice + cachedInput * cachedInputPrice + actualOutput * outputPrice) / 1,000,000)`；同步提取请求体 `reasoning_effort`（兜底 `reasoning.effort`）落库 `usage_records.reasoning_effort` 并上报 Prometheus `shoebill_cost_usd_total` |
| 无完整 usage 兜底 | 若收到过部分非空累计 `usage`，优先取其最后一个 `total_tokens`；完全没有 `usage` 时，`outputEst` 用累计 UTF-8 字节按 `BigDecimal` 向上取整 `bytes/3.2`（正常短文本可用 `estimateTextTokens`），`tpmActual = 已发到上游 ? inputEst + outputEst : 0` |

| 场景 | 用户额度实扣 `quotaDeductTokens` | TPM 结算 `tpmActual`（多退少补） | 并发租约释放时机 | `usage_records` 口径 |
|---|---|---|---|---|
| 排队取消 / 排队超时 | `0` | 未预占不调 settle；竞态短租约已建则传 `0` 全额退 | 从未占正式并发，短租约立即退 | `caller_cancelled` 或 `rejected`/`queue_timeout` |
| `supports_cancel=true` 取消，已产输出 = 0 | **`0`（零输出免扣）** | 已发到上游按 `inputEst`，未发到上游 `0` | `subscription.cancel()` + `future.cancel(true)` 后立即释放 | `caller_cancelled`、`upstream_stopped=1`、`cost_usd=0.000000` |
| `supports_cancel=true` 取消，已产输出 > 0 | 有 usage 按 `total_tokens`，否则 `inputEst + outputEst` | 同实际已发生 token | 立即取消后释放 | `caller_cancelled`、记录已产输出 token |
| `max_exec_seconds` 超时且可取消 | 同执行中取消（零输出免扣） | 同上 | 立即取消后释放 | `disposition='exec_timeout'`、`reject_reason=NULL`、`upstream_stopped=1` |
| `supports_cancel=false` 取消或超时进入 Detach | 自然读完按完整用量全额扣；硬上限掐断且零输出则 `0`（非零输出按已发生部分结算） | 上游实际跑到自然结束或硬上限时的真实 token | **等自然读完或额外 `+600s` 硬上限强制掐断后才释放**，期间 `LeaseHeartbeat` 每 30s 续租 | 仅 1 行；`disposition` 保持 `caller_cancelled`/`exec_timeout`，`upstream_stopped=0`（自然完）或 `1`（硬上限掐断） |

`cancelByCallerOrTimeout(boolean timeout)` 固定流：① `callerFinished.compareAndSet(false,true)` 保证调用方只收尾一次；② 超时时先 `deliverTimeoutToCaller()`（未写头非流式 HTTP 504 `300003`、流式可未 commit 则 504 否则流内 `300003`），再标 `exec_timeout`；非超时标 `caller_cancelled` 并安静关闭调用方侧；③ `supportsCancel=true` 立即取消上游并 `settleAndReleaseNow()`；④ `supportsCancel=false` 置 `detachMode=true`（后续行只累计 UTF-8 字节/等 usage，绝不写调用方），调度 `non_cancellable_hard_cap_seconds` 硬上限任务，到点强制 `cancel(true)`、置 `upstreamStopped=true` 并 `settleAndReleaseNow()`。并发租约只有 `settleAndReleaseNow` 执行后才从 `activeLeases` 移除。

#### 5.3.6 首包前/首包后错误映射总表

所有对外 `error.code` **统一为 6 位数字字符串**。内部 `usage_records.reject_reason` 与 Prometheus 标签保留稳定英文枚举，方便检索与聚合。

| 阶段 / 触发条件 | 未发 HTTP 头时的响应 | 流式已发 HTTP 200 头后的 SSE 帧 | `usage_records` 口径 | `outcome_class` |
|---|---|---|---|---|
| 1. 单机 QPS 超限（Guava Filter 第一层） | HTTP `429` `code="200001"` | 不可能到 SSE（解析前已拦截） | `disposition='rejected'`、`reject_reason='service_rate_limit'` | `failed` |
| 2. 网关 Key 无效/停用或用户停用 | HTTP `401` `code="100001"`，带 `WWW-Authenticate: Bearer` | 鉴权同步在发头前完成，不出现流中 401 | `reject_reason='invalid_key'` | `excluded` |
| 3. 模型不存在/停用 | HTTP `404` `code="100003"` | 同步拦截，不进流 | `reject_reason='model_not_found'` | `excluded` |
| 4. 用户组未挂载模型（模型权限） | HTTP `403` `code="100004"` | 同步拦截，不进流 | `reject_reason='model_forbidden'` | `excluded` |
| 5. 额度不足 | HTTP `403` `code="100005"`，`error` 附带 `remaining_quota_usd`、`reset_time` | 未发头直接 403；极端已发头则发同 `100005` 流内脱敏帧并关流 | `reject_reason='insufficient_quota'`、`trigger_condition=NULL` | `excluded` |
| 6. 单次预估超组整分钟 TPM | HTTP `429` `code="200002"` | 入队前拒绝，正常不进流 | `reject_reason='single_request_over_tpm'` | `failed` |
| 7. 超单用户排队上限 | HTTP `429` `code="200003"` | 若极端慢入队已发头，流内发 `code="200003"` 帧后 complete | `reject_reason='queue_full'`、`disposition='rejected'` | `failed` |
| **8. 排队超时** | **非流式 HTTP `429` `code="200004"`** | **精确帧 `data: {"error":{"code":"200004","message":"Queue wait timeout exceeded."}}\n\n` 后 complete** | `reject_reason='queue_timeout'`、`disposition='rejected'` | `failed` |
| 9. 排队中调用方主动断开 | 连接已断，无响应包 | 心跳写失败/onError 触发，不向死连接写 | `disposition='caller_cancelled'`、`reject_reason=NULL` | `excluded` |
| 10. 上游 HTTP 429 / 流内限流错误 | 未发头：HTTP `429` 脱敏 JSON `code="300001"`，不原样透传上游敏感正文 | 流内 `code="300001"` 错误帧后关流；触发 `record_upstream_429.lua` | `reject_reason='upstream_rate_limit'`、`disposition='rejected'`，不重试 | `failed` |
| 11. 上游 5xx 或首包前网络失败 / 流中异常断开 | HTTP `502` `code="300002"`（不换 Key 重试） | 流内 `code="300002"` 错误帧后关流 | `reject_reason='upstream_error'`、`disposition='rejected'` | `failed` |
| 12. 执行超 `max_exec_seconds` | HTTP `504` `code="300003"` | 流内 `code="300003"` 错误帧后 complete | `disposition='exec_timeout'`、`reject_reason=NULL` | `failed` |
| 13. 内部依赖故障（Redis/MySQL/MQ `ClientException` 等） | HTTP `503`：固定 `code="500001"` JSON（见下） | 流内 `code="500001"` 通用脱敏错误帧后 complete | `reject_reason='dependency_unavailable'`、`disposition='rejected'` | `failed` |

503 固定响应体（入队投递失败回滚后原样重抛的原始 `ClientException` 也由 `GlobalErrorAdvice` 或异步兜底收敛到这里，任何中间件名字都不出现）：

```json
{"error":{"code":"500001","message":"Service temporarily unavailable, please try again later."}}
```

**首包前后硬规则**：
- 首包前（尚未向 Socket flush 任何字节）：可自由设置 HTTP 状态码并输出普通 JSON body。流式在 MQ 投递成功前不发首行心跳，保证入队 `ClientException` 能回标准 HTTP 503。
- 首包后（首行 `: keepalive` 或首个上游 chunk 已 flush，HTTP 状态固化为 200）：任何分支**禁止**再 `response.setStatus(...)` 或抛给容器默认错误页（会触发 `IllegalStateException: response already committed`）。统一走唯一方法 `writeStreamErrorAndComplete(pr, code, message)`：内部在 `synchronized(pr.writeLock)` 中检查并置位 `streamEnded`，写 `data: {"error":{...}}\n\n`、flush、再 `complete`，防止写两次或帧交错。

#### 5.3.7 管理后台同步接入与 `AdminTokenInterceptor`

`/admin/api/**` 与异步聊天相反，全部采用普通同步 Spring MVC `@RestController` + 原生 MyBatis Mapper（管理端 QPS 低，事务与异常链路直观）。不使用 Bean Validation 注解框架，参数非空、范围、枚举白名单与业务不变量全部在 Controller 入参规范化和 `*AdminService` 中显式检查，参数错误返回 HTTP 400 `code="400001"`；百分比总和超 100% 返回 HTTP 400 `code="400002"`；`tryLock` 返回 false（锁被占用）返回 HTTP 409 `code="400006"`；抢锁抛 `RedissonException` 属依赖故障返回 503 `500001`，**不可误判为 409**。

`AdminTokenInterceptor implements HandlerInterceptor` 规格：
- 配置项 `shoebill.security.admin-token`：非空时，拦截所有 `/admin/api/**`，接受 `X-Admin-Token: <token>` 或 `Authorization: Bearer <token>`（`X-Admin-Token` 优先）；候选值转 UTF-8 字节与配置用 `MessageDigest.isEqual` 常量时间比较。失败返回 HTTP 401、`application/json;charset=UTF-8`，响应体精确为 `{"error":{"code":"100002","message":"Unauthorized"}}`，`preHandle` 返回 false。
- 配置为空：按内网免登约定直接放行（生产仅允许公司内网网段访问）。
- WebMvc 注册 `addPathPatterns("/admin/api/**")`；`/admin` 不在 `/v1/` 单机 QPS Filter 的拦截路径内。全局 `@RestControllerAdvice` 捕获 `RedissonException`、`DataAccessException`、`SQLException`、`PersistenceException` 与 RocketMQ `ClientException`，返回 HTTP 503 固定 `500001` 脱敏 JSON，完整堆栈只写服务端 SLF4J 日志。

---

## 6. Micrometer 监控大盘、管理后台、`web/` 前端与 Mock 压测方案

### 6.1 业务数字场景与数据链路

压测脚本以固定随机种子向 2 个网关实例发 **1,000 个请求**（混合正常完成、排队超时、额度不足 403、执行中取消与上游 429）。压测结束并等待 3 个抓取周期后：以 Mock 上游 `GET /_mock/stats` 的地面真值与客户端实际收到结果对比 Prometheus 的 `shoebill_requests_total`、`shoebill_upstream_429_total`，数量误差必须 **≤ ±5%**；停机排空完成后，MySQL `usage_records` 终态记录数必须与已终结请求精确一致（每条最多 1 行）。允许在途差来自异步额度回写与 Prometheus 抓取窗口，不允许长期漂移。

管理员打开「限流大盘」Tab：上半屏是 Grafana 匿名只读 `<iframe>`，下半屏是网关 `/admin/api/dashboard/live` 每 5s 返回的实时表格。因为 Prometheus 标签严禁 `user_id`，「张三当前占 2 个并发、排 3 个请求」这类用户级明细直接由后端 `LiveStatusProvider` 读 Redis ZSET 与排队快照生成，不查 Prometheus 高基数序列。

```mermaid
sequenceDiagram
  autonumber
  participant B as 管理员浏览器
  participant W as Spring Boot 与 Reporter
  participant R as Redis ZSET 与快照
  participant P as Prometheus
  participant G as Grafana
  participant DB as MySQL MyBatis
  loop 每 2s CapacitySyncTask
    W->>R: 清过期 score 后 ZCARD 与读降容因子
    W->>W: 写 AtomicLong Gauge 持有者
  end
  P->>W: GET /actuator/prometheus 每 5s Pull
  W-->>P: Prometheus 文本指标
  B->>W: GET /admin/api/settings 读取 grafana_embed_url
  B->>G: iframe 带 kiosk 匿名加载
  G->>P: 执行 9 组 PromQL
  G-->>B: 匿名渲染趋势面板
  loop 每 5s
    B->>W: GET /admin/api/dashboard/live
    W->>R: 读并发 ZCARD 与用户排队快照
    W-->>B: 组与模型容量及用户级 JSON
  end
  B->>W: GET /admin/api/records 分页筛选
  W->>DB: MyBatis 普通 SELECT 走时间索引
  W-->>B: 分页 JSON 或 503 code=500001
```

### 6.2 Micrometer 13 个指标、Reporter 与容量同步规格

开启端点（写入 `application.properties`）：`management.endpoints.web.exposure.include=health,info,prometheus`，抓取地址 `http://{gateway}:8080/actuator/prometheus`，由 `PrometheusMeterRegistry` 自动暴露。

- **标签白名单铁律**：只允许 `model`、`group`、`provider`、`disposition`、`reject_reason`、`trigger_condition`、`outcome_class`、`instance`（以及固定的低基数 `application`）。**严禁 `user_id`、`api_key_id`、`request_id`**。枚举值只能来自代码常量或已落库策略快照；未匹配模型/组/供应商统一传 `"unknown"`，可空原因传 `"none"`，绝不把用户任意输入塞进标签。
- Micrometer NamingConvention 自动把 `.` 转 `_`，并为 Counter 加 `_total`、Timer 加 `_seconds`、直方图加 `_bucket/_sum/_count`。

| Prometheus 暴露指标名 | Micrometer 注册名与类型 | Labels | Buckets / 说明 |
|---|---|---|---|
| `shoebill_requests_total` | `Counter.builder("shoebill.requests")` | `model,group,provider,disposition,reject_reason,trigger_condition,outcome_class` | 终态只 `increment()` 一次；空标签用 `none` |
| `shoebill_queue_enqueued_total` | `Counter.builder("shoebill.queue.enqueued")` | `model,group,trigger_condition` | 成功入队次数与触发条件分布 |
| `shoebill_service_qps_rejected_total` | `Counter.builder("shoebill.service.qps.rejected")` | `instance` | 第一层 Guava 单机 QPS 拒绝次数 |
| `shoebill_upstream_429_total` | `Counter.builder("shoebill.upstream.429")` | `model,provider` | 上游厂商 429，与网关限流分开 |
| `shoebill_exec_duration_seconds` | `Timer.builder("shoebill.exec.duration")` | `model,group` | SLO 秒桶：0.1, 0.5, 1, 2, 5, 10, 20, 30, 60, 120, 300, 600（租约持有时长） |
| `shoebill_queue_wait_seconds` | `Timer.builder("shoebill.queue.wait")` | `model,group` | SLO 秒桶：0.05, 0.2, 0.5, 1, 2, 5, 10, 30, 60, 180, 600 |
| `shoebill_model_configured_concurrency` | `Gauge.builder("shoebill.model.configured.concurrency",...)` | `model` | 模型配置总并发 |
| `shoebill_model_available_concurrency` | `Gauge.builder("shoebill.model.available.concurrency",...)` | `model` | `max(1, floor(total × factor))` 实时可用并发 |
| `shoebill_model_active_concurrency` | `Gauge.builder("shoebill.model.active.concurrency",...)` | `model` | 模型所有组活跃并发之和 |
| `shoebill_group_configured_concurrency` | `Gauge.builder("shoebill.group.configured.concurrency",...)` | `model,group` | 组配置并发（至少 1） |
| `shoebill_group_available_concurrency` | `Gauge.builder("shoebill.group.available.concurrency",...)` | `model,group` | 含降容的折后可用组并发（至少 1） |
| `shoebill_group_active_concurrency` | `Gauge.builder("shoebill.group.active.concurrency",...)` | `model,group` | 清过期 score 后 `ZCARD(shoebill:conc:g:{g}:m:{m})` |
| `shoebill_instance_queued_requests` | `Gauge.builder("shoebill.instance.queued.requests",...)` | `model,group,instance` | 每 2s 刷新的本实例该组模型在途排队数 |

Timer 注册通过 `.serviceLevelObjectives(Duration...)` 传上表完整 SLO Duration 列表。部署后用 `curl /actuator/prometheus` 检查 `shoebill_exec_duration_seconds_bucket` 与 `shoebill_queue_wait_seconds_bucket` 的实际 `_seconds_bucket` 后缀和 `le` 边界，确保 Grafana 查询一致。

**`ShoebillReporterImpl` 结构化契约**（叶子模块，只依赖 Micrometer 类型、`RedissonClient` 与注入的接口/函数回调，不 import gateway 或 `ShoebillProperties`）：

| 方法 / 内部结构 | 实现规格 |
|---|---|
| 构造与缓存 | 构造参数为 `MeterRegistry`、`instanceId`、`LiveStatusProvider`；内部用 `ConcurrentHashMap<String, Counter>`、`ConcurrentHashMap<String, Timer>`、`ConcurrentHashMap<String, AtomicLong>` 缓存句柄（key = 指标名 + 排序后标签键值），避免热路径重复注册；`safe(v, fallback)` 把 null/空白映射为 `fallback` |
| `recordRequest(RequestMetricEvent e)` | `shoebill.requests` 按白名单标签 `increment()` 一次；`queueWaitMs > 0` 时记录 `shoebill.queue.wait`；`execDurationMs > 0` 且 `disposition` 属于 `direct_allow/queued_allow/exec_timeout` 时记录 `shoebill.exec.duration` |
| `recordServiceQpsRejected()` | 给 `shoebill.service.qps.rejected`（带 `instance`）+1；同时给 `shoebill.requests` 记一条 `model/group/provider=unknown`、`disposition=rejected`、`reject_reason=service_rate_limit`、`trigger_condition=none`、`outcome_class=failed`，调用方不再二次 `recordRequest`，防漏分母或双计 |
| `recordQueueEnqueued` / `recordUpstream429` | 分别给 `shoebill.queue.enqueued`（model/group/triggerCondition）和 `shoebill.upstream.429`（model/provider）加 1 |
| `putGauge` / `refreshCapacityGauges(rows)` | Gauge 背后用预注册的 `AtomicLong` 持有者支撑，Prometheus 抓取时只读内存值；按行刷新模型 3 个 Gauge，非空组再刷新组 3 个 Gauge 与 `instance_queued_requests` |
| `getLiveStatus()` | 委托注入的 `LiveStatusProvider.current()`（内部 `LiveStatsReader` 读 Redis ZSET、降容 Hash 与用户排队快照） |

Bean 装配：在 `gateway.config` 中显式 `@Bean` 创建 `ShoebillReporter` 并传入 `MeterRegistry` 与 `p.instance().id()`，不给 `ShoebillReporterImpl` 标组件扫描注解，守住模块 `allowedDependencies` 边界。

**`CapacitySyncTask` 每 2s 容量同步规格**：放在 reporter 模块，注入 `MeterRegistry`、`RedissonClient` 与 `ConfigCapacityProvider` 函数接口；通过 `@EnableScheduling` 配合 `@Scheduled(fixedDelay = 2000)`（或直接共享调度池）执行：① 读取全部模型/组 `(modelId, modelCode, configuredConc, groupId, groupName, groupPercent)` 配置快照；② 对 `shoebill:conc:g:{g}:m:{m}` 先移除 score 早于当前时间的过期成员再 `ZCARD`；③ 读 `shoebill:downscale:m:{modelId}` 的 `anchor_factor` 与 `last_429_ms`，按第 3 章同一惰性恢复公式计算 factor（最低 0.5，无新 429 每满 60s 恢复 0.1）；④ 计算模型/组 available 与 active 并刷新 Gauge `AtomicLong`；⑤ 汇总本机队列计数更新 `instance_queued_requests`。

**`outcome_class` 精确映射**（成功率 = 上游正常完成 ÷（所有请求 − 额度不足 − 调用方取消 − 401/403/404））：

| `outcome_class` | 包含终态 | 在成功率公式中的角色 |
|---|---|---|
| `upstream_ok` | 上游正常完成（`disposition` 为 `direct_allow` 或 `queued_allow` 且 `isUpstreamCompleted=true`） | 分子 |
| `excluded` | `invalid_key`（401 `100001`）、`model_not_found`（404 `100003`）、`model_forbidden`（403 `100004`）、`insufficient_quota`（403 `100005`）及所有 `caller_cancelled` | 从分母剔除 |
| `failed` | 单机 QPS `200001`、单次超 TPM `200002`、排队满 `200003`、排队超时 `200004`、上游 429 `300001`、上游错误 `300002`、执行超时 `300003`、依赖不可用 `500001` | 留在分母但不进分子 |

### 6.3 9 组 PromQL、Prometheus/Grafana 配置与 Admin/Web/Mock/验收契约

#### 6.3.1 全部 9 组核心 PromQL（可直接放入 Grafana Dashboard JSON）

```promql
# 1. PRD 成功率（按模型 + 用户组；分母排除 excluded；无数据时面板 No value 显示 0% 或 —）
sum by (model, group) (increase(shoebill_requests_total{outcome_class="upstream_ok"}[5m]))
/
sum by (model, group) (increase(shoebill_requests_total{outcome_class!="excluded"}[5m]))

# 2. 触发限流总量拆分（额度不足 trigger_condition 为 none，天然不混入）
sum by (trigger_condition) (increase(shoebill_requests_total{trigger_condition!="none"}[5m]))

# 3. 网关侧各类拒绝原因次数（含单机 QPS、单次超 TPM、排队满、超时、上游与依赖错误）
sum by (reject_reason, disposition) (increase(shoebill_requests_total{disposition="rejected"}[5m]))

# 4. 排队后放行数量与排队超时拒绝数量
sum by (model, group) (increase(shoebill_requests_total{disposition="queued_allow"}[5m]))
sum by (model, group) (increase(shoebill_requests_total{reject_reason="queue_timeout"}[5m]))

# 5. 服务层单机 QPS 拦截与上游 429 分开独立统计
sum by (instance) (increase(shoebill_service_qps_rejected_total[5m]))
sum by (model, provider) (increase(shoebill_upstream_429_total[5m]))

# 6. 当前可用并发 vs 配置并发（模型 + 用户组）
shoebill_model_available_concurrency
shoebill_model_configured_concurrency
shoebill_group_available_concurrency
shoebill_group_configured_concurrency

# 7. 当前活跃占用并发与各实例排队数（sum 后为集群排队趋势）
shoebill_group_active_concurrency
sum by (model, group) (shoebill_instance_queued_requests)

# 8. 执行时长平均、P95、P99、P999 与执行超时次数
sum by (model, group) (rate(shoebill_exec_duration_seconds_sum[5m])) / sum by (model, group) (rate(shoebill_exec_duration_seconds_count[5m]))
histogram_quantile(0.95, sum by (model, group, le) (rate(shoebill_exec_duration_seconds_bucket[5m])))
histogram_quantile(0.99, sum by (model, group, le) (rate(shoebill_exec_duration_seconds_bucket[5m])))
histogram_quantile(0.999, sum by (model, group, le) (rate(shoebill_exec_duration_seconds_bucket[5m])))
sum by (model, group) (increase(shoebill_requests_total{disposition="exec_timeout"}[5m]))

# 9. 单独展示额度不足次数与调用方取消次数（均不混入触发限流）
sum by (model, group) (increase(shoebill_requests_total{reject_reason="insufficient_quota"}[5m]))
sum by (model, group) (increase(shoebill_requests_total{disposition="caller_cancelled"}[5m]))
```

Grafana 面板建议：成功率面板 Unit 设 `percentunit`，`No value` 设为 `0%` 或 `—`，避免刚启动无数据时显示 `NaN`。

#### 6.3.2 Prometheus 抓取与 Grafana 匿名只读嵌入

合并到现有 Prometheus 服务配置文件的抓取段如下（修改后 reload Prometheus）：

```text
scrape_configs:
  - job_name: shoebill-gateway
    scrape_interval: 5s
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ['gateway-1.internal:8080', 'gateway-2.internal:8080']
```

- Grafana 容器环境变量：`GF_AUTH_ANONYMOUS_ENABLED=true`、`GF_AUTH_ANONYMOUS_ORG_ROLE=Viewer`、`GF_SECURITY_ALLOW_EMBEDDING=true`。
- 交付物 `docs/grafana-shoebill-dashboard.json` 在 Day 2 实施时产出（本次文档编写不创建该文件）。导入现有 Grafana 后复制带 `kiosk` 的 URL，如 `http://grafana.internal:3000/d/shoebill-mvp?orgId=1&kiosk&refresh=5s`，在「系统设置」写入 `gateway_settings.grafana_embed_url`。
- 前端仅在 `grafanaEmbedUrl` 非空时渲染 `<iframe src={grafanaEmbedUrl} className="h-[720px] w-full rounded-lg border border-slate-200" />`，为空时显示中文配置引导卡片。URL 只来自后台接口，绝不读取浏览器 URL 查询参数拼进 iframe `src`（防嵌套钓鱼）。

#### 6.3.3 `/admin/api/*` 完整接口分组表（全部同步 + 原生 MyBatis）

统一约定：鉴权失败 HTTP 401 `code="100002"`；参数不合法 HTTP 400 `code="400001"`；百分比总和超 100% HTTP 400 `code="400002"`；抢锁 `tryLock` 返回 false HTTP 409 `code="400006"`；DB/Redis 异常 HTTP 503 `code="500001"`。

| 分组 | 方法与路径 | 业务约束与 MyBatis 操作说明 |
|---|---|---|
| 实时大盘状态 | `GET /admin/api/dashboard/live` | 返回模型/组「配置、可用、活跃并发与排队数」及用户级并发/排队列表（`ShoebillReporter.getLiveStatus()`），前端 5s 轮询 |
| 使用记录 | `GET /admin/api/records` | 参数 `page`、`pageSize`（默认 20、最大 200）、`startTime`、`endTime`（`yyyy-MM-dd HH:mm:ss`）、`apiKeyId`、`userId`、`groupId`、`modelId`、`disposition`、`rejectReason`、`triggerCondition`、`reasoningEffort`（支持 `__none__` 匹配 `NULL`）、`search`（覆盖 `request_id`/`model_code`/`reasoning_effort`/用户名/Key 前缀）；XML `<where>` 动态条件走 `idx_*_time` 索引分页 |
| 用户组与容量 | `GET/POST /admin/api/groups`；`PUT/DELETE /admin/api/groups/{id}`；`GET/PUT/DELETE /admin/api/group-models` | 默认组防删、名称查重；挂载与占比统一走 `GroupAdminService`（Redisson `RLock` 参数 `tryLock(500, 3000, MILLISECONDS)` + Java BigDecimal/整数精确求和 `<=100%` + MyBatis INSERT/UPDATE）；冲突码 `400001/400002/400006`；成功后刷新本地快照并向 `shoebill:pubsub:config_reload` 发布 `config_reload` |
| 供应商与上游 Key | `GET/POST /admin/api/providers`；`PUT/DELETE /admin/api/providers/{id}`；`GET/POST /admin/api/providers/{id}/keys`；`PUT/DELETE /admin/api/provider-keys/{id}` | 维护 `base_url`、`supports_cancel` 与多 Key；上游 Key 只回 `****` + 尾 4 位掩码，显式传新明文才更新；有 active 模型引用时禁止物理删除（先停用） |
| 模型容量 | `GET/POST /admin/api/models`；`PUT/DELETE /admin/api/models/{id}` | 显式校验 `max_wait_seconds` 1~600、`default_user_concurrency` ≥1（建议 ≤ 总并发一半）、`max_output_tokens` > 0、`max_exec_seconds` > 0（违反返回 `400001`）；写后刷新快照并广播 `config_reload` |
| 用户 / Key / 额度 | `GET/POST /admin/api/users`；`PUT /admin/api/users/{id}`；`POST /admin/api/keys`；`PUT /admin/api/keys/{id}`；`DELETE /admin/api/keys/{id}` | 设置/重置额度写当前 `quota_window_start_time`、`quota_used=0` 并调 Lua `mode='reset'`；`POST /keys` 用 `SecureRandom` 生成明文，仅本次响应 `plainKey` 返回一次；删除 Key 软删 `status='deleted'`；写后广播 `config_reload` |
| 全局设置 | `GET /admin/api/settings`；`PUT /admin/api/settings` | 只允许修改 **7 个白名单 key**：`service_qps_limit`、`grafana_embed_url`、`default_max_exec_seconds`、`default_max_wait_seconds`、`default_user_queue_limit`、`non_cancellable_hard_cap_seconds`、`starvation_protect_seconds`；按 `value_type` 校验范围，普通 UPDATE 后刷新快照、调 `rateLimiter.setRate` 并广播 `config_reload` |

#### 6.3.4 `web/` 前端与 Spring Boot 同源托管

- 技术栈：React 18+、Vite、TypeScript、Tailwind CSS；自建轻量 Tab 导航、表格、抽屉表单、Modal、Toast，前后端仅以 HTTP JSON 解耦。
- 开发期：`cd web && npm run dev`（默认 5173），在 `vite.config.ts` 把 `/admin`、`/v1` 代理到 `http://127.0.0.1:8080`。
- 生产期：`npm run build` 的 `dist/` 通过 Vite `build.outDir` 指向 `../backend/src/main/resources/static`（`emptyOutDir: true`）或 Maven `maven-resources-plugin` 在 `process-resources` 拷贝。最终打成一个 Spring Boot 可执行 jar，`java -jar` 在 8080 同源访问，无需独立 Web 服务器。MVP 前端用 hash 路由（如 `#/dashboard`）免配 SPA 回退；若改 History 路由，用 `@Controller` 对非 `/v1`、`/admin/api`、`/actuator`、`/internal` 的 GET 转发 `forward:/index.html`。
- Token 与错误提示：首次收到 401 `100002` 弹窗输入管理员 Token，存 `localStorage`，后续 `fetch` 自动带 `X-Admin-Token`；收到 503 `500001` 只 Toast「服务暂时不可用，请稍后重试」，绝不展示堆栈或底层 SQL/IP。

#### 6.3.5 `web/` 6 Tab 信息架构表

| 序号 / Tab | 页面核心内容 | 交互与接口 |
|---|---|---|
| Tab 1 限流大盘 | 上半 Grafana `<iframe>`；下半模型/组配置 vs 可用并发表（标出降容）与用户级实时并发/排队表 | 读 `grafana_embed_url`；5s 轮询 `GET /admin/api/dashboard/live` |
| Tab 2 使用记录 | 时间、Key、用户、组、模型、处置、拒绝原因、推理强度筛选 + 11 列分页表（保留 Token 入/出含缓存，新增推理强度与本次花费 USD，另有排队/执行耗时、上游是否停止） | `GET /admin/api/records`；内部原因码映射中文（`dependency_unavailable` 显示「服务依赖暂不可用」，不显示底层报错） |
| Tab 3 用户组与容量 | 组列表（默认组不可删）、成员数、挂载模型卡片、占比与折算并发/RPM/TPM 预览、已分配进度条 | `groups` CRUD、`PUT/DELETE /admin/api/group-models`；前端预校验总和 ≤100，后端 `GroupAdminService` 最终裁决（`400002`） |
| Tab 4 供应商与模型 | 供应商（`base_url`、`supports_cancel` 开关、Key 掩码）+ 模型列表与编辑抽屉 | `providers`、`provider-keys`、`models` CRUD |
| Tab 5 用户 / Key / 额度 | 用户表（组下拉、`5h`/`1w`/`1m` 周期、额度上限、已用/剩余进度条、下次重置时间）+ 展开 Key 列表 | `users`、`keys`；签发弹窗一次性展示完整 `plainKey` + 复制按钮，提示关闭后不再显示 |
| Tab 6 系统设置 | 7 个 `gateway_settings` 表单项 + 当前实例 ID | `GET/PUT /admin/api/settings`；保存提示「已广播热更新至全部网关实例」 |

#### 6.3.6 `MockUpstreamApplication`（端口 `18081`）行为规格

- 独立入口 `com.shoebill.mockupstream.MockUpstreamApplication`：默认属性 `server.port=18081`、`spring.profiles.active=mock-upstream`，并强制 `spring.threads.virtual.enabled=false`。包下 `MockUpstreamController` 与配置类标注 `@Profile("mock-upstream")`，正常启动网关主类不会装配 Mock 接口。
- 启动方式：IDE 直接运行 `main()`；或 `cd backend && mvn spring-boot:run -Dspring-boot.run.main-class=com.shoebill.mockupstream.MockUpstreamApplication`；打包后可用 Spring Boot `PropertiesLauncher` 指定 `loader.main=com.shoebill.mockupstream.MockUpstreamApplication` 并以参数 `--spring.profiles.active=mock-upstream --server.port=18081` 启动。

| 接口 / 机制 | 行为契约 |
|---|---|
| `POST /v1/chat/completions` 鉴权与命中规则 | 记录 `Authorization` 上游 Key 指纹/序号以验证多 Key Round-Robin 均匀度；按 `/_mock/config` 规则按精确 `model` 或 `"*"` 通配匹配当前配置 |
| 首包前故障注入 | 命中 `rate429PreFirstByte`：按调度延迟后返回 HTTP 429（OpenAI 风格 rate limit JSON 与 `Retry-After`），账本 `http429Sent+1`；命中 `rate5xx`：返回 HTTP 500 或 502，`http5xxSent+1` |
| 正常生成与 usage | 先等 `firstByteDelayMs`（默认 200ms，可设为大于网关 `max_exec_seconds` 测首包前超时），再按 `tokenIntervalMs`（或由 `outputDurationMs` 分摊）吐固定小词（如 `"hello "`），精确产出 `outputTokens` 个；流式且请求带 `stream_options.include_usage=true` 时，末尾额外发 `{"id":"...","choices":[],"usage":{"prompt_tokens":...,"completion_tokens":N,"total_tokens":...}}` 再发 `data: [DONE]\n\n` |
| 流中错误 | 按概率 `rate429MidStream` 在吐出若干帧后发送流内错误事件并提前结束，验证流中错误收敛 |
| 非阻塞调度 | 用共享 `ScheduledExecutorService` 排程每个分片，Controller 与调度任务均不 `Thread.sleep` 挂住工作线程 |
| `supportsCancel=true` 模拟 | 监听 `AsyncContext` 断开或写出 `IOException`，立即停止后续分片任务；账本 `clientAbortedSeen+1`、`cancelStoppedGeneration+1` |
| `supportsCancel=false` 模拟 | 即使网关断开 Socket 或写帧报错，仍按原计划跑完所有 `outputTokens`（写失败静默吞掉、不中断生成计时）；记 `clientAbortedSeen+1` 并最终 `completedGeneration+1`，为第 12 条验收提供地面真值 |
| `POST /_mock/config` | 更新 JSON 配置：`latencyMs`、`firstByteDelayMs`、`outputTokens`、`tokenIntervalMs`、`rate429PreFirstByte`、`rate429MidStream`、`rate5xx`、`supportsCancel`、`cacheHitRatio`（0~1）、`seed`（并可指定 model 匹配键） |
| `POST /_mock/reset` | 取消所有未完成排程任务，恢复默认配置并清零所有账本计数器 |
| `GET /_mock/stats` | 返回 `receivedTotal`、`http200Started`、`http429Sent`、`http5xxSent`、`clientAbortedSeen`、`completedGeneration`、`stillStreaming` 与最近 200 条连接明细（`startedAtMs, endedAtMs, aborted, completed, generatedTokens`） |

#### 6.3.7 PRD 6A 12 条验收矩阵

| # | PRD 验收标准 | Mock 与参数配置 | 自动化断言判定条件 |
|---|---|---|---|
| **1** | 组容量满后排队；超最长等待拒绝并记录正确原因 | 组并发设 2；Mock `firstByteDelayMs/latencyMs=5000`；用户并发打 6 个，`max_wait_seconds=3`；分别测 `stream=false/true` | 前 2 个放行，其余排队。非流式到点返回 HTTP `429` 且 `code="200004"`；流式排队期先收 `: keepalive`（SDK 不当正文），到点收到精确流内 `code="200004"` error 帧后关闭；`usage_records` 为 `rejected`/`queue_timeout` |
| **2** | 老用户积压时新用户能在下一个空位放行（公共排队预留除外） | 老用户 A 仅因 `user_concurrency_limit=2` 积压 10 条；组并发 20，`pub_waiters` 为空；新用户 B 后发 1 条 | A 只进 `waiters:u` 不进 `pub_waiters`；B 直接 `DIRECT_GRANTED`（`disposition='direct_allow'`、`queue_wait_ms=0`），不排在 A 后 |
| **3** | 单用户并发上限生效，超出排队不直接失败 | 单用户并发 2、组总并发充足、`user_queue_limit=100`；同用户并发发 5 个慢请求 | 同时刻该用户并发 ZSET `ZCARD <= 2`；其余进入队列；前序结束后经同 `liteTopic` FIFO 与 `grant_queued` 按序放行，终态 `queued_allow` |
| **4** | 额度不足 403 告知剩余金额且不计触发限流；未挂载模型 403 原因不同 | 用户剩余额度 `$0.00`，继续发起请求；同组 Key 调未挂载模型 | 前者 HTTP `403` `code="100005"`，含 `remaining_quota_usd` 与 `reset_time`，`reject_reason='insufficient_quota'`、`trigger_condition=NULL`；后者 HTTP `403` `code="100004"`、`reject_reason='model_forbidden'`；两者 `outcome_class='excluded'` |
| **5** | 上游 429 不重试；×0.8（最低 50%）降容、1 分钟无 429 每分钟恢复 10%；大盘分开统计 | 总并发 20，组 A 70%/B 30%；Mock 首包前 429 概率 1，按 >2s 间隔打 3 次后关闭 429 | 网关返回 HTTP 429 `code="300001"`，Mock 每请求只收到 1 次；冷却期外 factor `1.0→0.8→0.64`、下限 `0.5`；组有效并发按比例缩至约 12/5、9/4 等且 RPM/TPM 不变；静默 60s 后每分钟 +0.1 恢复；`shoebill_upstream_429_total` 独立增长 |
| **6** | 排队中取消、执行中取消均正确出队/释放、修正 TPM、扣额并写记录 | ① 排队 1s 断连；② 可取消慢流收到若干帧后断；③ 首字前零输出断；④ 非流式排队超时 | ① 最迟 5s（目标下一心跳）触发 `cancel_ticket`、ZSET 移除、`caller_cancelled` 0 扣额；② `future.cancel(true)` + `Subscription.cancel()` 后并发 ZSET 立即 -1，按已产部分结算；③ `cost_usd=0.000000`；每条请求 `usage_records` 仅 1 行 |
| **7** | 大盘与压测误差 ±5%，Grafana 匿名只读，Prometheus 可采集 | 固定种子 1,000 个混合请求，压测后等 3 个抓取周期 | Prometheus Target UP；`/actuator/prometheus` 与 PromQL 结果对比客户端结果及 Mock `/_mock/stats` 误差 ≤5%；Grafana `<iframe>` 匿名 Viewer 正常加载不跳登录页 |
| **8** | 某用户单用户上限排队时，同组其他用户在有余量时直接放行 | 用户 A 打满并发 2 并续排 5 条；组总并发 20；用户 B 发请求 | 无公共预留锁时 B 直接放行（`pub_waiters` 为 0），首字节接近直连基线，`disposition='direct_allow'`、`queue_wait_ms=0` |
| **9** | 公共排队者存在时新请求不得插队；饥饿保护与防小请求抢占；单次超组 TPM 直接 429 | 组 TPM 60,000，当前桶 10,000，A 队头预估 40,000 等回填；B 连发 500 token 小请求；另发 80,000 超大请求 | B 的小请求在 `pub_waiters` 非空时全部入队且在 A 前不放行；A 满 10s（`starvation_protect_seconds`）拿 `shoebill:reserve` 锁，其他队头 `SUSPEND_RESERVED` 让路，A 攒够容量优先放行；80,000 请求直接 HTTP `429` `code="200002"` 且不入 MQ |
| **10** | 超单用户排队上限返回 429「排队已满」 | `user_queue_limit=5`、单用户并发 1，瞬间发 12 个慢请求 | 除 1 个运行中与 5 个排队中外，其余立即 HTTP `429` 且 `code="200003"`，`reject_reason='queue_full'`，未产生多余 MQ 排号消息 |
| **11** | 用户组按百分比硬隔离（总和 ≤100%）不借用；组内公平出队；并发修改不破 100% | A 70%、B 30%，尝试给 C 配 20%（总 120%）；10 线程并发 `PUT /admin/api/group-models` | 120% 返回 HTTP `400` 且 `code="400002"`（参数格式错误为 `400001`）；并发修改后 MySQL `SUM(capacity_percent)` **始终 ≤100**（RLock 生效，锁忙返回 `409` `code="400006"`）；模型满时 A 排队不影响 B 在 30% 配额内放行 |
| **12** | 不可取消上游在超时/取消后先返回调用方，并发等上游结束或硬上限才释放 | `supports_cancel=false`，Mock 总生成 8s，模型 `max_exec_seconds=3s`；另设 `non_cancellable_hard_cap_seconds=4s` | 第 3s 调用方收 HTTP `504` `code="300003"`（或流内 `300003`）；到 Mock 第 8s 完成前并发 ZSET `ZCARD` 不减少且持续续租，`usage_records` 未提前写；第 8s 读完释放并发、`upstream_stopped=0`、按完整 token 扣额并落唯一记录；硬上限 4s 用例到点强掐释放且 `upstream_stopped=1` |

---

## 7. Java 21 版 2 天 MVP 实施排期与高危工程注意事项

### 7.1 2 天交付目标与确定性原则

2 天 MVP 最大底座风险是 **RocketMQ 5.5 LiteTopic 的真实消费与 `ConsumeResultSuspend` 挂起语义**。若部署的开源版本把 SUSPEND 退化成普通失败重试（累加 `deliveryAttempt`、超期进 DLQ），基于「挂起 100~300ms 等容量」的调度模型就会失效。

因此 **Day 1 09:30 第一件事**是启动独立 `VerifyLiteTopicRunner` 连接真实 RocketMQ 5.5 Proxy/Broker，跑 7.3 节 **6 项实测断言**（含 `topic_user_quota` 的 FIFO 局部有序验证）。600s 连续挂起需要 **10 分钟真实墙钟时间**，后台运行期间并行搭 Maven/Modulith 骨架、9 张表 DDL 与 MyBatis XML；10:00 查看结果，**6 项全 PASS 才允许进入下午 Lua 与消费矩阵开发**，任一不符立即对齐 SDK/Broker 小版本或参数，绝不带病盖楼。

### 7.2 Day 1 / Day 2 里程碑流程图

```mermaid
flowchart LR
  subgraph D1["Day 1：Java 21 骨架 + MQ 实测 + 限流核心"]
    M1["09:30~09:45 硬门槛<br/>启动 VerifyLiteTopicRunner<br/>topic_ratelimit_verify 与 topic_user_quota 实测"]
    M1P["09:30~10:00 并行骨架<br/>Zulu 21.0.12 + Maven 3.9+<br/>Modulith 4 模块与架构测试"]
    M2["10:00~12:00 硬门槛裁决<br/>6 项断言全 PASS 才放行"]
    B1["10:00~12:00 DB 与配置<br/>9 张表 DDL + 原生 MyBatis<br/>application.properties 与 application-local.properties"]
    B2["13:00~16:00 限流核心<br/>Guava QPS 与 7 个 Lua 脚本<br/>RLock 占比与 15s 短租约"]
    B3["16:00~19:00 排队矩阵与回程<br/>LitePushConsumer + RTopic 订阅<br/>回程 CAS 扩 90s 与 410 回滚"]
    M1 --> M2
    M1P --> B1
    M2 --> B2
    B1 --> B2
    B2 --> B3
  end
  subgraph D2["Day 2：流式代理闭环 + 报表前端 + 验收"]
    C1["09:30~12:30 异步 Web 与上游流<br/>SseEmitter + DeferredResult<br/>HttpClient sendAsync 与 Detach"]
    C2["13:30~15:30 额度回写与监控<br/>topic_user_quota 回写 + UsageRecordWriter<br/>Micrometer + PromQL + Grafana"]
    C3["15:30~17:00 后台与 6 Tab<br/>Admin API + RLock<br/>web 同源打包 + Mock 18081"]
    C4["17:00~19:00 双实例全量验收<br/>PRD 6A 12 条矩阵<br/>±5% 对账 + 真实上游冒烟"]
    C1 --> C2
    C2 --> C3
    C3 --> C4
  end
  B3 --> C1
```

### 7.3 精确到半天的排期、6 项实测断言与 10 条红线

#### 7.3.1 Day 1 实施排期表（Java 21 + Spring Boot 3.3 + Spring Modulith）

| 时间段 | 工作包与位置 | 具体交付物 | 完成判定（DoD） |
|---|---|---|---|
| **Day 1 上午 09:30~10:00** | 硬门槛测试先行：`backend/src/test/java/com/shoebill/VerifyLiteTopicRunner.java`，`verify-lite` Profile 或独立 `main` | 连真实 RocketMQ 5.5 Proxy 的 `topic_ratelimit_verify`（LITE）与 `topic_user_quota`（FIFO）脚手架；`cg_verify_ratelimit_verify_enqueue` 测试消费组；JDK `HttpServer` 模拟回程 200/410 | **09:30 立即后台启动 600s 真实挂起测试**，随后并行搭骨架，不傻等 |
| **Day 1 上午 09:30~12:00（并行）** | Maven/Modulith、DB/MyBatis、配置与 Redisson：`backend/pom.xml`、`ShoebillApplication`、4 个 `package-info.java`、`ModulithArchitectureTest` | Zulu 21.0.12 编译通过；虚拟线程关闭；9 张表 DDL 与 7 项 `gateway_settings` 种子；原生 MyBatis XML 跑通 CRUD；`application.properties` + `application-local.properties`（后者加入忽略规则）+ `ShoebillProperties` 构造器显式范围校验；Redisson `timeout=500, connectTimeout=500, retryAttempts=0` | `cd backend && mvn test` 中 `ApplicationModules.of(...).verify()` 全绿；`ratelimiter` 零 Servlet 依赖；DB 时间读回秒级 `LocalDateTime` |
| **Day 1 中午 10:00~12:00 硬门槛裁决** | 汇总 `VerifyLiteTopicRunner` 6 项报告 | 打印每项耗时、投递次数、`deliveryAttempt` 最大值、DLQ 基线差与 FIFO 顺序样本 | **6 项全 PASS 才进入下午开发**；第 1 项若 `deliveryAttempt` 增长或进 DLQ，中午前必须调好客户端/服务端版本或参数 |
| **Day 1 下午 13:00~16:00** | 7 个 Lua 与 Guava 第一层限流：`ratelimiter/lua/`、`LuaScriptExecutor`、`ServiceQpsGuard`、`ServiceQpsFilter`、`GroupAdminService` | SHA 预载与 `NOSCRIPT` 回退；Guava `tryAcquire` 与 `setRate`；`GroupAdminService` RLock（500/3000ms） | GCRA 拒绝不改 `tat_us`；预扣 5000 结算 1420 退 3580；`ZADD XX` 不复活；额度 Hash `TTL=-1`；100 线程改占比总和 ≤100；Redis 停服返回 503 `code="500001"` |
| **Day 1 下午 16:00~19:00** | 排队消费矩阵、回程与基础 Admin CRUD：`WaitQueueConsumer`、`RocketMqClientSupport`、`GrantCallbackClient`、`InternalGrantController`、`PendingRequestRegistry`、`AdminController` | `tag_enqueue` 监听与 SUSPEND 映射；`lite-selective` 下 `lite_active` 幂等订阅/60s 空闲退订 + `shoebill:pubsub:*` RTopic + 30s 全量比对；CAS 15s→90s、410 全额退款；`AdminTokenInterceptor` | 2 实例验证：连接在 A、B 抢到排号后回调 A 成功并返回 MQ SUCCESS；A 票据置取消后 B 放行收到 410，500ms 内并发 ZSET 与 TPM 恢复原值且只退一次 |

#### 7.3.2 Day 2 实施排期表

| 时间段 | 工作包与位置 | 具体交付物 | 完成判定 |
|---|---|---|---|
| **Day 2 上午 09:30~12:30** | 异步接入、上游流、Token 结算与 Detach：`ChatController`、`PendingRequest`、`ChatAdmissionService`、`SseLineSubscriber`、`TokenEstimator` | `SseEmitter(0L)` + 5s 心跳 + 断连取消；精确 `200004` 流式/非流式超时；`HttpClient.sendAsync` + `fromLineSubscriber`；`include_usage=true` 与多 Key `AtomicInteger` 轮询；`jtokkit` + 100k `BigDecimal` 近似；可取消立即释放与不可取消 Detach | 预估 5000、上游 usage 1420 时额度只扣 1420、TPM 退 3580；慢思考 >60s 不误掐；可取消断开后 1s 内释放；不可取消超时后并发持续到自然读完才释放 |
| **Day 2 下午前半段 13:30~15:30** | 额度回写、落库排空与 Micrometer：quota Lua、FIFO `PushConsumer`（`topic_user_quota`）、`UsageRecordWriter`、`ShoebillReporterImpl`、`CapacitySyncTask` | `tag_sync` + `messageGroup=userId` 增量回写（同 userId 局部有序 + 窗口/版本单调条件幂等）；`UsageRecordWriter` 单写者微批与 `SmartLifecycle` 15s 排空；13 个低基数指标、2s Gauge、`docs/grafana-shoebill-dashboard.json` | Prometheus Targets UP；9 组 PromQL 正常显示；并发打满单用户多窗口回写无乱序覆盖；SIGTERM 后在途记录全部落库、排队票据清理、重启无 90s 僵尸租约 |
| **Day 2 下午中段 15:30~17:00** | 前端 6 Tab 与 Mock：`web/`、`MockUpstreamApplication` | `npm run build` 进 `backend/src/main/resources/static/` 同源托管；6 Tab 接通 `/admin/api/*`；Mock 独立跑在 `18081` 并提供 `/_mock/config`、`/_mock/stats` 与 `supportsCancel` 双行为 | 单 jar 启动可开 6 Tab；改 `service_qps_limit` 不重启即生效；`supportsCancel=false` 时 Mock 统计客户端断开后仍继续生成到计划结束 |
| **Day 2 下午后半段 17:00~19:00** | PRD 6A 全量验收与真实模型冒烟 | JUnit 集成测试或 JDK `HttpClient` 自动化脚本覆盖 12 条矩阵；2~3 实例联测；替换真实 `base_url` 与 Key | 12 条全 PASS；大盘与客户端/Mock 真值误差 ≤ ±5%；真实流式、`usage` 尾包结算、上游 429 `300001` 降容透传验证通过 |

#### 7.3.3 Day 1 上午硬门槛：`VerifyLiteTopicRunner` 6 项实测断言

Runner 不依赖网关业务 Service，通过独立 `main` 或 `@Profile("verify-lite")` 启动，只连 RocketMQ、Redis 与测试用 JDK `HttpServer`（允许测试主线程等待 `CountDownLatch`/受控 sleep，但**监听器回调线程绝不 sleep**）。

测试资源固定：LITE 父 Topic 用预建的 **`topic_ratelimit_verify`**（类型 `LITE`），排队测试消费组统一用 **`cg_verify_ratelimit_verify_enqueue`**，Tag `tag_enqueue`；测试通道统一 `verify:` 前缀，绝不污染正式 `topic_ratelimit_wait`。FIFO 验证使用正式类型 Topic **`topic_user_quota`**，但在隔离测试环境/独立测试消费组执行并清理测试 userId 数据。Producer 通过 `MessageBuilder.setTopic(...).setTag(...).setLiteTopic(...)` 或 `.setMessageGroup(String.valueOf(userId))` 构建消息；断言失败抛 `AssertionError` 并打印实测明细。

| # | 测试主题 | 实测步骤 | 硬性通过断言（Assertion 条件） |
|---|---|---|---|
| **1** | 连续 `ConsumeResultSuspend` 挂起 600s 不进死信、不累积重试次数 | 向 `topic_ratelimit_verify` 的隔离通道 `verify:suspend:{nanoTime}` 发 1 条标记 `M600-{liteTopic}`，先 `subscribeLite` 再发送；`LitePushConsumer`（CG `cg_verify_ratelimit_verify_enqueue`）每次收到都返回 `ConsumeResultSuspend.of(Duration.ofMillis(1000))`，满真实 600,000ms 才返回 `ConsumeResult.SUCCESS`，之后再观察 3s。提前用 `mqadmin`/运维 API 查 `%DLQ%cg_verify_ratelimit_verify_enqueue` 当前消息数基线 | ① 首条 30s 内到达，且 600s 窗口内每次回调 `MessageView.getDeliveryAttempt()` 保持首次值（`maxDeliveryAttempt <= 1`），未随 SUSPEND 累加；② 第 600s 后能正常 `SUCCESS` 终结，之后 3s 无残留重投；③ DLQ 消息数增量为 0（无该 `messageId`/marker） |
| **2** | `ConsumeResultSuspend` 毫秒级挂起精度 | 在独立测试通道对 `100ms`、`200ms`、`500ms` 各实测 20 次，用本地「上次回调返回时刻 → 下次收到该消息时刻」计算实际间隔，剔除首次冷启动路由握手样本 | 每组 p50 误差在目标 ±30% 内（200ms 落在 140~260ms），且全部样本满足 `actualMs >= targetMs - 15ms` 且 `actualMs <= targetMs + 200ms`；输出 min/p50/p95/max 报表。若 Broker 最小调度粒度固定 50ms 一档，如实记录并把 Lua/Suspend 参数对齐该粒度（任何值均 ≥50ms） |
| **3** | LITE 不同通道隔离（零株连 + 单通道 FIFO）**及 `topic_user_quota` FIFO 局部有序** | **LITE 部分**：通道 `q:99:88:1` 发 M1a、M1b 并连续 SUSPEND，同时通道 `q:99:88:2` 发 M2a、M2b，随后放开用户 1。**FIFO Topic 部分**：在 `topic_user_quota`（Tag `tag_sync`）上用测试消费组订阅，选取 3 个独立 `userId`（如 990001/990002/990003），每个用户由单线程按序同步 `producer.send` 发送 `seq=1..50` 共 50 条，显式 `.setMessageGroup(String.valueOf(userId))`；消费端记录每个用户到达序列并用按 userId 的原子并发计数器检测同一 messageGroup 是否重叠消费，不同用户交错发送以观察并行性 | **LITE ①** 用户 1 挂起期间用户 2 的 M2a、M2b 在 **1s 内**按序到达并 SUCCESS；**②** M1b 在 M1a 未 SUCCESS 前绝不被应用层处理，放开后 1s 内到达，严格 FIFO。**`topic_user_quota` ③** 每个 `userId` 收到的 `seq` 序列**严格等于 1..50**（无乱序、无跳号、无重复处理），同一 `messageGroup` 消费回调不重叠；不同 `userId` 之间允许交错（证明是按 userId 分区的局部有序，而非全局串行）；累计 150 条全部 SUCCESS 无残留重投 |
| **4** | `LITE_SELECTIVE` 动态 `subscribeLite`/`unsubscribeLite` 与 `lite_active` 同步 | 在 `lite-selective=true` 下，实例 1 对启动时未预订阅的 `q:99:88:77` 发消息，调 `subscribeLite` 后经 Redisson `RTopic("shoebill:pubsub:lite_active")` 广播活跃消息（不用 MQ 事件 Topic），再模拟连续 60s 无活跃后退订 | ① 未 `subscribeLite` 前实例不误消费；订阅并广播后 **2s 内**共享测试消费组中收到广播的实例能消费该消息；② `unsubscribeLite` 成功后本实例不再收到该通道新消息，重新 `subscribeLite` 后 **2s 内**恢复接收；全程未抛 `LiteSubscriptionQuotaExceededException`（或触发后按闲置退订策略仅重试 1 次即恢复） |
| **5** | Redisson `RTopic` `config_reload` / `lite_active` 多实例广播语义 | 用两个独立订阅端（模拟实例 A/B）都通过 `getTopic("shoebill:pubsub:config_reload").addListener(...)` 与 `lite_active` 通道订阅，Publisher 各发 1 条带唯一 marker 的 JSON；另手动丢弃一次模拟 Pub/Sub 未送达，验证 30s 全量比对补发路径 | ① 两个实例各自**都收到且仅收到 1 次**对应 marker 广播（证明 RTopic 每订阅者广播而非集群互抢）；② 回调幂等刷新本地快照版本或通道 `lastActiveAt`，无重复 `subscribeLite` RPC；③ 模拟丢失广播后，下一次 30s 全量比对能把落后快照重载并补齐活跃订阅，全程不依赖 MQ Topic |
| **6** | 跨实例 `POST /internal/ratelimiter/grant` 回程与 `410` / 超时回滚闭环 | 起真实网关 A（如 `http://127.0.0.1:18081` 示例回程地址）与消费实例 B，预造票据 `ingress_url` 指向 A：① A 票据保持 `QUEUED`；② 先把 A 票据置超时/取消；③ 指向无人监听端口（连接拒绝）与故意不响应的黑洞地址（300ms 超时） | ① 正常：A 校验 `X-Internal-Token` 后 CAS 成功返回 `200`，票据 `state=GRANTED`、短租约扩为 90s，B 返回 `SUCCESS`；② A 返回 `410`：B 立即 `release_and_settle(actualTokens=0)`，断言 **500ms 内**并发 ZSET `ZCARD` 回基线、TPM `tokens` 全额恢复，B 仍返回 `SUCCESS` 无重投；③ 连接拒绝与 300ms 超时同样全额回滚并 SUCCESS，后续其他用户通道消费不中断 |

**第 1 项失败处置**：确认 `rocketmq-client-java` 为 `5.2.2`（Maven Central 最新官方 5.2.x 客户端，支持 LiteTopic 与 `ConsumeResultSuspend`）、服务端为配套的 RocketMQ `5.5.x`（版本错配时 Proxy 可能把 Lite SUSPEND 翻译成普通不可见时间延期导致 `deliveryAttempt` 累加）；核对官方 Release Notes 中 `LiteFifoConsumeService` / `ConsumeResultSuspend` 修复项，客户端与服务端小版本对齐后重跑至 6 项全绿。第 3 项 `topic_user_quota` 若出现同 `userId` 序列乱序，优先检查生产者是否漏传 `messageGroup`、Topic 是否建成 `FIFO` 类型、消费端是否自行并发拆散了同一分区的顺序。

#### 7.3.4 编码前必看的高危工程注意事项（10 条红线）

**红线 1：严禁开启虚拟线程——JDK 21 `synchronized` Pinning 风险**
- Zulu `21.0.12` 属于 JDK 21，虚拟线程进入 `synchronized` 块/方法（及部分 JNI）会钉住载体平台线程，JEP 491 到 JDK 24 才彻底解决。
- 在 `application.properties` 与 `application-local.properties` 都写 `spring.threads.virtual.enabled=false`，启动 `main` 首行执行 `System.setProperty("spring.threads.virtual.enabled", "false")`；`admissionExecutor`、`upstreamIoExecutor`、心跳调度池、写执行器全部用 `Executors.newFixedThreadPool` / `ThreadPoolExecutor` 建有界**平台**线程池，绝不调用虚拟线程工厂方法。

**红线 2：JDK 21 `HttpClient` 单例、超时与回调线程模型**
- 推理上游 `HttpClient` 全局单例，禁止每请求 `newHttpClient()`（每次会新建 Selector 线程与连接池）。`connectTimeout=15s`；回程专用 `HttpRequest.timeout=300ms`、`connectTimeout=200ms`；推理上游 `HttpRequest` **绝不设短 `timeout`**，唯一长寿命闸是 `max_exec_seconds` 业务 `ScheduledFuture`。
- 默认 `HTTP_1_1`；`upstreamIoExecutor`（32~64 线程）承载回调，禁止用 `commonPool`；严禁在 HttpClient 回调线程里调同步 `send` 或 `future.join()/get()` 等同 Client 其它请求，防自死锁。

**红线 3：`SseEmitter` 多源并发写必须加 `writeLock` 防帧撕裂**
- 一个流有 3 个写来源：上游行回调、5s 心跳定时器、超时/取消收尾。所有写出统一走 `synchronized(pr.writeLock)`（或单请求保序队列），写完立即 flush；写锁内只做内存拼装与 Socket 写，**绝不调 Redis Lua、发 MQ 或等 HTTP**。
- `IOException`/`IllegalStateException` 捕获后先退出写锁再触发取消清理；正常关流顺序必须是先 `markFinishedOnce()`（CAS 到 `FINISHED` 并占 `billingFinalized`）再 `emitter.complete()`，防止 `onCompletion` 把正常结束误判为调用方取消；已 `streamEnded` 的流绝不二次写。

**红线 4：Redisson `RLock` 看门狗、租期与 409/503 区分**
- `tryLock(500, 3000, TimeUnit.MILLISECONDS)` 显式传了 `leaseTime=3000ms`，**看门狗不生效**，3s 到点必释放；只适合毫秒级管理 SQL（`GroupAdminService`），持锁期间禁止慢查询与远程 HTTP。解锁放 `finally` 且先 `lock.isHeldByCurrentThread()`。
- `tryLock` 返回 `false` 才是锁被占用，返回 HTTP 409 `code="400006"`；Redisson `retryAttempts=0`、`timeout=500` 下连接异常抛 `RedissonException`，必须 Fail-Closed 映射 503 `code="500001"`，不能误判成 409。

**红线 5：`rocketmq-client-java:5.2.2` 日志冲突、依赖与生命周期**
- 启动若出现 `SLF4J: Class path contains multiple SLF4J providers` 或日志不受 `application.properties` 管理，立即跑 `cd backend && mvn dependency:tree -Dverbose` 检查 `slf4j`/`logback`/`log4j`，只保留 `logback-classic`，exclude 多余的 `slf4j-simple` 或重复绑定；Netty/gRPC 版本不随意强写覆盖 Spring Boot 与 RocketMQ 管理版本（官方客户端大多 shade 隔离）。
- 停机顺序：先 `LitePushConsumer.close()` 停拉新排号 → 停回程活动与准入任务 → 再关 `Producer` 与额度回写 `PushConsumer`。`subscribeLite` 抛配额异常按 4.3.4 退订闲置通道后只重试一次并告警，不无退避刷 RPC。

**红线 6：Lua 精度、科学计数法、`ZADD XX` 与 Redis Slot**
- Lua 写 GCRA `tat_us` 用 `string.format('%.0f', math.floor(v))`，写 TPM 余额用 `string.format('%.6f', v)`，等待毫秒用 `math.max(1, math.ceil(...))`；传给 `ConsumeResultSuspend` 一律 `>=50ms`（本项目固定 100/200/250/300/500ms 并做 `Math.max(50, ms)`）。
- `renew_leases.lua` 必须带 `'XX'` 防止迟到心跳复活已结算租约；退款幂等靠 `settle_guard` `SET NX` 而非只看 `ZREM`。MVP 要求 Redis 单机或主从（7 个脚本多 KEY 同槽）；未来改 Cluster 必须统一 hash tag 并重新设计跨用户 Key，否则跨槽报错触发 503。每次额度 Lua 写入后执行 `PERSIST`，防误设 TTL 导致额度 Hash 过期。

**红线 7：MySQL 时间、BIGINT 与 DDL 铁律**
- Java ID 统一 `long/Long`，拼 Redis Key、`liteTopic` 与 `messageGroup` 直接拼十进制字符串，严禁出现 `501.0` 或千分位逗号；MyBatis 参数显式写 `jdbcType=BIGINT`（可空字段也写全）。
- 时间统一 `LocalDateTime` + JDBC `serverTimezone=Asia/Shanghai` + Jackson `yyyy-MM-dd HH:mm:ss`；Lua 内时间用 Redis `TIME`，不拿字符串日期做算术。提交前全局核查：恰好 9 张业务表，无物理外键、无 ENUM 列、无带精度时间列、无 `SELECT ... FOR UPDATE` 锁子句。

**红线 8：Fail-Closed 脱敏覆盖同步与异步两条路径，原始 `ClientException` 不被吞**
- 同步路径由 `@RestControllerAdvice` 捕获 `RedissonException`、`DataAccessException`、`SQLException`、MyBatis `PersistenceException` 与 RocketMQ `ClientException` 返回固定 503 `code="500001"`。
- **入队失败铁律复查**：`sendLite` 失败抛出的原始 `ClientException` 在 catch 中做完 `cancelTicket` 回滚后必须**原样重抛**；异步 `admissionExecutor` 外层 catch 或 `CompletableFuture.exceptionally` 识别到该依赖异常时，未发流头返回 HTTP 503 `500001`，已发流头写 `code="500001"` SSE 错误帧并 complete，绝不因包装异常导致返回 500 或暴露堆栈。内部日志写全堆栈，`usage_records.reject_reason='dependency_unavailable'`；任何 `ex.getMessage()`（可能含内网 IP、端口、SQL 文本）绝不写入对外 `error.message`。

**红线 9：`jtokkit` 大文本 CPU 尖峰、强制 `BigDecimal` 与正文零落盘**
- BPE 编码是同步纯 CPU 计算，500KB 提示词精确分词可耗几十到几百毫秒。入口必须先判 `text.length() > 100_000`，超阈值直接对 UTF-8 字节用 **`BigDecimal.valueOf(utf8Bytes).divide(new BigDecimal("3.2"), 0, RoundingMode.CEILING).longValueExact()`**，**严禁使用 `double`/`float` 浮点除法（如 `Math.ceil(bytes / 3.2d)`）**；多消息总长超 100k 时也先算整体 UTF-8 字节再用同一 `BigDecimal` 规则向上取整一次。
- Detach 后台续读绝不拼无限增长的 `StringBuilder`，只用 `long` 累计 UTF-8 字节数后用 `BigDecimal` 估算。全系统日志、`usage_records`、MQ 额度回写消息与 Prometheus 标签**绝不记录提示词正文或模型回答正文**，只记录 token 数、状态与内部枚举原因。

**红线 10：优雅停机顺序不能颠倒**
- 严格顺序：① 停止接入新流量（摘注册/健康检查 DOWN）→ ② 关闭 `LitePushConsumer` 拉新 → ③ 本地 `QUEUED` 票据批量 CAS 并 `cancel_ticket(CANCELLED)`（清预留锁与排队计数）→ ④ 处理在跑上游（可取消立即取消释放；不可取消在 `gracefulShutdownSeconds` 内尽量续读结算，来不及按当前已读 token 兜底释放，不直接丢租约等 90s）→ ⑤ 所有在跑租约结算完毕后再停 `LeaseHeartbeat` → ⑥ 最后停最高 phase 的 `UsageRecordWriter`，在 15s 内排空 `usage_records` → ⑦ 关闭 `HttpClient` 执行器、MQ Producer 与 Redisson。
- 若反过来先停 `UsageRecordWriter` 再释放上游租约，最后一批结算记录会被丢弃；顺序正确才能做到票据清零、租约不泄漏、记录恰好一行。

---

> **v0.4 第 4~7 部分落地一句话总结**：用 2 个正式 Topic（`topic_ratelimit_wait` LITE 排号 + `topic_user_quota` 按 `userId` `messageGroup` 局部有序回写额度）与两条 Redisson `RTopic`（`config_reload`、`lite_active` + 30s 全量比对）支撑跨实例漏桶矩阵；MQ 投递失败回滚后原样重抛 `ClientException` 并统一映射 503 `500001`；全链路以 6 位数字错误码、`BigDecimal` 大文本 Token 估算、`supports_cancel` 取消/Detach 与 `finalizeOnce` 唯一结算闭环，再由 13 个低基数 Micrometer 指标、6 Tab 管理端与 Day 1 6 项实测硬门槛守住交付质量。
