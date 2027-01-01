# Shoebill Gateway 订阅接入：Sub2API 对照与改造建议

[迭代索引](../README.md) · `iteration-001`

研究基线：Shoebill `b3ed9f2`，Sub2API [v0.2.34 / 73c6954](https://github.com/Wei-Shaw/sub2api/tree/73c6954c498473e98a166d2143d5653dae8458d3)。以下是源码分析和设计建议，未对具体厂商套餐做实单验证。

## 先看结论：要接的是哪一种订阅？

| 目标 | 决定性问题 | Shoebill 最短路径 |
| --- | --- | --- |
| 用已购买的上游套餐调用模型 | 该套餐是否覆盖网关调用？使用什么凭证、协议和计量单位？ | 如果支持 Bearer Key + Chat Completions，先用现有供应商配置验证；如果要求 OAuth 或另一套协议，再补对应适配器。 |
| 让 Shoebill 自己管理套餐账号 | 哪个账号能用、还剩多少、何时恢复？ | 增加账号身份、凭证管理、上游配额采集和账号调度。现有用户与模型限流继续负责下游公平性。 |
| 给 Shoebill 用户发放月卡、周卡 | 谁在什么期限内有权用哪些模型，超限后如何计算？ | 增加用户订阅实例、权益规则和多窗口账本。即使用普通按量付费 API 也能独立实施。 |

本文重点是前两行。**建议把上游调度单位从“某一把 Key”改成“拥有一份权益的账号”。** 有的账号可以换 Key 而不换套餐，有的账号跨模型共享周额度；把 Key、模型或用户当成额度主体都可能多算容量。

一个例子：账号 A 和 B 都能调用模型 M，A 还可以调用模型 N。厂商报告 A 的共享周额度已用完，周五恢复。正确结果是 A 在 M/N 上都暂时停用，B 仍可服务 M；如果 M 和 N 只是各有独立限额，则只暂停命中的那一份。现有按模型降容会影响 M 上的 B，同时可能继续把 N 发给 A。

## 1. 专业词典

| 术语 | 在这个项目里的含义 |
| --- | --- |
| Upstream / Downstream（上游 / 下游） | 上游向 Shoebill 提供推理能力；下游是拿 Shoebill 网关 Key 调用的用户或应用。 |
| Provider / Account / Credential（供应商 / 账号 / 凭证） | 供应商描述接入地址与能力；账号是身份、并发和健康状态的主体；凭证是证明身份的材料，可轮换。 |
| Gateway API Key / Provider API Key | `api_keys` 用于识别下游用户；`provider_keys` 用于上游调用。两者不是同一把 Key。 |
| PAYG / Coding Plan（按量付费 / 编程订阅） | 描述上游如何收费或授予权益。两种模式都可能使用 API Key，不能看鉴权方式推断计费方式。 |
| Plan / Subscription / Entitlement（套餐 / 订阅实例 / 权益） | 套餐是商品定义；订阅是某人获得它的一段有效期；权益是能用什么、用多少。上下游各有自己的定义。 |
| OAuth 2.0 / PKCE | OAuth 允许用户授权客户端；PKCE 将授权请求和授权码兑换绑定。只在厂商支持这种接入方式时使用。 |
| Access Token / Refresh Token | 前者用于请求，后者在授权允许时用于续签。令牌到期、套餐到期、额度重置是三个独立时间点。 |
| Chat Completions / Responses / SSE | 前两者是不同的请求、响应与事件格式；SSE 是传输流式事件的方式。两端都用 SSE 仍可能需要翻译事件。 |
| Usage / Quota / Balance（用量 / 配额 / 余额） | 用量是已发生的消耗；配额是受限资源及其上限；余额通常是可扣款金额。Token、次数、积分、百分比和 USD 不可直接互换。 |
| Quota scope（额度作用域） | 哪些调用共用一个限制，如账号、工作区、模型族或独立功能。窗口要挂在真正共享权益的主体上。 |
| Fixed / Sliding window（固定 / 滑动窗口） | 前者由起点和周期划界；后者从当前时刻向前统计。厂商的重置时刻 `reset_at` 还有独立规则。 |
| RPM / TPM / Concurrency | 每分钟请求数、每分钟 Token 数、同时执行数。它们控制调用速率和占用，不等于套餐剩余量。 |
| Scheduler / Schedulable（调度器 / 可调度） | 从符合权限、模型能力、健康和配额条件的账号中选一个；管理上已启用不代表现在可用。 |
| Lease / Cooldown（租约 / 冷却） | 租约临时占一个并发槽，结束释放、异常过期；冷却让特定资源在一段时间内不接受新请求。 |
| Sticky session / Failover（会话粘性 / 故障切换） | 前者尽量保持同一会话的账号归属；后者在安全条件下改由其他账号承接。下一次请求跳过坏账号不等于重放本次请求。 |
| Settlement / Idempotency（结算 / 幂等） | 根据最终用量入账；同一逻辑请求即使重复收到终态或消息，也只扣一次。 |

## 2. Sub2API 怎么做

### 2.1 大方向：入口判权益，出口选账号

```text
管理配置：上游账号 ── account_groups ── 分组 ── 下游 API Key
                                         └── 用户在该组的订阅（可选）

调用链：网关 Key → 用户、分组、余额或订阅校验 → 用户并发控制
       → 在组内筛选可用账号 → 获取账号并发槽 → 取有效凭证 → 协议适配 → 上游
       ← 返回调用结果，同时分别更新：① 账号配额与健康 ② 用户账单与用量
```

Sub2API 用分组关联供给与消费。上游账号通过多对多关系加入组；下游 Key 关联组，决定可用资源和计费策略。**用户买了什么套餐与请求最终由哪个账号执行，是两次判断。** 见 [Ent 数据模型](https://github.com/Wei-Shaw/sub2api/tree/v0.2.34/backend/ent/schema) 中的 `account.go`、`account_group.go`、`api_key.go`、`group.go`、`subscription_plan.go`、`user_subscription.go`。

### 2.2 接入方式：认证、协议、计费分别判断

| 场景 | 凭证 | 转发与配额处理 |
| --- | --- | --- |
| 普通兼容 API | 静态 API Key | 根据账号能力走 Chat 原生转发或 Responses 等协议；按量余额和订阅窗口是不同查询。 |
| 部分 Coding Plan，如参考实现中的 Kimi、智谱 | 仍可为 API Key | 账号模式标识 Coding；按厂商识别额度接口和窗口，持久化观测值。协议另选，不由 Coding 模式决定。 |
| 参考实现中的 OpenAI OAuth 账号 | 授权取得的短期令牌 | Chat 入站可转成 Responses，解析事件、用量和配额信息；还需要管理授权与刷新。 |

源码依据：[账号模式和协议选择](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/account.go#L1698)、[Coding Plan 配额查询](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/cn_provider_quota_service.go)、[Chat 转发分流](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/openai_gateway_chat_completions.go#L79)。例如，自定义中转域名不能仅凭模型名字推断为厂商官方额度接口。

**接得通与扣套餐是两个验收项。** [OpenAI 的计费说明](https://help.openai.com/en/articles/9039756-managing-billing-for-chatgpt-and-the-api-platform)明确 ChatGPT 订阅和 API 独立计费；[Codex 使用说明](https://help.openai.com/en/articles/11369540-using-codex-with-your-chatgpt-plan)区分 ChatGPT 登录与 API Key 会话。[智谱 Coding Plan FAQ](https://docs.bigmodel.cn/cn/coding-plan/faq)也明确限定支持的工具与场景。Sub2API 有某种适配器，不代表对应个人套餐覆盖自建多用户网关。选型时应先确认目标产品允许的调用方式，再通过厂商账单或用量记录验证扣费归属。

### 2.3 一次请求的关键细节

1. **建立账号与授权。** `Account` 记录平台、账号类型、凭证、附加状态、并发、优先级和调度开关。OAuth 路径有生成授权地址、核对回调并兑换授权码、创建账号、提前刷新、并发刷新互斥和版本检查。撤销授权与短期令牌过期分别处理。参考 [OAuth 服务](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/openai_oauth_service.go#L45)、[取令牌](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/openai_token_provider.go)、[刷新协调](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/oauth_refresh_api.go)。
2. **先过滤，后排序，再占槽。** [IsSchedulable](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/account.go#L212) 检查状态、调度开关、到期自动暂停、过载、限流、临时停调和适用的配额限制。[OpenAI 调度器](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/openai_account_scheduler.go#L439)按条件先尝试前序响应归属和会话粘性，再做负载均衡。评分可考虑优先级、负载、排队、错误率、首 Token 延迟等；配额余量、重置时间等受权重控制，并非总选剩余最多的账号。
3. **协议适配覆盖双向。** [Chat 适配器](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/openai_gateway_chat_completions.go#L267)不仅转换 `messages`，还要处理工具调用、事件增量、结束原因和 `usage`。下游要求非流式时，可能需要先聚合上游流；下游要求流式时，则要逐事件转换。直接把 `/chat/completions` 改成 `/responses` 不够。
4. **从厂商观测配额。** 被动读取响应中的使用比例、窗口时长和距重置秒数；在需要且支持时主动刷新。Codex 路径会根据窗口时长归一化主、次窗口，不硬认 `primary` 就是 5h。主动刷新失败保留上次观测并提示失败；本地窗口统计可同时展示，未知比例依旧未知。见 [响应头解析](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/openai_gateway_usage.go#L1326)、[窗口归一化](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/openai_gateway_service.go#L151)、[用量读取与补采](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/account_usage_service.go#L881)。
5. **观测影响后续调度。** 可配置[主动停调阈值](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/account_scheduling_threshold_eval.go#L33)，也可在收到限流后依据错误语义、响应头和重置时间决定冷却。并非任何 429 都立即封整个账号；特定路径允许有限重试。已向客户端输出有效内容后，不切账号重放。参考 [429 分类](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/ratelimit_service.go#L1247)、[Coding Plan 冷却](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/ratelimit_cn_providers.go)、[转发和故障切换边界](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/handler/openai_chat_completions.go#L440)。

### 2.4 下游套餐如何生效

`subscription_plan` 描述商品、售价和期限；`group` 规定订阅类型与日、周、月 USD 上限；`user_subscription` 保存用户与组的有效期、状态、窗口起点和累计用量。可通过[分配或续期](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/subscription_service.go#L217)获得权益。

普通推理请求按 [API Key 所属组鉴权](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/server/middleware/api_key_auth.go#L206)：订阅组查 `user_id + group_id`，没有有效订阅返回 403，任一启用窗口超限返回 429；非订阅组走余额检查。该版本[日窗口按配置时区的日历日，周、月按锚点推进 7 天和 30 天](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/service/user_subscription.go#L113)。结算时[事务去重并累计订阅用量](https://github.com/Wei-Shaw/sub2api/blob/v0.2.34/backend/internal/repository/usage_billing_repo.go#L22)，一次费用同时进入各窗口计数，不代表向用户收三次钱。

## 3. Shoebill 的现状

```text
网关 Key → 用户 → 该用户唯一所属组 → group_models 许可和容量
        → 用户 USD 预检 → Redis 模型/组/用户限流，直接放行或排队
        → 模型唯一供应商 → 实例内轮询启用 Key → Chat Completions
        → 释放并发、修正 TPM、按模型价格结算、异步记录
```

| 环节 | 已有实现与源码 | 对订阅接入的影响 |
| --- | --- | --- |
| 数据关系 | [schema.sql](../../../backend/src/main/resources/db/schema.sql#L21) 中 `api_keys → users → user_groups`，`models.provider_id` 指向单一供应商，`provider_keys` 保存名称、密钥、状态。 | 已能为同一供应商配置多把 Key；没有独立账号身份、共享额度主体和账号适用模型规则。 |
| 管理与快照 | [AdminService](../../../backend/src/main/java/com/shoebill/gateway/admin/AdminService.java#L286) 管理静态 Key；[ConfigSnapshotStore](../../../backend/src/main/java/com/shoebill/gateway/snapshot/ConfigSnapshotStore.java#L283) 将启用凭证装入模型快照。 | 排队时保留的策略可能早于令牌刷新或账号停用。动态状态应在实际转发前重查。 |
| 准入与排队 | [ChatAdmissionService](../../../backend/src/main/java/com/shoebill/gateway/proxy/ChatAdmissionService.java#L272)、[用户额度 Lua](../../../backend/src/main/resources/lua/quota_check_and_inc.lua) 做用户额度预检及后续准入。 | 用户可选一个固定 USD 周期 `5h / 1w / 1m`，或不限。剩余大于零即可放行，并未冻结本单预估美元费用；并发下可能超用。 |
| 路由与协议 | [ChatController](../../../backend/src/main/java/com/shoebill/gateway/proxy/ChatController.java) 提供模型列表和 Chat；[UpstreamRequestFactory](../../../backend/src/main/java/com/shoebill/gateway/proxy/UpstreamRequestFactory.java#L43) 用 `providerId` 维度的 JVM 游标轮询，替换模型名，拼接 `/chat/completions`，使用 Bearer，流式强制 `include_usage`。 | 可接满足这些条件的上游；没有按账号占槽、动态续签或 Responses 转换。多实例各自轮询。 |
| 异常处理 | [ChatStreamSession](../../../backend/src/main/java/com/shoebill/gateway/proxy/ChatStreamSession.java#L465) 收到 429 调用 `reportUpstream429(modelId)`，按[模型降容规则](../../../backend/src/main/resources/lua/record_upstream_429.lua)处理。 | 不能区分单账号、共享套餐和模型全局限制；流式和非流式均缺少上游配额观测链路。 |
| 结算与归因 | [会话结算](../../../backend/src/main/java/com/shoebill/gateway/proxy/ChatStreamSession.java#L643)、[费用计算](../../../backend/src/main/java/com/shoebill/gateway/proxy/TokenSettlementMath.java) 按未缓存输入、缓存输入和输出计价，缺失用量时有估算分支。`usage_records` 已记录 `provider_key_id/name`。 | 可复用用户计费、取消、超时和日志；`cost_usd` 是按配置价格折算的金额，不能直接当订阅真实成本。 |
| 监控 | [DashboardService](../../../backend/src/main/java/com/shoebill/gateway/admin/DashboardService.java#L466) 调用 [UsageRecordMapper.xml](../../../backend/src/main/resources/mapper/UsageRecordMapper.xml#L167)，按供应商、Key、模型和请求到达时间聚合。 | 现有[账号额度页](../../../web/src/pages/AccountQuotaPage.tsx)适合看流量和费用趋势，缺少上游上限、重置时间与数据新鲜度。 |

### 名字相近的三种“额度”

| 问题 | 数据来源 | 时间语义 |
| --- | --- | --- |
| 这个用户还能不能调用？ | `users.quota_*` + Redis | 从窗口起点推进一个选定周期，按本地 USD 规则。 |
| 这把 Key 最近用了多少？ | `usage_records` | 从现在往前看 5 小时、7 天、30 天，`1m` 指 30 天。 |
| 这份套餐还能不能用？ | 厂商额度接口、响应元数据或明确的限额错误，目前缺失 | 厂商定义起止时间、单位、共享范围；可能同时有多个窗口。 |

例如上游的 5h 窗口从 10:00 到 15:00，现在 12:00，大盘统计的却是 07:00 到 12:00。即使所有请求都经本网关，两者也不一定相等；若有其他客户端使用同一权益，更不能从本地 Token 推导厂商剩余百分比。

## 4. 建议如何改

### 4.1 先做最小验证，决定需要哪条路径

| 目标上游 | 验证方式 | 能解决 / 仍缺什么 |
| --- | --- | --- |
| 现成 Sub2API 实例，对外开放兼容接口 | 在[供应商管理](../../../web/src/pages/ProvidersPage.tsx)配置 `https://<实例域名>/v1`、该实例签发的网关 Key、目标上游模型名，再挂给测试组。 | Shoebill 发往 `/v1/chat/completions`。Sub2API 负责内部账号选择和授权；Shoebill 看到的是中转 Key，无法天然识别背后账号。 |
| 厂商允许网关使用的 API Key 型订阅 | 配置厂商规定的基础路径和套餐凭证，核对最终路径、模型、`stream_options`、工具调用及 `usage`。 | 协议兼容可先复用转发；再加账号身份、上游观测和冷却。 |
| 厂商要求授权登录、Responses 或其他协议 | 先确认有适用的授权客户端和可用接口，再独立验证取令牌、一次非流请求、一次流请求及用量。 | 需要凭证生命周期或协议适配，不能用静态 Key 字段替代。若客户端自己也要调用 `/v1/responses`，还要另加下游入口。 |

每条路径至少核对一次：请求是否成功、流式是否完整结束、用量是否能结算、厂商侧究竟从哪份权益或余额扣除。中转方案要再核对两层各自的计费口径，避免把中转网关的下游限额解读为厂商套餐额度。

### 4.2 原生接入的最小数据模型（建议新增）

| 对象 | 建议字段或关系 | 目的 |
| --- | --- | --- |
| `upstream_accounts` | `id, provider_id, name, auth_type, billing_mode, protocol, credential_ref, quota_scope_id, max_concurrency, priority, status, schedulable, plan_expires_at` | 保留 `models → providers`，在供应商内选账号；把鉴权、计费、协议拆成独立维度。 |
| 凭证存储 | `credential_ref, version, expires_at`，敏感值加密存储或交给密钥服务 | 静态 Key 和授权凭证共用取凭证接口；日志、管理 DTO、模型快照不传播短期令牌或刷新凭证。 |
| `upstream_quota_windows` | 唯一维度 `(quota_scope_id, resource, window_code)`；另存 `unit, used, limit_value, used_percent, reset_at, observed_at, source` | 记录最新观测，允许只有百分比、没有总量。`resource` 区分账号通用、模型族或单项资源。只用新观测更新对应窗口。 |
| 账号运行态 | Redis 租约、冷却原因和截止时间；长期禁用及需重新授权状态持久化 | 跨实例共享并发和可调度状态。若多把 Key 共用并发上限，租约也要按共享主体获取。 |
| `usage_records` | 增加可空 `upstream_account_id`、账号名称快照及用量来源；保留原 `provider_key_id/name` | 兼容旧报表，换 Key 后仍能按同一账号追踪。未来若支持重试，再分离请求终态与上游尝试记录。 |

迁移时先按旧 Key 建立临时一对一映射，核对同一账号或工作区的多把 Key 并合并共享范围，再启用调度。不能确认的历史数据继续按旧 Key 展示。一个供应商内若部分账号不能访问所有模型，加账号到模型的允许列表即可。只有需要不同组独占账号池时，再增加组与池的关联。

### 4.3 在哪里接入现有执行链

```text
ChatAdmissionService：现有鉴权、用户额度、组容量、模型租约、排队
    ↓ 直接放行和排队放行汇合
ChatStreamSession.startUpstream()
    ├─ AccountScheduler：读取最新状态、匹配能力、原子取得账号租约
    ├─ CredentialProvider：按账号获取当前有效凭证
    ├─ ProtocolAdapter：构造请求、翻译流与非流响应、统一 usage
    ├─ QuotaObserver：解析响应元数据和错误，更新配额、冷却与健康
    └─ settleAndReleaseNow()：释放账号和现有租约，一次结算并记录归因
```

- **快照只存静态策略。** 修改 `GatewayConfigSnapshot` / `ConfigSnapshotStore`，候选账号只存 ID 和能力。实际发送前重新检查停用、到期、冷却与凭证版本；不要在排队前锁定一个账号。OAuth 刷新应在统一超时内完成，跨实例互斥，写回带版本条件，避免旧结果覆盖新凭证。
- **从 `UpstreamRequestFactory` 中取出选 Key 逻辑。** 首版先过滤不合格账号，再按优先级和并发占用率选择，同级轮询。Redis 原子占槽失败时可尝试下一个尚未发请求的候选。账号槽与模型槽分别限流；没有可用槽时及时释放已有租约并返回可识别的容量错误，避免持模型槽再等第二条长队。
- **将两类协议转换为统一用量。** 固化当前 Chat 兼容行为；新增协议适配器时覆盖工具参数分片、结束原因、缓存输入、取消和缺失用量。把上游 `input_tokens/output_tokens` 等归一成 `ParsedUsage`，继续复用 `TokenSettlementMath`。增加上游 Responses 支持和增加下游 Responses API 是两项独立工作。
- **流式与非流式都采集响应头。** 在 `ChatStreamSession` 的 `responseInfo.headers()` 和 `resp.headers()` 处调用同一个观测器；错误响应还需保留有限的结构化错误字段。支持只读查询的厂商按需刷新、合并并发查询，失败保留旧观测且标记过期，展示“未知”而非假定剩余 100%。
- **释放与结算按真实执行生命周期处理。** 构造失败、凭证失效、网络异常、超时、客户端取消、停机都要能释放已取得的租约。上游不支持取消且后台仍在续读时，账号槽也要保留到实际结束或硬上限。租约需续期并可过期回收。用户费用只走现有一次终态结算。

### 4.4 错误范围和监控

| 信号 | 建议动作 |
| --- | --- |
| 明确的短期令牌过期 / 授权撤销 | 前者协调刷新；后者停调并显示“需重新授权”。不把所有 401 都当成套餐耗尽。 |
| 明确的账号套餐耗尽 | 按受限范围及厂商 `reset_at` 暂停新请求；多个约束同时生效时逐个判断，先恢复一个窗口不代表整体恢复。 |
| 账号瞬时并发或频率超限 | 短时退避，优先采纳可信的 `Retry-After`。不推断周额度耗尽。 |
| 模型级过载或无法分类的旧上游 429 | 保留现有模型级降容作为兼容策略，记录判定来源。 |
| 上游查询失败、快照过期 | 保留最后一次成功时间；过期百分比不作为新的停调证据。已知冷却到期后允许受控复查。 |

调研时的 PRD 要求上游 429 直接返回并按模型降容，多供应商切换在范围外。原建议先旁路记录分类结果，仅影响后续请求。[SUB-001 评审](Subscription-Integration-Review.md)已修订该建议：明确账号级的 429 可在首 Token 前有限切换，首 Token 后禁止切换，详见[现行 PRD 第 5 节](../../MVP-PRD-v0.7.md)。

管理端把[账号额度页](../../../web/src/pages/AccountQuotaPage.tsx)分成两块：**本地用量**保留现有 5h / 7d / 30d、Token、折算 USD；**上游权益**展示账号、共享范围、窗口、厂商已用比例、重置时刻、最后成功同步、是否可调度及原因。同一份共享周额度只展示一次，不能按模型相加。Prometheus 可补充可用账号数、冷却原因、刷新失败次数与快照年龄。

### 4.5 如果目标是给下游用户发套餐

可直接从现有 `user_groups + group_models` 复用权限和容量。首版按用户当前组发放，增加套餐定义、用户订阅实例、订阅各窗口计数及去重账本。仅需管理员发放时，先做开通、续期、停用和到期，无需先接支付。

1. 在 `ChatAdmissionService` 确认本次适用的计费策略，明确普通用户走现有 USD 限额，订阅用户按权益入账，避免同一费用重复扣减。排队后再次核对有效期。
2. 规则明确每个窗口的单位、起点、时区和重置方式。如果承诺严格不超额，准入时对所有窗口原子预占费用上界，结束按实际用量结算或释放；需要限制最大输出并定义跨窗口请求归属。现有 TPM 预占不能替代费用预占。
3. 结算按逻辑请求 ID 做持久化去重；当前 `usage_records.request_id` 只有普通索引。若一个用户要同时使用多个套餐组，才需要让 Key 显式绑定权益或组，并调整只从用户获取组的逻辑。

## 5. 实施顺序和验收

| 阶段 | 交付内容 | 最重要的验收条件 |
| --- | --- | --- |
| P0：验证一种目标套餐 | 选定具体厂商、套餐和准入场景；验证协议、计费归属、配额来源。 | 请求可用且厂商账单符合预期；找不到配额来源时明确显示未知。 |
| P1：引入账号，先只观测 | 旧 Key 映射账号；拆分选账号、取凭证、构造请求；接一种配额来源和双口径大盘。 | 旧 Chat 流式、非流式、取消、结算和历史统计可用；新观测与厂商侧一致，失败不会伪造新数据。 |
| P2：按账号调度 | 账号租约、共享额度、分类冷却、到期恢复、灰度开关。 | 两个实例并发不突破账号限制；A 耗尽不误伤独立 B；共享额度跨模型生效；排队期间停用 A 后不再选 A。 |
| 按首家厂商需要前置 | OAuth 凭证生命周期、Responses 或其他协议适配。 | 同账号并发刷新只写入一份有效结果；流与非流工具调用、用量和错误一致；已输出内容不重放。 |
| 独立需求：下游套餐 | 权益发放、有效期、多窗口限额、幂等结算。 | 到期拒绝、任一窗口耗尽拒绝、续期和窗口推进正确，消息重投不重复计费。 |

建议首个验收场景用**一个供应商、两个独立账号、一个共享模型**，再给 A 加一个共用额度的模型。这样能直接验证现有轮询与模型降容解决不了的问题，也能控制对现有排队和计费逻辑的改动范围。
