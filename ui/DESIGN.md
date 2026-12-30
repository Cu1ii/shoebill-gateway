# Shoebill Gateway UI 设计规范与前端架构契约 v0.3

整理时间：2026-12-30（UTC+8）  
状态：v0.3（升级为 USD 美元花费额度基准 `$1.00` + 模型三档 `$/1M` 单价 + 大盘 6 卡 KPI + 使用记录 `reasoning_effort` / `cost_usd` 两列，对齐已同步 Stitch 项目 `13654297416923304046`、`docs/MVP-TechDesign-v0.1.md` 与 `docs/MVP-PRD-v0.7.md`）  
适用范围：Shoebill Gateway 内部管理与监控端（Day-2 `web/` React + Vite + TypeScript + Tailwind CSS v4 落地），同时保留 `ui/` 零构建原型的演进契约。

> **交叉核对基线说明（实施前必读）**
> - `ui/index.html` 已升级为 v0.2 管理后台原型：根骨架为 `<div class="sb-shell sb-shell--topnav">`（后声明的 `.sb-shell--topnav` 覆盖 `.sb-shell` 的纵向 flex 方向），包含 6 个主业务 `<section data-sb-view>`——`dashboard`（限流大盘，默认显示）、`records`（使用记录）、`groups`（用户组与容量）、`providers`（供应商与模型）、`users-keys`（用户 / Key / 额度）、`settings`（系统设置），外加 1 个由右上角工具按钮打开的辅助规范面板 `data-sb-view="design-system"`（**不是第 7 个业务主导航项**）。`ui/layout.css`、`primitives.css`、`domain.css` 与 `shoebill-ui.js` 亦已提供全部对应 v0.2 类名与计算逻辑。
> - 交叉核对发现的三处「原型演示文案/数值 ≠ 最终规范值」细节，本文一律以 CSS 源文件与 TechDesign 为准：① `.sb-http--503` 在 `domain.css` 中只把 `border-color` 改为实色 `--sb-danger` 并加 `font-weight: 700`，边框宽度继承 `.sb-http` 的 **1px**（`index.html` 规范展区说明文字写的「2px 实色红边框」不准确）；② `drawer-model-edit` 演示输入框里 `default_user_concurrency` 填的是样例值 `20`，而 TechDesign 2.1 `models` 表 schema 默认值是 **50**（最小 1）；③ 右上角规范按钮在 HTML 中可见短文案为 `组件库`（`data-sb-view-title="组件库规范"`），Day-2 产品界面统一用完整文案「组件库规范」。
> - `docs/MVP-TechDesign-v0.1.md` 是当前后端接口、错误码、Lua/容量公式与目录规划的准绳；本文不虚构后端尚未定义的字段。凡后端契约只给出逻辑含义而未固定 JSON 字段名（如列表查询参数名、`LiveStatusDTO` 内部字段名）之处，均在文中显式标注「以后端 DTO/路由实现为准」。

---

## 1. 视觉基调与 TopNav 信息架构（v0.2）

### 1.1 Minimalist Precision Ops Console 视觉原则

Shoebill Gateway 控制台面向高频容量调优、限流排障与额度治理，遵循 **Minimalist Precision Ops Console**：

1. **Light-first + Dark 双主题**：默认 `:root, [data-theme="light"]`（`color-scheme: light`），深色挂在根节点 `<html data-theme="dark">`（`color-scheme: dark`）。持久化键为 `localStorage["sb-theme"]`，合法值为 `"light"` / `"dark"`，缺省回退 `"light"`。切换主题时同步刷新 Grafana iframe 的 `?theme=light|dark`。
2. **`border-first` 层级构建**：以 `--sb-bg-canvas` 衬托 `--sb-bg-surface`，主要依靠 1px 边框区分层级：`--sb-border-subtle`（内部弱分隔）、`--sb-border-default`（卡片/表格/输入框/TopNav 底线）、`--sb-border-strong`（hover 或强边界）。阴影只保留 `--sb-shadow-sm`（微浮起）、`--sb-shadow-popover`（浮层）、`--sb-shadow-modal`（弹窗/抽屉），拒绝厚重投影与装饰性渐变（唯一语义例外是额度卡片 `.sb-metric--quota` 顶部 44% 淡紫渐变）。
3. **`tabular-nums` 等宽遥测数字**：并发、RPM、TPM、Token、百分比、时长、时间戳、HTTP 码、Key 片段统一使用 `--sb-font-mono` + `font-variant-numeric: tabular-nums`。Tailwind 下使用 `.sb-tabular-mono`（或 `font-mono tabular-nums`）；复用零构建 CSS 时使用 `.sb-mono`、`.sb-num`（额外 `text-align: right; white-space: nowrap`）及表头 `th.is-num`。
4. **额度紫 `--sb-quota` 严格隔离于限流告警**：PRD 明确「额度不属于限流」，额度不足返回 `403 insufficient_quota`、不进队列、不计触发限流、从成功率分母剔除。因此：
   - `quota` 紫四级变量（`--sb-quota` / `-soft` / `-border` / `-text`）专用于额度池、额度不足 403、额度指标卡与配额进度条；
   - 网关限流与权限/上游异常使用 `queued` 蓝（排队/信息）、`warning` 琥珀（上游 429 降容、504 执行超时、取消能力降级提示）、`danger` 红（401/403 权限/404/429 限流/502/503 Fail-Closed）；
   - 禁止把 `insufficient_quota` 渲染为 `danger` 红，也禁止把普通 `model_forbidden` 403 渲染成 quota 紫。二者 `error.code` 必须不同（见第 4 章）。

### 1.2 TopNav AppShell 结构与样式契约

v0.2 主骨架采用 Vercel / Cloudflare 风格的顶部一级导航，替换业务后台的左侧固定 Sidebar。DOM 结构契约与 `ui/layout.css` 中的 `.sb-topnav*` 规则一一对应：

```html
<div class="sb-shell--topnav">
  <header class="sb-topnav">
    <div class="sb-topnav__inner">
      <div class="sb-topnav__left">
        <a class="sb-topnav__brand" href="/">
          <span class="sb-topnav__brand-name">Shoebill Gateway</span>
          <span class="sb-topnav__brand-ver">v0.2</span>
        </a>
        <nav class="sb-topnav__nav" aria-label="主导航">
          <button type="button" class="sb-topnav__item is-active" aria-current="page">限流大盘</button>
          <!-- 其余 5 个主视图 -->
        </nav>
      </div>
      <div class="sb-topnav__utils">
        <button type="button" class="sb-topnav__util-btn">组件库规范</button>
        <span class="sb-topnav__divider" aria-hidden="true"></span>
        <button type="button" class="sb-auth-pill" data-sb-auth-pill>...</button>
        <button type="button" class="sb-topnav__util-btn" data-sb-theme-toggle aria-label="切换深浅色主题">...</button>
      </div>
    </div>
  </header>
  <main class="sb-main"><!-- 当前激活视图 --></main>
</div>
```

| 类名 | 来源文件 | 精确布局与视觉属性 |
|---|---|---|
| `.sb-shell--topnav` | `layout.css` | 纵向 flex，`min-height: 100vh`，背景 `var(--sb-bg-canvas)` |
| `.sb-topnav` | `layout.css` | `position: sticky; top: 0; z-index: var(--sb-z-sidebar)`（值为 `30`）；背景 `var(--sb-bg-header)`（0.88 不透明度）；`backdrop-filter: blur(10px)`（含 `-webkit-` 前缀）；底部 `1px solid var(--sb-border-default)` |
| `.sb-topnav__inner` | `layout.css` | `width: 100%; max-width: var(--sb-max-w, 1440px)` 居中；`min-height: var(--sb-topbar-h)`（`56px`）；左右内边距 `var(--sb-space-6)`（`24px`）；flex 两端对齐 |
| `.sb-topnav__left` / `.sb-topnav__brand` / `.sb-topnav__brand-name` / `.sb-topnav__brand-ver` | `layout.css` | 品牌区不收缩；版本徽标为 `10px` 等宽字、`--sb-bg-subtle` 底、`--sb-radius-xs` 圆角 |
| `.sb-topnav__nav` | `layout.css` | 高 `56px`，`gap: 2px`，`overflow-x: auto` 且隐藏滚动条（Firefox `scrollbar-width: none` + WebKit `::-webkit-scrollbar { display: none }`） |
| `.sb-topnav__item`（`.is-active`） | `layout.css` | `13px`（`--sb-text-sm`）中等字重、水平内边距 `10px`；hover 通过 `::before` 显示 30px 高 `--sb-bg-hover` 圆角底；激活态 `font-weight: 600`，底部 2px `--sb-accent` 指示条（`::after`） |
| `.sb-topnav__utils` / `.sb-topnav__divider` / `.sb-topnav__util-btn` | `layout.css` | 右侧工具区不收缩、间距 `8px`；分隔线宽 `1px` 高 `18px`；工具按钮高 `28px`、白底（`--sb-bg-surface`）带边框，`12px` 字号；`.is-active` 变为 `--sb-accent-soft` 底 + `--sb-accent` 字 |
| `.sb-main` | `layout.css` | `max-width: var(--sb-max-w, 1440px)` 居中，桌面内边距与纵向间距 `24px`，与 TopNav 内层左右边界严格对齐 |

无障碍要求：React 中当前视图导航项设置 `aria-current="page"`，非当前项省略 `aria-current`（零构建 `shoebill-ui.js` 兼容写法是非当前项写 `"false"`，两者均可被辅助技术正确识别，但同一应用内保持统一）。

原型与目标 DOM 的细微对照：当前 `ui/index.html` 根节点写的是 `<div class="sb-shell sb-shell--topnav">`（`.sb-shell` 在前、`layout.css` 后部的 `.sb-shell--topnav` 同为单类选择器但后置生效，因此 `flex-direction: column` 覆盖前者的 `row`）；品牌内复用了旧 `.sb-brand__mark` 作为 26px 图标方块；主题切换使用 `.sb-segmented` 分段按钮（`data-sb-theme-set="light"` 文案「浅色」、`data-sb-theme-set="dark"` 文案「深色」）。React 版直接写单一的 `<div className="sb-shell--topnav">`（或 Tailwind `flex min-h-screen flex-col bg-canvas`）即可，无需叠两层 shell 类。

### 1.3 6 个主视图与 `/admin/api/*` 1:1 映射表

依据 `docs/MVP-TechDesign-v0.1.md` 第 6.3 节，业务一级导航固定为以下 **6 个视图**，每个视图有唯一主数据接口分组（「组件库规范」只是右上角工具入口，不是第 7 个业务视图，也不占用 `/admin/api/*`）：

| # | 主导航文案 | 推荐 `viewId` / 路由键 | 主 `/admin/api/*` 契约（1:1 主归属） | 关联读取 / 页面核心组件 | 关键业务约束 |
|---|---|---|---|---|---|
| 1 | `限流大盘` | `dashboard` | **`GET /admin/api/dashboard/live`**（5s 轮询主接口） | 模型/用户组筛选读取已有配置接口；Grafana 嵌入 URL 来自 `GET /admin/api/settings`（`grafana_embed_url`）。`MetricCard`、`ConcurrencyGauge`、`QueueDepthCell`、`GrafanaPanelFrame` | 聚合模型/组「可用 vs 配置并发」，以及各「模型 × 用户组」下每个用户的当前并发占用与排队数；成功率和触发限流趋势走 Grafana/Prometheus；额度不足 403 紫色独立卡片展示 |
| 2 | `使用记录` | `records` | **`GET /admin/api/records`** | 分页/筛选读该接口；模型、组、Key 筛选项可复用对应列表接口。`DataTable`、`DispositionBadge`、`ReasonTag`、`HttpCode`、`Pagination`、`Drawer`、`KVList` | 按时间、Key、用户、用户组、模型、处置结果、拒绝原因、触发条件筛选并分页。查询参数键名（如 `page`/`pageSize`/`disposition` 等）以后端路由实现为准；`usage_records` 每次请求最终收敛后异步单条写入 |
| 3 | `用户组与容量` | `groups` | **`CRUD /admin/api/groups` & `PUT /admin/api/groups/:id/models`** | 组 CRUD 与批量挂载保存；模型总容量下拉读取 `/admin/api/models`。`CapacityAllocationBar & Editor`、`Slider`、`InputGroup`、`Drawer`、`AlertBanner` | 同一模型所有用户组（含默认组）百分比之和 `≤ 100%`；各组容量硬隔离互不借用；内置默认组 `is_default = 1` 禁止删除；写接口事务提交后广播 `config:reload` |
| 4 | `供应商与模型` | `providers` | **`CRUD /admin/api/providers` & `CRUD /admin/api/models`** | 同组内管理上游多 Key 与对外模型总容量。`ProviderKeyPool`、`CancelCapBadge`、`InputGroup`（RPM/TPM 不限）、`Slider`、`ConfirmDialog` | 模型总并发 `total_concurrency ≥ 1`；`total_rpm` / `total_tpm` 为 `null` 表示不限；`max_exec_seconds` 默认 `600`；`supports_cancel` 按 OpenRouter 名单预置（默认 `1`）；上游多 Key 按 `providerId` 内存游标 Round-Robin |
| 5 | `用户 / Key / 额度` | `users-keys`（对齐原型 `data-sb-view="users-keys"`） | **`CRUD /admin/api/users` & `POST /admin/api/keys` / `PATCH /admin/api/keys/:id`** | 用户 CRUD 与额度配置、Key 签发/停用/删除。`MaskedKeyCell`、`SecretBox`、`QuotaMeter`、`Select`、`InputGroup`、`ConfirmDialog` | 用户未指定组进默认组；Key 只绑定 `user_id`、**无 Key 级模型白名单**（权限继承用户组）；DB 只存 `key_hash`（SHA-256）与 `key_prefix`；明文 Key 仅签发时返回一次；额度周期枚举 `5h` / `1w` / `1m`，`quota_limit = null` 为不限 |
| 6 | `系统设置` | `settings` | **`GET /admin/api/settings` & `PUT /admin/api/settings`** | `gateway_settings` KV 读写（已知键：`service_qps_limit`、`grafana_embed_url`）。`InputGroup`、`Card`、`AlertBanner`、`KVList` | 第一层单机 QPS 走 `@fastify/rate-limit` 单机内存（不挂 Redis、不支持「不限」开关语义混淆，超限 429 `service_rate_limit` 不排队）；Grafana URL 保存后供大盘 iframe 使用 |

关于 `CRUD` 与 Key 删除的实现约定：TechDesign 6.3 以 `CRUD /admin/api/...` 表示标准资源增删改查，并明确列出 Key 的 `POST /admin/api/keys` 与 `PATCH /admin/api/keys/:id`（对应签发、停用/修改；Key 状态枚举含 `'active' | 'disabled' | 'deleted'`）。前端在封装 `api.ts` 时应按后端最终路由表集中定义，不要在页面组件里散落猜测的 URL。

### 1.4 顶部右侧工具条（非业务导航项）

| 工具 | 推荐组件与样式 | 行为契约 |
|---|---|---|
| `组件库规范`（原型可见短文案 `组件库`） | `.sb-topnav__util-btn`（或 React `Button variant="secondary" size="sm"`），打开时加 `.is-active` | 在现有原型中挂 `data-sb-view-target="design-system"`、`data-sb-view-title="组件库规范"`，点击后复用 `activateView("design-system")` 激活 `<section data-sb-view="design-system" hidden>`（内含 3 个 Tab：`ds-tokens`「Tokens & Tailwind v4」、`ds-primitives`「Layer 1 原语」、`ds-domain`「Layer 2 领域组件」，Tab 组名 `ds-tabs`）。它展示色彩 Token、15 个基础原语、10 组领域组件与语义映射，是设计资产入口，**不计入 6 个业务主导航项，也不请求 `/admin/api/*`**。Day-2 React 可实现为同一个非业务辅助视图 `viewId = "design-system"`（推荐，直接平移原型 3 Tab 结构）或规范 Drawer。注意原型 JS `activateView` 会给当前激活的所有 `[data-sb-view-target]` 统一写 `aria-current="page"`，导致规范按钮也拿到 `aria-current="page"`；React 版应让 6 个主导航用 `aria-current="page"`，而规范工具按钮用 `.is-active` + `aria-pressed` 表示展开/激活态 |
| `ADMIN_TOKEN` 状态药丸 | `AuthTokenPill`（`.sb-auth-pill` / `.is-protected`），内部放 `.sb-dot`（未保护 `sb-dot--neutral`，已验证 `sb-dot--success`） | 点击打开 `ADMIN_TOKEN` 输入弹窗（输入框 `type="password"`，支持清除）。文案区分「内网免登」「Token 已验证」「Token 无效 / 需重新输入」。注意：非空本地缓存不等于后端验证通过（详见 6.3） |
| 主题切换 | `.sb-topnav__util-btn`（单键切换，`data-sb-theme-toggle`）或 `.sb-segmented` 分段按钮（`data-sb-theme-set="light\|dark"`，原型实际采用此项） | 设置 `<html data-theme>`，持久化 `sb-theme`，同步按钮 `aria-pressed` 与 Grafana `?theme=` 参数；图标按钮必须有中文 `aria-label` |

### 1.5 `ui/` 零构建双协议原型与 Day-2 `web/` 的关系

| 维度 | `ui/` 零构建原型（现状保留） | Day-2 `web/` 生产前端（目标） |
|---|---|---|
| 技术栈 | 原生 HTML + 纯 CSS（`shoebill-ui.css` 串联 5 个文件）+ 原生 JS（`shoebill-ui.js` v0.2） | React + Vite + TypeScript + Tailwind CSS v4（`@tailwindcss/vite`）+ CVA + 精选 Radix |
| 协议兼容 | 同时支持 `file://` 直接双击打开与 `http://` 静态服务；无 `fetch()` 拉本地模板/JSON，无 module CORS 问题 | 通过 HTTP(S) 访问（Fastify `@fastify/static` 同源托管 `web/dist`，开发期 Vite Server 代理 `/admin`） |
| JS 加载方式 | 普通 `<script src="./shoebill-ui.js"></script>`，IIFE 包裹 `(function (global) { ... })(window)`，非 ES Module；`DOMContentLoaded` 后自动初始化，并暴露 `window.ShoebillUI` 6 个方法：`setTheme`、`toggleTheme`、`activateView`、`openOverlay`、`closeOverlay`、`recalcAllocator` | 编译为 ESM 打包产物；状态由 React `useState` / `useMemo` / `useEffect` 驱动；**不在 `web/` 页面加载 `shoebill-ui.js`**（避免 document 级事件委托与 React 受控状态双写冲突） |
| Token 共享单一事实源 | 运行时读取 `tokens.css` 的 CSS 自定义属性；`tokens.json` 仅供构建/工具侧消费，原型页面不 fetch 它 | `web/src/index.css` 通过桥接文件引入同一个 `ui/tokens.css`（见第 2、7 章）；图表序列色可读取 CSS 变量或 `tokens.json` |
| 样式共享方式 | 直接加载 `ui/shoebill-ui.css`（`tokens -> base -> layout -> primitives -> domain`） | 默认只加载 `ui/tailwind.theme.css`（含 Tailwind v4、`tokens.css`、`@theme inline`、`@layer base` 和 3 个自定义工具类），React 原语用 Tailwind 工具类重写；迁移期可选加载 `shoebill-ui.css` 复用 `.sb-*` 类（注意事项见 7.4） |
| 命令式 DOM vs 受控组件 | 通过 `data-sb-*` 属性 + `.is-active` / `.is-open` / `hidden` 切换 DOM | 通过 Props / State 渲染 `className`、`hidden`、ARIA 属性与文案；严禁同时挂 `data-sb-modal-open` 又让 React 管 `open` |

### 1.6 旧版 `.sb-sidebar*` 向后兼容说明

`ui/layout.css` 完整保留了旧版 Sidebar 与顶部面包屑样式，不会被 TopNav 新增规则覆盖，可用于旧原型或非 Shoebill 页面：

- 保留类名：`.sb-shell`、`.sb-sidebar`（宽 `--sb-sidebar-w` = `232px`，sticky 全高，`z-index: var(--sb-z-sidebar)` = `30`）、`.sb-brand`（`__mark`/`__title`/`__name`/`__sub`）、`.sb-sidebar__nav`、`.sb-nav-group`、`.sb-nav-label`、`.sb-nav-item`（`.is-active`）、`.sb-nav-item__text`、`.sb-nav-item__count`、`.sb-sidebar__footer`、`.sb-viewport`、`.sb-topbar`（`__left`/`__right`，高 56px，`background: var(--sb-bg-surface)` 非毛玻璃，`z-index: var(--sb-z-sticky)` = `20`）、`.sb-breadcrumb`（`__sep`/`__current`）。
- 视图切换运行时共用：`shoebill-ui.js` 中 `initSidebarNav()` 只是历史函数名，实际监听的是通用选择器 `[data-sb-view-target]`，面板为 `[data-sb-view]`，因此 Sidebar 和 TopNav 菜单都能调用同一 `activateView(viewId)`（切 `hidden`、`.is-active`、`aria-current`，更新 `[data-sb-breadcrumb-current]` 并 `scrollTo({ top: 0 })`）。
- 布局约束：业务新页面只选一种主骨架（推荐 `.sb-shell--topnav`），不要在同一页面同时渲染 Sidebar 与 TopNav 两套 6 项导航。旧 `.sb-shell` 在 `max-width: 1024px` 时折叠为顶部横向滚动导航；`.sb-shell--topnav` 则在 `max-width: 1120px` 折叠为品牌/工具 + 导航双行（见第 6 章）。

---

## 2. Design Tokens v0.2 与 Tailwind CSS v4 `@theme inline` 桥接

### 2.1 表面、边框、文字、品牌强调与遮罩全量色表

下表与 `ui/tokens.css` 逐值一致。`tokens.json` 路径说明：`surface` 下的键映射到 `--sb-bg-*`（除 `tooltip` 映射 `--sb-bg-tooltip`、`ringOffset` 映射 `--sb-ring-offset` 外），其中 v0.2 新增键为 **`header`** 与 **`ringOffset`**。

| 分组 | CSS 变量 | Light | Dark | `tokens.json` 路径（`color.light` / `color.dark` 下） | Tailwind 背景/文字示例 |
|---|---|---|---|---|---|
| 表面 | `--sb-bg-canvas` | `#F7F8FA` | `#0B0D11` | `surface.canvas` | `bg-canvas` |
| 表面 | `--sb-bg-surface` | `#FFFFFF` | `#12151B` | `surface.surface` | `bg-surface` |
| 表面 | `--sb-bg-subtle` | `#F1F3F6` | `#191D26` | `surface.subtle` | `bg-subtle` |
| 表面 | `--sb-bg-hover` | `#ECEFF4` | `#202633` | `surface.hover` | `bg-hover` |
| 表面 | `--sb-bg-sidebar` | `#FAFBFC` | `#0E1015` | `surface.sidebar` | `bg-sidebar` |
| 表面（v0.2 新增） | `--sb-bg-header` | `rgba(255, 255, 255, 0.88)` | `rgba(18, 21, 27, 0.88)` | `surface.header` | `bg-header`（TopNav 毛玻璃底） |
| 表面 | `--sb-bg-elevated` | `#FFFFFF` | `#171B24` | `surface.elevated` | `bg-elevated`（Modal/Drawer） |
| 表面 | `--sb-bg-tooltip` | `#0F172A` | `#F1F5F9` | `surface.tooltip` | `bg-tooltip`（Tooltip 底） |
| 焦点偏移（v0.2 新增） | `--sb-ring-offset` | `#FFFFFF` | `#12151B` | `surface.ringOffset`（驼峰） | `ring-offset-[var(--sb-ring-offset)]` 或自定义 box-shadow 偏移色 |
| 边框 | `--sb-border-subtle` | `#EAEEF4` | `#1E2330` | `border.subtle` | `border-border-subtle` |
| 边框 | `--sb-border-default` | `#DDE3EC` | `#282F3F` | `border.default` | `border-border` |
| 边框 | `--sb-border-strong` | `#C5CFDD` | `#3B455B` | `border.strong` | `border-border-strong` |
| 文字 | `--sb-text-primary` | `#0F172A` | `#F1F5F9` | `text.primary` | `text-ink` |
| 文字 | `--sb-text-secondary` | `#475569` | `#94A3B8` | `text.secondary` | `text-ink-secondary` |
| 文字 | `--sb-text-muted` | `#7B8798` | `#64748B` | `text.muted` | `text-ink-muted` |
| 文字 | `--sb-text-inverse` | `#FFFFFF` | `#0B0D11` | `text.inverse` | `text-ink-inverse` |
| 品牌强调 | `--sb-accent` | `#2563EB` | `#3B82F6` | `accent.base` | `bg-accent` / `text-accent` |
| 品牌强调 | `--sb-accent-hover` | `#1D4ED8` | `#60A5FA` | `accent.hover` | `bg-accent-hover` / `text-accent-hover` |
| 品牌强调 | `--sb-accent-soft` | `rgba(37, 99, 235, 0.08)` | `rgba(59, 130, 246, 0.14)` | `accent.soft` | `bg-accent-soft` |
| 品牌强调 | `--sb-accent-border` | `rgba(37, 99, 235, 0.24)` | `rgba(59, 130, 246, 0.34)` | `accent.border` | `border-accent-border` |
| 遮罩 | `--sb-backdrop` | `rgba(15, 23, 42, 0.36)` | `rgba(0, 0, 0, 0.62)` | `backdrop`（位于 `color.<theme>.backdrop`） | `bg-backdrop` |

### 2.2 6 类语义色（四级变量严格成组）

四级变量固定为：`--sb-<name>`（主色/状态点）、`--sb-<name>-soft`（软背景）、`--sb-<name>-border`（边框）、`--sb-<name>-text`（深/亮可读文字）。`tokens.json` 路径固定为 `color.<theme>.semantic.<name>.{base, soft, border, text}`（CSS 主色变量无 `-base` 后缀，JSON 中键名为 `base`）。

| `<name>` | Light：base / soft / border / text | Dark：base / soft / border / text | 固定业务用途 |
|---|---|---|---|
| `success` | `#059669` / `#ECFDF5` / `#A7F3D0` / `#047857` | `#34D399` / `rgba(16, 185, 129, 0.14)` / `rgba(52, 211, 153, 0.32)` / `#6EE7B7` | 直接放行、上游正常完成、健康/启用、`factor = 1.0`、`supports_cancel = true` |
| `queued` | `#0284C7` / `#F0F9FF` / `#BAE6FD` / `#0369A1` | `#38BDF8` / `rgba(56, 189, 248, 0.14)` / `rgba(56, 189, 248, 0.32)` / `#7DD3FC` | 排队后放行、排队中、信息提示（`.sb-alert--info` 也复用此色板） |
| `warning` | `#D97706` / `#FFFBEB` / `#FDE68A` / `#B45309` | `#FBBF24` / `rgba(245, 158, 11, 0.14)` / `rgba(251, 191, 36, 0.32)` / `#FCD34D` | 上游 429 降容斜纹、`0.5 < factor < 1.0`、接近上限、`504 exec_timeout`、`supports_cancel = false`、一次性 Key 警示 |
| `danger` | `#DC2626` / `#FEF2F2` / `#FECACA` / `#B91C1C` | `#F87171` / `rgba(239, 68, 68, 0.14)` / `rgba(248, 113, 113, 0.32)` / `#FCA5A5` | 网关 429 限流、401、403 权限（非额度）、404、502 上游错误、503 Fail-Closed、超 100% 分配错误、`factor <= 0.5` 降容触底 |
| `quota` | `#7C3AED` / `#F5F3FF` / `#DDD6FE` / `#6D28D9` | `#A78BFA` / `rgba(139, 92, 246, 0.14)` / `rgba(167, 139, 250, 0.32)` / `#C4B5FD` | **仅额度体系**：`insufficient_quota` 403、额度池 Meter、额度不足 KPI、额度提示条；绝不混入限流统计 |
| `neutral` | `#475569` / `#F1F5F9` / `#CBD5E1` / `#334155` | `#94A3B8` / `rgba(148, 163, 184, 0.14)` / `rgba(148, 163, 184, 0.28)` / `#CBD5E1` | 调用方取消、停用/禁用、不限（`null`）、未分配容量、轮询暂停、中性占位 |

常用语义 Tailwind 类示例（均由 `--color-<name>*` 生成）：`bg-success-soft text-success-text border-success-border`、`bg-danger-soft text-danger-text border-danger-border`、`bg-quota-soft text-quota-text border-quota-border`、`bg-quota text-white` 等。语义 Badge 推荐 `soft` 底 + `border` 边 + `text` 字三者搭配，保证双主题可读性。

### 2.3 用户组序列色、辅助纹理、阴影

| Token | Light | Dark | 用途与 `tokens.json` 对应 |
|---|---|---|---|
| `--sb-series-1` | `#2563EB` | `#3B82F6` | 第 1 个用户组 / 主序列；`series.light.series1`（无连字符） |
| `--sb-series-2` | `#0EA5E9` | `#38BDF8` | 第 2 个用户组；`series.<theme>.series2` |
| `--sb-series-3` | `#10B981` | `#34D399` | 第 3 个用户组；`series.<theme>.series3` |
| `--sb-series-4` | `#8B5CF6` | `#A78BFA` | 第 4 个用户组 / 补充序列；`series.<theme>.series4` |
| `--sb-series-5` | `#F59E0B` | `#FBBF24` | 第 5 个用户组 / 补充序列；`series.<theme>.series5` |
| `--sb-series-6` | `#64748B` | `#94A3B8` | 第 6 个用户组 / 汇总序列；`series.<theme>.series6` |

- 序列色 Tailwind 映射为 `bg-series-1` ~ `bg-series-6`、`text-series-1` ~ `text-series-6`、`border-series-1` ~ `border-series-6`。超过 6 个组时按 `(index % 6) + 1` 循环或合并「其他」，同时图例必须带组名文字（不能只靠颜色辨认）。
- `--sb-hatch-warning`（降容冻结区斜纹）与 `--sb-hatch-unalloc`（未分配容量斜纹）**只定义在 `tokens.css`，不在 `tokens.json`**：
  - `--sb-hatch-warning`：`-45deg`，4px 有色条纹 + 4px 浅条纹（8px 周期）；Light 有色 `rgba(217, 119, 6, 0.12)` / 浅纹 `rgba(217, 119, 6, 0.03)`，Dark 为 `rgba(251, 191, 36, 0.18)` / `rgba(251, 191, 36, 0.04)`。
  - `--sb-hatch-unalloc`：`-45deg`，4px `rgba(148, 163, 184, 0.14)`（Light）/ `rgba(148, 163, 184, 0.16)`（Dark）+ 4px `transparent`。

| 阴影 Token | Light | Dark | Tailwind 工具类 |
|---|---|---|---|
| `--sb-shadow-sm` | `0 1px 2px rgba(15, 23, 42, 0.04)` | `0 1px 2px rgba(0, 0, 0, 0.28)` | `shadow-sm` |
| `--sb-shadow-popover` | `0 4px 14px rgba(15, 23, 42, 0.08), 0 1px 3px rgba(15, 23, 42, 0.04)` | `0 8px 20px rgba(0, 0, 0, 0.42), 0 1px 4px rgba(0, 0, 0, 0.24)` | `shadow-popover` |
| `--sb-shadow-modal` | `0 16px 40px rgba(15, 23, 42, 0.14), 0 4px 12px rgba(15, 23, 42, 0.06)` | `0 20px 48px rgba(0, 0, 0, 0.56), 0 6px 16px rgba(0, 0, 0, 0.36)` | `shadow-modal` |

### 2.4 字体、字号、行高、间距、圆角、尺寸、z-index 与动效

| 分组 | CSS Token 与精确值 | `tokens.json` 键名与类型备注 |
|---|---|---|
| 字体族 | `--sb-font-sans`: `"Inter", -apple-system, BlinkMacSystemFont, "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Segoe UI", sans-serif`；`--sb-font-mono`: `"JetBrains Mono", "SFMono-Regular", ui-monospace, Menlo, Monaco, Consolas, monospace` | `typography.fontFamily.sans` / `.mono`；Tailwind 类 `font-sans` / `font-mono` |
| 字号 `--sb-text-*` | `2xs`=11px、`xs`=12px、`sm`=13px、`base`=14px（body 默认）、`md`=16px、`lg`=18px、`xl`=22px（页标题/指标值）、`2xl`=28px | `typography.fontSize.<同名键>`；Tailwind 类 `text-2xs` ~ `text-2xl`（含自定义 `text-md`） |
| 行高 `--sb-lh-*` | `tight`=1.25、`base`=1.5、`relaxed`=1.65 | `typography.lineHeight.<键>`（数字，无单位）；未映射进 `@theme inline`，需要时用 `leading-[var(--sb-lh-tight)]` |
| 间距 `--sb-space-*`（4px 网格） | `1`=4px、`2`=8px、`3`=12px、`4`=16px、`5`=20px、`6`=24px、`8`=32px、`10`=40px、`12`=48px（无 7/9/11 档） | `spacing` 下字符串键 `"1"`, `"2"`, ..., `"12"`（值带 `px`）；Tailwind 默认间距 `p-1`/`p-4` 等本身基于 4px 网格可直接使用 |
| 圆角 `--sb-radius-*` | `xs`=4px、`sm`=6px、`md`=8px、`lg`=10px、`pill`=9999px | `radius.xs/sm/md/lg/pill`；Tailwind 类 `rounded-xs` ~ `rounded-pill` |
| 布局尺寸 | `--sb-sidebar-w: 232px`（旧 Sidebar 兼容）、`--sb-topbar-h: 56px`（TopNav 与 `.sb-topbar` 高度）、`--sb-max-w: 1440px`（`.sb-main` / `.sb-topnav__inner` 最大宽） | `dimensions.sidebarWidth` / `topbarHeight` / `maxContentWidth`；Tailwind 用 `h-[var(--sb-topbar-h)]`、`max-w-[var(--sb-max-w)]` |
| 控件高度 | `--sb-control-h-sm: 26px`、`--sb-control-h-md: 32px`、`--sb-control-h-lg: 36px` | `dimensions.controlHeightSm` / `controlHeightMd` / `controlHeightLg` |
| z-index `--sb-z-*` | `sticky`=20、`sidebar`=30（TopNav 也复用此层级）、`dropdown`=40、`modal`=60、`toast`=80（无 50 档） | `zIndex.sticky/sidebar/dropdown/modal/toast`（JSON 数字）；Tailwind 用 `z-[var(--sb-z-modal)]` 等 |
| 动效 | `--sb-ease: cubic-bezier(0.16, 1, 0.3, 1)`；`--sb-dur-fast: 120ms`（hover/开关/位移）；`--sb-dur-base: 180ms`（主题色/进度条宽度） | `motion.easing` / `durationFast` / `durationBase` |

### 2.5 `ui/tailwind.theme.css` 桥接规范

#### 2.5.1 为什么不能放进 `shoebill-ui.css`

`ui/tailwind.theme.css` 是 **Tailwind CSS v4 构建期专用桥接文件**，文件头注释已明确：`Do NOT @import this file inside ui/shoebill-ui.css or zero-build ui/index.html.` 原因有三点：

1. 文件首行含 `@import "tailwindcss";` 与 `@theme inline { ... }`、`@custom-variant dark (...)`。这些依赖 Tailwind v4 PostCSS/Vite 编译器求值；浏览器在零构建环境（尤其 `file://`）不会编译 `@theme inline`，还可能原样把 `@theme` 当未知规则忽略。
2. 若把它串进 `ui/shoebill-ui.css`，会向零构建原型注入整套 Tailwind Preflight，破坏现有 `.sb-*` 基于浏览器默认边距/盒模型的视觉回归基线，同时违背文件头 `Strict Cascade Order: Tokens -> Base -> Layout -> Primitives -> Domain`。
3. `tokens.json` 的 `"tailwindBridge": "./tailwind.theme.css"` 已将两者显式解耦：零构建用 `shoebill-ui.css`，Vite 构建用 `tailwind.theme.css`。

#### 2.5.2 `dark:` 变体绑定到 `data-theme`

桥接文件中必须原样保留：

```css
@import "tailwindcss";
@import "./tokens.css";

@custom-variant dark (&:where([data-theme="dark"], [data-theme="dark"] *));
```

- Tailwind v4 默认 `dark:` 跟随操作系统媒体查询 `prefers-color-scheme`；这里自定义为匹配元素自身或祖先上的 `[data-theme="dark"]`。
- 因为 `shoebill-ui.js`（以及 Day-2 React 的 `setTheme`）都把 `data-theme` 写在 `document.documentElement`（`<html>`）上，所有后代元素的 `dark:bg-*`、`dark:text-*` 类都会与 CSS 变量双主题同步切换，不受用户操作系统主题干扰。由于颜色本身已通过 `var(--sb-*)` 随主题变化，大多数组件只需写 `bg-surface text-ink` 语义类即可自动适配双主题，`dark:` 仅用于少量额外覆盖。

#### 2.5.3 `@theme inline` 与工具类完整映射对照

`@theme inline` 的关键语义是：生成的 Tailwind 工具类直接引用运行时 `var(--sb-...)`，而不是把某一套静态色值内联固化到类里，因此切换 `<html data-theme>` 无需重新生成 CSS。

| 桥接主题变量 | 引用的 Token | 对应 Tailwind 工具类速查 |
|---|---|---|
| `--color-canvas` / `--color-surface` / `--color-subtle` | `--sb-bg-canvas` / `--sb-bg-surface` / `--sb-bg-subtle` | `bg-canvas`、`bg-surface`、`bg-subtle` |
| `--color-hover` / `--color-sidebar` / `--color-header` | `--sb-bg-hover` / `--sb-bg-sidebar` / `--sb-bg-header` | `bg-hover`、`bg-sidebar`、`bg-header` |
| `--color-elevated` / `--color-tooltip` / `--color-ring-offset` | `--sb-bg-elevated` / `--sb-bg-tooltip` / `--sb-ring-offset` | `bg-elevated`、`bg-tooltip`、`bg-ring-offset`（ring 偏移建议写 `ring-offset-[var(--sb-ring-offset)]`） |
| `--color-border-subtle` / `--color-border` / `--color-border-strong` | `--sb-border-subtle` / `--sb-border-default` / `--sb-border-strong` | `border-border-subtle`、`border-border`（默认边框）、`border-border-strong` |
| `--color-ink` / `--color-ink-secondary` / `--color-ink-muted` / `--color-ink-inverse` | `--sb-text-primary` / `-secondary` / `-muted` / `-inverse` | `text-ink`、`text-ink-secondary`、`text-ink-muted`、`text-ink-inverse` |
| `--color-accent` / `--color-accent-hover` / `--color-accent-soft` / `--color-accent-border` | `--sb-accent` 系列 | `bg-accent`、`text-accent-hover`、`bg-accent-soft`、`border-accent-border` |
| `--color-success`（及 `-soft` / `-border` / `-text`） | `--sb-success*` | `bg-success`、`bg-success-soft`、`border-success-border`、`text-success-text` |
| `--color-queued`（及 `-soft` / `-border` / `-text`） | `--sb-queued*` | `bg-queued`、`bg-queued-soft`、`border-queued-border`、`text-queued-text` |
| `--color-warning`（及 `-soft` / `-border` / `-text`） | `--sb-warning*` | `bg-warning`、`bg-warning-soft`、`border-warning-border`、`text-warning-text` |
| `--color-danger`（及 `-soft` / `-border` / `-text`） | `--sb-danger*` | `bg-danger`、`bg-danger-soft`、`border-danger-border`、`text-danger-text` |
| `--color-quota`（及 `-soft` / `-border` / `-text`） | `--sb-quota*` | `bg-quota`、`bg-quota-soft`、`border-quota-border`、`text-quota-text` |
| `--color-neutral`（及 `-soft` / `-border` / `-text`） | `--sb-neutral*` | `bg-neutral`、`bg-neutral-soft`、`border-neutral-border`、`text-neutral-text`（注意 `bg-neutral` 使用的是 `--sb-neutral` 而非 Tailwind 默认 neutral 色阶之一） |
| `--color-series-1` ~ `--color-series-6` | `--sb-series-1` ~ `--sb-series-6` | `bg-series-1`、`text-series-2`、`border-series-3` 等 |
| `--color-backdrop` | `--sb-backdrop` | `bg-backdrop`（Radix Overlay 用 `bg-backdrop/80` 等透明度语法前先验证 rgba 混合表现，稳妥写法 `bg-[var(--sb-backdrop)]`） |
| `--font-sans` / `--font-mono` | `--sb-font-sans` / `--sb-font-mono` | `font-sans`、`font-mono` |
| `--text-2xs` ~ `--text-2xl`（8 档） | `--sb-text-2xs` ~ `--sb-text-2xl` | `text-2xs`、`text-xs`、`text-sm`、`text-base`、`text-md`、`text-lg`、`text-xl`、`text-2xl` |
| `--radius-xs` / `sm` / `md` / `lg` / `pill` | `--sb-radius-*` | `rounded-xs`、`rounded-sm`、`rounded-md`、`rounded-lg`、`rounded-pill` |
| `--shadow-sm` / `popover` / `modal` | `--sb-shadow-*` | `shadow-sm`、`shadow-popover`、`shadow-modal` |

`@theme inline` 之外，`tailwind.theme.css` 还提供两层基础样式与 3 个具名工具类（注意它们不在 `@theme inline` 内，也不是动态颜色名映射）：

| 类名 / 选择器 | 定义位置 | 精确内容 | 典型用法 |
|---|---|---|---|
| `@layer base`：`html, body` / `*` / `:focus-visible` / `[hidden]` | `tailwind.theme.css` | body 使用 `--sb-bg-canvas`、`--sb-text-primary`、`--sb-font-sans`、`--sb-text-base`、`--sb-lh-base` 并抗锯齿；`*` 默认 `border-color: var(--sb-border-default)`；`:focus-visible` 为 `2px solid var(--sb-accent)`、`outline-offset: 2px`；`[hidden]` 强制 `display: none !important` | 全局基础可直接依赖；`[hidden]` 与 React `hidden` 属性配合可靠隐藏面板 |
| `.sb-tabular-mono` | `tailwind.theme.css` `@layer utilities` | `font-family: var(--sb-font-mono); font-variant-numeric: tabular-nums;` | 所有遥测数字、Token、时间戳、Key 片段（可直接与 Tailwind 字号类叠加） |
| `.bg-hatch-warning` | `tailwind.theme.css` `@layer utilities` | `background-image: var(--sb-hatch-warning);` | 并发 Gauge 右侧降容冻结区（对应 `.sb-gauge__degraded`） |
| `.bg-hatch-unalloc` | `tailwind.theme.css` `@layer utilities` | `background-image: var(--sb-hatch-unalloc);` | 容量分配堆叠条未分配余量底色（对应 `.sb-stacked-bar` 默认底） |

用户点名的工具类核对：`bg-canvas`、`bg-surface`、`bg-header`、`border-border`、`text-ink`、`bg-quota-soft`、`text-quota-text`、`sb-tabular-mono`、`bg-hatch-warning`、`bg-hatch-unalloc` 均真实存在于 `tailwind.theme.css` 的定义链中，可放心使用。

### 2.6 `ui/tokens.json` v0.2.0 键名结构

`tokens.json` 是嵌套 JSON 树而非 CSS 变量扁平转储，顶层精确键为：

```text
$schema               "https://json-schema.org/draft/2020-12/schema"
name                  "shoebill-gateway-tokens"
version               "0.2.0"
tailwindBridge        "./tailwind.theme.css"        // v0.2 新增桥接文件指针
color                 { light: {...}, dark: {...} }
  ├─ surface          { canvas, surface, subtle, hover, sidebar, header, elevated, tooltip, ringOffset }
  ├─ border           { subtle, default, strong }
  ├─ text             { primary, secondary, muted, inverse }
  ├─ accent           { base, hover, soft, border }
  ├─ semantic         { success, queued, warning, danger, quota, neutral }  // 每个含 { base, soft, border, text }
  └─ backdrop         string
series                { light: { series1..series6 }, dark: { series1..series6 } }  // 键名 series1 无连字符
typography            { fontFamily: { sans, mono }, fontSize: { "2xs".."2xl" }, lineHeight: { tight: 1.25, base: 1.5, relaxed: 1.65 } }
spacing               { "1", "2", "3", "4", "5", "6", "8", "10", "12" }            // 字符串值带 px
radius                { xs, sm, md, lg, pill }
dimensions            { sidebarWidth, topbarHeight, maxContentWidth, controlHeightSm, controlHeightMd, controlHeightLg }
shadow                { light: { sm, popover, modal }, dark: { sm, popover, modal } }
zIndex                { sticky: 20, sidebar: 30, dropdown: 40, modal: 60, toast: 80 } // 数值型
motion                { easing, durationFast, durationBase }                        // 时长为带 ms 的字符串
```

跨端注意事项：
- `tokens.json` **不包含** `--sb-hatch-warning`、`--sb-hatch-unalloc` 两个渐变纹理，也不在 JSON 中重复导出 `lineHeight` 单位字符串；这两项始终从 CSS 变量获取。
- 若在前端代码中消费 JSON（例如给自绘 SVG 图表取序列色），建议用静态 `import tokens from '...'` 由 Vite 打包或读 CSS 变量 `getComputedStyle(document.documentElement).getPropertyValue('--sb-series-1')`，保证 Dark 下取到对应主题色；不要硬编码 Light 色值。

---

## 3. React + Tailwind + shadcn/ui 风格组件库架构（`web/src/components/`）

### 3.1 选型与代码组织原则

1. **自托管轻量源码（shadcn/ui 模式而非引入 shadcn 运行时包）**：组件源码直接落在 `web/src/components/ui/*` 与 `web/src/components/domain/*`，由项目团队拥有并演进；不从 npm 安装名为 `shadcn` 的运行时依赖，也不引入重型企业组件库。
2. **CVA + `cn()` 统一变体**：用 `class-variance-authority` 声明 `variant` / `size` 映射，用 `cn()`（`clsx` + `tailwind-merge`）合并受控状态类（`.is-active` 等）与外部传入的 `className`，消除字符串拼接冲突。
3. **Radix 白名单严格收敛为 5 个包**：仅对高无障碍复杂度组件引入 `@radix-ui/*`：
   - `@radix-ui/react-dialog`：驱动 `Dialog`（Modal）、`ConfirmDialog` 和 `Drawer`（Drawer 只是 Dialog 内容贴右侧滑出的布局变体，不引入 `vaul` 或 `AlertDialog`）；
   - `@radix-ui/react-select`：驱动 `Select`（含键盘上下键、类型检索、Portal 定位、焦点管理）；
   - `@radix-ui/react-tabs`：驱动 `Tabs`（含 `role="tablist"`、方向键切换、`aria-selected` 与关联面板）；
   - `@radix-ui/react-tooltip`：驱动 `Tooltip`（键盘焦点可触发、延迟与悬停协同）；
   - `@radix-ui/react-switch`：驱动 `Switch`（`role="switch"`、`aria-checked` 与键盘空格切换）。
   **其余所有组件一律使用纯 Tailwind + CVA（或原生 HTML 元素）**：Button、Badge、StatusDot、Card、Input/InputGroup、Slider（原生 `<input type="range">`）、DataTable/Skeleton/Empty/Pagination、AlertBanner、SecretBox、LivePollingPill/AuthTokenPill/KVList、Progress/StackedBar 等均不引 Radix。不要自行添加 `@radix-ui/react-alert-dialog`、`@radix-ui/react-slider`、`@radix-ui/react-slot` 等白名单外包。
4. **纯受控、零全局脚本冲突**：React 组件只用 Props / State 控制可见性、选中态与文案。不把 `shoebill-ui.js` 引进 `web/`，不给受控 React 元素挂 `data-sb-modal-open`、`data-sb-copy`、`data-sb-view-target` 等原型命令式钩子。`data-sb-*` 属性仅在保持零构建原型 `ui/` 时有效。
5. **CSS 组合方式二选一（推荐 A）**：
   - **方案 A（推荐 Day-2 全新实现）**：只引入 `ui/tailwind.theme.css`，组件全部使用 Tailwind 工具类，在下表「对应 `ui/*.css` 类名」中保持视觉/结构等价（不依赖 `.sb-*` 样式存在）。本文后续代码示例默认遵循方案 A（其中 HttpCode 示例为便于对照列出等价 Token 类）。
   - **方案 B（迁移期复用 `.sb-*` 类）**：同时引入 `ui/shoebill-ui.css` 和 Tailwind 桥接，组件直接拼接 `sb-*` 类与 `.is-*` 状态类。注意：`primitives.css` / `layout.css` / `domain.css` 的规则是**非分层（unlayered）**样式，在 CSS Cascade Layers 中优先级高于 Tailwind 的 `@layer utilities`——例如 `.sb-badge { height: 22px }` 会压过 `h-6`，混用时不要用 Tailwind 类去硬改 `.sb-*` 的基础尺寸。

### 3.2 `web/src/components/ui/*` 15 个基础原语清单表

下表中的 `ui/primitives.css` 类名均已逐一对照源文件核实（个别布局辅助类标注来自 `layout.css`）。Props 列给出 Day-2 React 组件应暴露的最小核心契约；Radix 原语额外透传其底层标准属性（`open`、`onOpenChange`、`disabled`、`id` 等）。

| # | 组件（建议文件） | 是否依赖 Radix | 对应 `ui/primitives.css`（或标注文件）类名 | 主要 Props / Variants 契约 |
|---|---|---|---|---|
| 1 | `Button`（`button.tsx`） | 否 | `.sb-btn`；变体 `--primary`、`--secondary`、`--ghost`、`--danger`、`--danger-soft`；尺寸 `--sm`（26px，默认 32px，`--lg` 36px）、`--icon`；状态 `:disabled` / `.is-disabled` / `.is-loading`（内置旋转圈） | `variant?: 'primary' \| 'secondary' \| 'ghost' \| 'danger' \| 'danger-soft'`（默认 `secondary`）、`size?: 'sm' \| 'md' \| 'lg'`、`loading?: boolean`（同时置 `disabled` 与 `aria-busy`）、`iconOnly?: boolean`、`type?: 'button' \| 'submit'`（默认 `button` 防误提交表单） |
| 2 | `Badge`（`badge.tsx`） | 否 | `.sb-badge`（默认 22px 高）、`--sm`（19px）、`--mono`（等宽方角）；语义 `--success` / `--queued` / `--warning` / `--danger` / `--quota` / `--neutral` / `--accent` / `--outline`；基础无变体类即灰底 | `variant?: 'default' \| 'success' \| 'queued' \| 'warning' \| 'danger' \| 'quota' \| 'neutral' \| 'accent' \| 'outline'`、`size?: 'default' \| 'sm'`、`mono?: boolean`；可内嵌 `<StatusDot />`，纯展示不伪造按钮语义 |
| 3 | `StatusDot`（`status-dot.tsx`） | 否 | `.sb-dot`（7px 圆点，`background: currentColor`）+ `--success` / `--queued` / `--warning` / `--danger` / `--quota` / `--neutral`；光晕修饰 `.sb-dot--pulse` | `tone?: 'success' \| 'queued' \| 'warning' \| 'danger' \| 'quota' \| 'neutral'`、`pulse?: boolean`（仅表达存活/实时状态，不代表可点击）；装饰场景默认 `aria-hidden="true"`，独立表达状态时配可见中文文案或 `sr-only` 文本 |
| 4 | `Card`（`card.tsx`） | 否 | `.sb-card`、`--subtle`（灰底无影）、`--interactive`（hover 强边框）；子类 `__header`、`__title`、`__desc`、`__actions`、`__body`、`__body--flush`（去内边距放表格）、`__footer`（`--sb-bg-subtle` 底 + 上边框） | 拆分为组合式导出 `Card`、`CardHeader`、`CardTitle`、`CardDescription`、`CardActions`、`CardBody`、`CardFooter`；`Card` 支持 `subtle?: boolean`、`interactive?: boolean`；内容区 `flush?: boolean` |
| 5 | `Input` & `InputGroup`（含 `UnlimitedToggle`）（`input.tsx` / `input-group.tsx`） | 否 | `.sb-field`、`.sb-label`、`.sb-hint`、`.sb-error-text`；`.sb-input`（`--sm`、`.is-error`）；`.sb-input-group`（`.is-unlimited`）+ `.sb-input`（组内去边框）+ `.sb-input-addon` + `.sb-unlimited-toggle`（`[aria-pressed="true"]`） | `Input`: `size?: 'sm' \| 'md'`、`invalid?: boolean`（映射 `.is-error` 或 danger 边框 + `aria-invalid`）、`hint?: string`、`error?: string`。`InputGroup`: `value: number \| string`、`unit?: string`（如 `RPM`、`TPM`）、`unlimited?: boolean`（`true` 时传出的业务值为 `null`）、`onUnlimitedChange?: (next: boolean) => void`、`onValueChange`、`placeholderUnlimited?: string`（默认 `"不限"`）。`UnlimitedToggle` 是组内右端 `<button type="button" aria-pressed={unlimited}>`；开启不限时输入框 `disabled`、placeholder 为「不限」，关闭时恢复上一次数值（等价原型 `data-sb-prev-val` 行为）并聚焦。**单机 QPS、并发上限等不允许 `null` 的字段不挂此开关** |
| 6 | `Select`（`select.tsx`） | **是**：`@radix-ui/react-select` | 触发器对齐 `.sb-select` 与 `.sb-select--sm` 的高度/边框/内边距；`primitives.css` 未提供 Portal 下拉内容类，Content/Item 需用 Tailwind 补齐：`z-[var(--sb-z-dropdown)] rounded-md border border-border bg-surface text-ink shadow-popover`，Item 高 32px、hover `bg-subtle`、选中 `bg-accent-soft text-accent` | 组合式封装 `Select`（`value`、`defaultValue`、`onValueChange`、`disabled`、`placeholder`）与 `options: Array<{ value: string; label: string; disabled?: boolean }>` 或子组件 `SelectItem`；保留 ChevronDown（`lucide-react`，`aria-hidden`）与 Check 指示；空值筛选项用显式哨兵值（如 `value="all"`）在组件边界转换为 `undefined`，不要把空字符串塞给 Radix Select.Item（Radix 禁止 Item value 为空串） |
| 7 | `Switch`（`switch.tsx`） | **是**：`@radix-ui/react-switch` | 参考 `.sb-switch`（label 容器）与 `.sb-switch__track`（34×20px 圆角轨道、14px 白滑块、开启时位移 14px）。注意 CSS 中轨道依赖 `input:checked + track` 兄弟选择器；Radix Root 是 `button[role="switch"]` + Thumb `span`，React 中需用 `data-[state=checked]:bg-accent` / `data-[state=checked]:translate-x-[14px]` 驱动，或受控加类 | `checked?: boolean`、`defaultChecked?: boolean`、`onCheckedChange?: (checked: boolean) => void`、`disabled?: boolean`、`label?: string`（用 `<label htmlFor>` 或 `aria-labelledby` 关联文本，不要只给开关图标） |
| 8 | `Slider`（`slider.tsx`） | 否（原生 `input[type=range]`） | `.sb-slider`（5px 高轨道、14px `--sb-accent` 圆形滑块） | `min?: number`（默认 0）、`max?: number`（默认 100）、`step?: number`（分配场景默认 1）、`value: number`、`onValueChange: (value: number) => void`、`disabled?: boolean`、`aria-label: string`（分配器中与同组用户组名称关联） |
| 9 | `Tabs`（`tabs.tsx`） | **是**：`@radix-ui/react-tabs` | `.sb-tabs`（下边框滚动容器）、`.sb-tab`（`.is-active` 时文字加粗 + 底部 2px `--sb-accent` 条；React 中同时支持 `data-[state=active]:...`）；分段模式对应 `.sb-segmented` + `.sb-segmented__item`（`.is-active` 白底微阴影） | `value`、`defaultValue`、`onValueChange`、`variant?: 'underline' \| 'segmented'`、`items?: Array<{ value: string; label: ReactNode; content?: ReactNode; disabled?: boolean }>` 或组合式 `TabsList` / `TabsTrigger` / `TabsContent`；切换区域短文案用 Tabs，纯本地模式开关可用纯 CVA SegmentedControl（不引额外 Radix） |
| 10 | `Tooltip`（`tooltip.tsx`） | **是**：`@radix-ui/react-tooltip` | 视觉对齐纯 CSS 参考 `[data-sb-tooltip]::after`（底色 `--sb-bg-tooltip`、字色 `--sb-text-inverse`、`12px` 字号、`max-width: 260px`、圆角 `--sb-radius-sm`、阴影 `--sb-shadow-popover`）。React 内容层用 `bg-tooltip text-ink-inverse max-w-[260px] rounded-sm px-2.5 py-1.5 text-xs shadow-popover z-[var(--sb-z-dropdown)]` | `content: ReactNode`、`children`（单个可聚焦触发元素，内部组合 `TooltipTrigger asChild` 无需 `@radix-ui/react-slot`，由 Radix 自带依赖处理，组件源码只直接 import `@radix-ui/react-tooltip`）、`side?: 'top' \| 'right' \| 'bottom' \| 'left'`（默认 `top`）、`sideOffset?: number`（默认 7）、`delayDuration?: number`（默认 200）；交互表单内只放纯文本提示，长公式同时提供可见说明或帮助按钮；页面根部包一个 `TooltipProvider` |
| 11 | `Dialog` / `ConfirmDialog` / `Drawer`（`dialog.tsx` / `drawer.tsx`） | **是**：`@radix-ui/react-dialog`（三者共用，不用 AlertDialog） | 参考遮罩 `.sb-modal-backdrop` / `.sb-drawer-backdrop`（注意 CSS 默认 `display:none`，加 `.is-open` 才 `display:flex`；React 方案 A 直接用 Tailwind `fixed inset-0 bg-[var(--sb-backdrop)] z-[var(--sb-z-modal)]`）；内容 `.sb-modal`（默认 `max-width: 480px`、`max-height: 90vh`、`--sb-radius-lg`、elevated 底；`--sm` 380px、`--lg` 640px）、`.sb-drawer`（宽 480px、高 `100vh`、左侧 1px 边框）；共用 `__header`/`__title`/`__body`/`__footer`（Drawer 有对应 `sb-drawer__*` 前缀类） | `Dialog` / `Drawer`: `open: boolean`、`onOpenChange: (open: boolean) => void`、`title: string`、`description?: string`、`children`、`footer?: ReactNode`、`size?: 'sm' \| 'md' \| 'lg'`；`Drawer` 额外支持 `side?: 'right'`（MVP 固定右侧）与宽 `max-w-[480px]`。`ConfirmDialog`: `open`、`onOpenChange`、`title`、`description`、`confirmLabel?: string`（默认「确认」）、`cancelLabel?: string`（默认「取消」）、`tone?: 'danger' \| 'primary'`（默认 `danger` 用危险按钮）、`onConfirm: () => void \| Promise<void>`（异步时 `loading` 防重复提交）、`trigger?: ReactNode`。必须包含 `Dialog.Title` / `Dialog.Description`（或用 `aria-describedby={undefined}` 显式声明无描述） |
| 12 | `DataTable` + `Skeleton` + `Empty` + `Pagination`（`data-table.tsx` / `skeleton.tsx` / `empty.tsx` / `pagination.tsx`） | 否 | 表格 `.sb-table-wrap`（横向 `overflow-x: auto`）、`.sb-table`（`--dense` 紧凑行；`th.is-num` 数值右对齐、`tr.is-clickable` 可点击行）、`.sb-table-footer`；骨架 `.sb-skeleton`（`sb-shimmer` 动画）；空态 `.sb-empty`（`__icon`/`__title`/`__desc`）；分页 `.sb-pagination`（`__info`/`__controls`/`__btn`，按钮 `.is-active`、`:disabled`） | `DataTable<T>`: `columns: Array<{ key: string; header: ReactNode; render: (row: T) => ReactNode; numeric?: boolean; className?: string }>`、`rows: T[]`、`rowKey: (row: T) => string`、`loading?: boolean`（渲染 `Skeleton` 行）、`empty?: { title: string; description?: string; action?: ReactNode }`、`dense?: boolean`、`onRowClick?: (row: T) => void`、`emptyLabel?: string`。`Skeleton`: `className?: string`。`Pagination`: `page: number`、`pageSize: number`、`total: number`、`onPageChange: (page: number) => void`（当前页按钮 `aria-current="page"` 并高亮，首末页禁用上一页/下一页；`th` 加 `scope="col"`）。若行本身可点击打开 Drawer，行内按钮/链接须 `e.stopPropagation()`，避免冒泡触发抽屉 |
| 13 | `AlertBanner`（`alert.tsx`） | 否 | `.sb-alert`（`__icon`、`__content`、`__title`、`__desc`）；变体 **只有** `--info`（queued 蓝）、`--warning`（琥珀）、`--danger`（红）、`--quota`（紫）——`primitives.css` 中**没有** `.sb-alert--success` | `variant?: 'info' \| 'warning' \| 'danger' \| 'quota'`（默认 `info`）、`title: ReactNode`、`description?: ReactNode`、`icon?: ReactNode`（Lucide 图标加 `aria-hidden="true"`）、`action?: ReactNode`。错误阻断类横幅配 `role="alert"`，普通说明用 `role="note"` 或不加；超额分配用 `danger`，额度硬门槛说明用 `quota` |
| 14 | `SecretBox`（`secret-box.tsx`） | 否（复制按钮用纯 CVA Button + 原生 Clipboard） | `.sb-secret-box`（琥珀软底边框警示容器）、`__head`（标题/提示头）、`__value`（白底等宽 `tabular-nums` 值区，`word-break: break-all`）、`__warn`（「仅此一次显示」说明）；内嵌复制按钮参考 `.sb-copy-btn`（`.is-copied` 绿态）或 Button | `secret: string`、`label?: string`（默认「新网关 Key 明文」）、`warning?: string`（默认「关闭弹窗后将不再显示明文，请立即复制并妥善保存」）、`onCopy?: (text: string) => void`、`onDone?: () => void`。仅保存在弹窗内存 `state`：不写入 `localStorage`、不打印 `console`、不上报埋点；弹窗关闭或收到新签发响应前必须清空 `secret`（对齐 `resetKeyIssueModal` 行为）；复制优先 `navigator.clipboard.writeText`，失败回退隐藏 `textarea` + `execCommand('copy')`，「已复制」反馈 1500ms 后恢复 |
| 15 | `LivePollingPill` / `AuthTokenPill` / `KVList`（`status-pills.tsx` / `kv-list.tsx`） | 否 | `LivePollingPill`：`.sb-poll-pill`（`.is-paused` 灰底）、`__status`、`__time`（等宽 `tabular-nums`）、`__btn`（20px 圆钮），内嵌 `.sb-dot`；`AuthTokenPill`：`.sb-auth-pill`（`.is-protected` 绿色软底边框）、`__label`（JS 查询钩子对应文本位）；`KVList`：`.sb-kv-list`、`.sb-kv-row`（`140px minmax(0,1fr)` 网格）、`.sb-kv-key`、`.sb-kv-val` | `LivePollingPill`: `paused: boolean`、`lastUpdatedAt?: Date \| null`、`onTogglePause: () => void`、`onRefreshNow?: () => void`、`staleError?: boolean`。按钮设置 `aria-label={paused ? '恢复 5s 轮询' : '暂停 5s 轮询'}`（原型 JS 另将 `aria-pressed` 设为 `paused`，React 保持一致即可）；文案「5s 实时」/「已暂停」。`AuthTokenPill`: `status: 'open' \| 'unverified' \| 'verified' \| 'invalid'`、`onClick: () => void`；`verified` 才加 `.is-protected`（或 Tailwind `border-success-border bg-success-soft text-success-text`），文案「Token 已验证」，`open` 文案「内网免登」。`KVList`: `items: Array<{ key: string; label: ReactNode; value: ReactNode }>`；用 `<div className="sb-kv-list">` + `<div className="sb-kv-row"><div className="sb-kv-key">…</div><div className="sb-kv-val">…</div></div>` 行结构（与当前 `index.html` 完全一致，内联 `<style>` 已不重复定义 `.sb-kv-*`）；纯 Tailwind 方案 A 则用等价 `grid grid-cols-[140px_minmax(0,1fr)] max-[540px]:grid-cols-1 gap-3` |

补充原语（无独立编号、归入上述组件内部使用）：
- 进度条 / 堆叠条：对应 `.sb-progress`（`--sm` 5px、`--lg` 10px，默认 7px）+ `.sb-progress__fill`（`--success`/`--queued`/`--warning`/`--danger`/`--quota`）与 `.sb-stacked-bar` / `.sb-stacked-bar__seg`。React 中直接写 `<div role="progressbar" ...><div style={{ width: `${pct}%` }} /></div>` 或使用 Tailwind 轨道类，宽度过渡加 `motion-reduce:transition-none`。
- 复制代码片段：`.sb-code-copy` / `__text` / `.sb-copy-btn` 可在 SecretBox 与详情 KV 内复用视觉结构。
- FilterBar：页面筛选区对应 `.sb-filter-bar`、`__controls`、`__search`，Day-2 可用 `<Card>` 或 Tailwind `flex flex-wrap items-center justify-between gap-3 rounded-md border border-border bg-surface px-4 py-3` 实现，页面自行组合不抽象巨型 Filter 单体。
- 纯 Tailwind Tooltip 替代说明：如果局部只读图标旁想完全免 JS，可使用 `title` 原生提示或键盘可聚焦帮助文本；组件库标准路径仍统一走 Radix `Tooltip`，避免混用两套行为。

### 3.3 `web/src/components/domain/*` 10 个 Shoebill 领域组件清单表

以下组件沉淀网关业务词典与计算规则，目录位于 `web/src/components/domain/`。样式类名逐一对照 `ui/domain.css`（`domain.css` 注释编号把 `InstanceTag` 单列为第 11 小节，本文按需求将 `ProviderKeyPool` 与 `InstanceTag` 合并为第 10 项）。

| # | 领域组件 | 对应 `ui/domain.css` 核心类名（含状态类） | 数据来源 | PRD / TechDesign 约束与 Props 契约 |
|---|---|---|---|---|
| 1 | `MetricCard`（含 `--quota`） | `.sb-metric`、`.sb-metric--quota`、`__head`、`__label`、`__value`（22px 等宽 600 字重）、`__meta`；帮助图标 `.sb-help-trigger` | `GET /admin/api/dashboard/live` 聚合结果（实时并发/排队 KPI），以及后端 PromQL 聚合指标（请求量、RPM、成功率、触发限流拆分、执行时长分位数；若后端 `/live` 未返回某项，须由明确的数据接口或 Grafana 面板提供，不伪造字段）。具体字段名以 `LiveStatusDTO` 为准 | Props：`label`、`value`、`unit?: string`、`tone?: 'default' \| 'quota'`、`helpText?: string`（配 Radix Tooltip + 可键盘聚焦 `.sb-help-trigger` 按钮）、`meta?: ReactNode`、`footerBadge?: ReactNode`。`tone === 'quota'` 时加 `sb-metric--quota`（紫边框 + 44% 淡紫渐变），标题和数值可用 `--sb-quota-text`，底部固定标注「不计入限流指标 / 独立统计」；普通 KPI 不使用紫色 |
| 2 | `ConcurrencyGauge` | `.sb-gauge`、`__top`、`__model`、`__stats`、`__track`、`__active`（蓝占用条）、`__avail-marker`（2px 可用上限竖线，`z-index: 2`）、`__degraded`（右侧 `--sb-hatch-warning` 斜纹 + `--sb-warning` 左虚线）、`__legend`、`__groups`（`minmax(180px,1fr)` 自适应网格）、`__group-item`、`__group-row` | `GET /admin/api/dashboard/live`（模型 `totalConcurrency`、当前运行 `active`、各组 `capacityPercent` 与运行数）+ 后端降容快照（Prometheus Gauge `shoebill_model_available_concurrency` / `shoebill_group_available_concurrency` 或 `/live` 返回的 `factor` / 可用并发） | Props：`modelCode`、`totalConcurrency`、`active`、`factor`（范围 `[0.5, 1.0]`）、`groups: Array<{ groupId: number; name: string; percent: number; running: number; colorVar?: string }>`。公式严格按第 5 章：`effModelConc = max(1, floor(total * factor))`，组实时可用 `max(1, ceil(effModelConc * pct / 100))`。降容斜纹宽度 `max(0, 100 - (effModelConc / configured) * 100)%`，占用条宽 `min(100, (active / configured) * 100)%`（如 `active` 因降容前在途超过当前可用，允许占用条宽于可用标记线，直观展示超配在途消化中）。Badge 三态：`factor >= 1` 绿「正常 100%」、`factor <= 0.5` 红「降容触底 50%」、中间琥珀「降容中 X%」并显示 `factor=0.xx`（`toFixed(2)`）。**降容只影响并发，不按 factor 缩放 RPM/TPM** |
| 3 | `CapacityAllocationBar` & `CapacityAllocationEditor` | `.sb-alloc`（`.is-overflow` 使堆叠条边框变红）、`__summary`、`__legend`、`__legend-item`、`.sb-swatch`、`__list`、`__row`（4 列网格）、`__group`、`__derived`；配合 `primitives.css` 的 `.sb-stacked-bar`（底色 `--sb-hatch-unalloc`）/ `.sb-stacked-bar__seg`、`.sb-slider`、`.sb-input-group` | 读：`/admin/api/groups`、`/admin/api/models`（`total_concurrency`、`total_rpm`、`total_tpm`）；写：`PUT /admin/api/groups/:id/models`（保存组模型挂载）或后端支持的组模型单条接口 | Props：`model: { id, modelCode, totalConcurrency, totalRpm: number \| null, totalTpm: number \| null }`、`allocations: Array<{ groupId, groupName, percent, userConcurrencyLimit, userQueueLimit }>`、`onChange`、`onSave`、`saving`。色段循环 `--sb-series-1..6`，`pct` 输入四舍五入并夹紧 `[0, 100]`。`pct === 0` 表示**未挂载**，派生区显示「未挂载 (403) / — / —」，不显示 `max(1,...)` 算出的 1；持久化时未挂载应从挂载列表移除（DB `group_models.capacity_percent` 定义为 `1 ~ 100`），而非写入有效 0% 配额行。`Σ pct` 三态：`>100` `.is-overflow` + danger Alert + 「超出 N%」+ 禁用保存；`=100` 绿「已满额分配」；`<100` 中性「校验通过」+ 未分配斜纹「未分配 N%」。前端预校验只是体验优化，最终以服务端 `SELECT ... FOR UPDATE` 事务校验为准 |
| 4 | `DispositionBadge` / `ReasonTag` / `HttpCode` | `.sb-disposition`（`--direct`、`--queued`、`--rejected`、`--quota`、`--cancelled`、`--timeout`）+ `.sb-dot`；`.sb-reason` + `.sb-reason__prefix`（`11px` 小标签，`10px` 前缀）；`.sb-http`（`--2xx`、`--403-quota`、`--4xx`、`--5xx`、`--504`、**`--503`**：红软底 + 实色红边 `var(--sb-danger)` + 字重 700） | `GET /admin/api/records` 的 `usage_records` 行字段：`disposition`、`reject_reason`、`trigger_condition`、`queue_wait_ms`、`is_success`（以及详情中的 `instance_id`、`upstream_stopped` 等） | `usage_records` **没有 `http_status` 列**，HTTP 码必须由 `disposition + reject_reason` 经第 4 章语义表推导。`rejected` 且 `rejectReason === 'insufficient_quota'` 拆出 `.sb-disposition--quota`（文案仍为「拒绝」或「额度不足拒绝」，筛选项归 PRD「拒绝」大类）+ `.sb-http--403-quota`；`model_forbidden` 403 用红 `.sb-http--4xx`；`exec_timeout` 用 `--timeout` + `.sb-http--504` + 前缀「超」；`redis_unavailable` 用 `.sb-http--503` 并紧邻「Fail-Closed · Redis 不可用」文字；`caller_cancelled` 用中性 `--cancelled` + 无修饰 `.sb-http` 显示 `—`（排队中取消无 HTTP 响应）。若流已开始（HTTP 头已是 200）后发生上游 429 或执行超时，列表展示逻辑状态码并加提示「SSE 流内错误事件」，详见第 4 章 |
| 5 | `QuotaMeter` | `.sb-quota-meter`、`__head`（用户/组 + 周期 Badge）、`__numbers`（已花费 USD / 上限与百分比）、`__foot`（共用美元池说明 / 超支提示 + 重置时间），中间嵌 `.sb-progress` / `.sb-progress__fill--quota` | 用户配置与用量：`/admin/api/users` 的 `quotaLimit`（`DECIMAL(24,6)` USD，基准 `$1.00`）、`quotaPeriod`（`'5h' \| '1w' \| '1m'`）、`quotaUsed`、`quotaWindowStartTime`、`nextResetTime`；实时计数真源在 Redis Hash `shoebill:user_quota:{userId}`（字段 `window_start_ms`、`quota_limit_micro`、`period_ms`、`quota_used_micro`，micro-USD 整数永不过期），由后端用户查询接口返回 | Props：`used: number`、`limit: number \| null`、`nextResetTime?: string`。窗口固定自设置/重置时刻起算，周期毫秒：`5h = 5*3600_000`、`1w = 7*86400_000`、`1m = 30*86400_000`。全模型共享一个美元花费池；请求前只预检剩余额度 `> $0`（允许最后一笔轻微超支），不足返 `403`（6 位数字错误码 `"100005"`，无 `type` 字段）且响应额外带 `remaining_quota_usd` 与 `reset_time`；结束后按模型供应商三档单价（入 / 缓 / 出 USD/1M）扣减实际花费，零输出取消/超时/失败扣 `$0.000000`。`limit === null` 显示「不限额度」（仍记录实际花费）；三态：`remaining <= 0` 显示「已用尽 · 403」（超支时显示 `超支 +$x.xxxx`）、`remaining > 0 && pct >= 85` 显示接近上限预警、其余显示常规额度紫 |
| 6 | `QueueDepthCell` | `.sb-queue-cell`、`__row`（`34px 1fr auto` 网格，两行标签「并发」「排队」）、`__label`，行内嵌细进度条（`.sb-progress--sm`）与等宽比值文本 | `GET /admin/api/dashboard/live`（聚合 Redis 并发 ZSET 与多实例 `shoebill:inst_queue:{instanceId}` 快照）；组模型配置提供 `user_concurrency_limit`、`user_queue_limit` | Props：`userId`、`concurrencyUsed`、`concurrencyLimit`、`queuedCount`、`queueLimit`。并发行显示 `当前并发 / user_concurrency_limit`（到顶可标琥珀/红），排队行显示 `queuedCount / user_queue_limit`（默认如 100）。规则提示：仅因 `user_concurrency_limit` 排队者**不算公共容量排队者**，不阻塞同组有余量用户直连；当本实例非用户上限排队者存在（或队头处于 `readyHeads` 预留态）时触发 `instance_public_queued` 禁止插队；本实例单用户排队数达到 `user_queue_limit` 直接 `429 queue_full` 不发 MQ |
| 7 | `GrafanaPanelFrame` | `.sb-grafana` + 三态类 `is-loaded` / `is-loading` / `is-error`（三选一）；`__head`、`__title`、`__meta`、`__body`、`__state`、`__state--loaded` / `__state--loading` / `__state--error`、`__iframe`（CSS 默认高 `240px`、无边框） | `gateway_settings.grafana_embed_url`（通过 `GET /admin/api/settings` 读取、系统设置页 `PUT /admin/api/settings` 保存）+ 当前 React 主题 `theme` | Props：`title`、`url?: string`（来自配置）、`theme: 'light' \| 'dark'`、`status?: 'loading' \| 'loaded' \| 'error'`（受控演示或内部状态）、`minHeight?: number`（详情大盘可放大如 320~480px，比 CSS 默认 240px 更实用）、`onRetry?: () => void`、`refreshInterval?: string`（默认 `'5s'`）。iframe `src` 必须强制带 `orgId=1`（若原配置有则替换/保留）、`kiosk`、`refresh=5s`、`theme=<当前主题>`。跨域限制下不能用 JS 读取 iframe 内部 DOM 判活，只基于 `onLoad`、超时定时器与手动重试更新三态；错误态展示内网匿名访问排查说明、重试按钮与「新窗口打开 Grafana」降级链接（协议详见 6.2） |
| 8 | `MaskedKeyCell` | `.sb-key-cell`（停用/删除加 `.is-disabled`，code 显示删除线并置灰）、`.sb-key-cell__code`（等宽 `tabular-nums`、subtle 底边框）；旁配复制/操作按钮与 `.sb-badge` | `api_keys` 表经 `/admin/api/users` 或 Key 列表接口返回：`id`、`key_prefix`（`VARCHAR(16)`，如 `sb-9f2a...`）、`status`（`'active' \| 'disabled' \| 'deleted'`）、`user_id`、所属用户组与组挂载模型数 | Props：`keyPrefix: string`、`status: 'active' \| 'disabled' \| 'deleted'`、`groupName?: string`、`modelCount?: number`、`onAction?: () => void`。Key **不配置模型白名单**，旁侧徽标展示「所属用户组 · N 模型」说明权限继承自组；列表只展示 `key_prefix` 脱敏标识（如 `sb-9f2a••••`），后端不可返回完整历史明文（DB 只存 SHA-256 `key_hash`）。复制按钮复制 `key_prefix` 供客服检索而非冒充密钥。停用后新请求立即 `401 invalid_key`（`error.code = invalid_api_key`），历史 `usage_records` 与额度数据不变 |
| 9 | `CancelCapBadge`（`supports_cancel`） | `.sb-cancel-cap`（22px 高胶囊，`11px` 字）；`--yes`（success 绿软底）、`--no`（warning 琥珀软底） | `providers.supports_cancel`（`TINYINT(1)`，默认 `1`，CRUD `/admin/api/providers` 返回） | Props：`supportsCancel: boolean`（后端把 `0/1` 转成 boolean，或前端显式 `Boolean(row.supports_cancel)`）、`showHint?: boolean`。文案不能只写抽象「是/否」，推荐 `true` → 「支持取消」（可配副提示「断连即释放并发」），`false` → 「后台续读」（副提示「最长再等 10 分钟硬上限」）。技术语义：`true` 时断连或 504 先 `abort()` 上游并立即释放并发（`upstream_stopped = true`）；`false` 时向调用方先返结果，后台 detach 继续读完丢弃内容、只统计 token、继续心跳续租并修正 TPM/扣额度，上游读完或再加 10 分钟硬上限到达才释放并发（`upstream_stopped = false` 或强制断开时 `true`） |
| 10 | `ProviderKeyPool` & `InstanceTag` | `ProviderKeyPool`：`.sb-key-pool`（flex wrap）、`.sb-key-chip`（等宽 11px，`22px` 高；`.is-disabled` 删除线 + 虚线边框 + muted 色）；`InstanceTag`：`.sb-instance-tag`（高 20px、`10px` 等宽字、`--sb-bg-subtle` 底） | `ProviderKeyPool`：`provider_keys`（`id`、`name`、`status: 'active' \| 'disabled'`、`api_key` 掩码位）经供应商接口返回；`InstanceTag`：`usage_records.instance_id`、环境变量 `INSTANCE_ID`（默认 `gw-${hostname}-${pid}`）、Redis 存活实例快照键 `shoebill:inst_queue:{instanceId}` | `ProviderKeyPool` Props：`keys: Array<{ id: number; name: string; maskedKey?: string; status: 'active' \| 'disabled' }>`、`onToggleKey?: (id: number, nextActive: boolean) => void`。注意 DB 中上游 `provider_keys.api_key` 是 `VARCHAR(512)` **明文存储**（不同于网关 Key 哈希存储），列表接口与 UI 一律只渲染密钥名称 + 首尾掩码或尾号，绝不展示完整上游 Key，也不在 hover title 泄露全文。`active` 芯片参与 Round-Robin，`disabled` 芯片用 `.is-disabled` 且不计入轮询池。`InstanceTag` Props：`instanceId: string`（如 `gw-node01-1234`），单行不换行、过长可截断并用 Tooltip 展示完整 ID |

领域图表配色一致性：`CapacityAllocationBar` 的组色、大盘 SVG 折线或环图与 Grafana 面板序列色建议按相同用户组排序共用 `--sb-series-1..6`，但若 Grafana 大盘 JSON（`docs/grafana-shoebill-dashboard.json`）内部字段色另有配置，以趋势可读性优先，跨图对比靠组名图例而非强行同色。

### 3.4 `cn()`、CVA `Badge` 与 `HttpCode` 代码示例

#### 3.4.1 `cn()` 工具函数（`web/src/lib/utils.ts`）

```ts
import { clsx, type ClassValue } from "clsx";
import { twMerge } from "tailwind-merge";

export function cn(...inputs: ClassValue[]): string {
  return twMerge(clsx(inputs));
}
```

说明：`twMerge` 能合并冲突的 Tailwind 工具类（如后写的 `rounded-xs` 覆盖基类的 `rounded-pill`），但**不会**理解自定义语义修饰符 `.sb-badge--quota` 或 `.is-active`，所以这类状态修饰用三元表达式显式拼接，不要指望 `twMerge` 去重。

#### 3.4.2 CVA `Badge` 示例（`web/src/components/ui/badge.tsx`，纯 Tailwind 方案 A）

```tsx
import * as React from "react";
import { cva, type VariantProps } from "class-variance-authority";
import { cn } from "../../lib/utils";

const badgeVariants = cva(
  // 对应 .sb-badge 基类：22px 高、胶囊圆角、soft 底 + 边框 + 深字
  "inline-flex h-[22px] items-center gap-[5px] whitespace-nowrap rounded-pill border px-2 text-xs font-medium leading-none transition-colors",
  {
    variants: {
      variant: {
        default: "border-border bg-subtle text-ink-secondary",          // 无修饰 .sb-badge
        success: "border-success-border bg-success-soft text-success-text",
        queued: "border-queued-border bg-queued-soft text-queued-text",
        warning: "border-warning-border bg-warning-soft text-warning-text",
        danger: "border-danger-border bg-danger-soft text-danger-text",
        quota: "border-quota-border bg-quota-soft text-quota-text",       // .sb-badge--quota
        neutral: "border-neutral-border bg-neutral-soft text-neutral-text",
        accent: "border-accent-border bg-accent-soft text-accent",
        outline: "border-border bg-transparent text-ink-secondary",
      },
      size: {
        default: "h-[22px] px-2 text-xs",
        sm: "h-[19px] px-1.5 text-2xs",                                  // .sb-badge--sm
      },
      mono: {
        true: "sb-tabular-mono rounded-xs",                              // .sb-badge--mono（rounded-xs 由 cn 后置合并覆盖胶囊圆角）
        false: "",
      },
    },
    defaultVariants: {
      variant: "default",
      size: "default",
      mono: false,
    },
  },
);

export interface BadgeProps
  extends React.HTMLAttributes<HTMLSpanElement>,
    VariantProps<typeof badgeVariants> {}

export function Badge({ className, variant, size, mono, ...props }: BadgeProps) {
  return (
    <span
      className={cn(badgeVariants({ variant, size, mono }), className)}
      {...props}
    />
  );
}

export { badgeVariants };
```

如需在 Badge 内放状态点，可让调用方传 `<Badge variant="quota" mono><span className="h-[7px] w-[7px] rounded-full bg-quota" aria-hidden="true" />insufficient_quota</Badge>`，圆点与文字使用同色族，双编码清晰。

#### 3.4.3 `HttpCode` 领域映射示例（`web/src/components/domain/http-code.tsx`）

依赖第 4 章定义的 `REJECT_REASON_META`（含 `httpStatus`、`httpClassKind` 与中文原因），纯 Tailwind 映射与 `domain.css` 中 `.sb-http--*` 一一对应：

```tsx
import * as React from "react";
import { cn } from "../../lib/utils";
import {
  REJECT_REASON_META,
  type Disposition,
  type RejectReason,
} from "../../lib/shoebill-semantics";

export interface HttpCodeProps extends React.HTMLAttributes<HTMLSpanElement> {
  disposition: Disposition;
  rejectReason?: RejectReason | null;
  /** 流已开始输出后发生上游 429 / 504 时，提示调用方实际收到 HTTP 200 头 + SSE error */
  sseStreamInterrupted?: boolean;
}

type Tone = "2xx" | "4xx" | "5xx" | "403-quota" | "504" | "503" | "neutral";

const TONE_CLASS: Record<Tone, string> = {
  "2xx": "border-success-border bg-success-soft text-success-text",          // .sb-http--2xx
  "4xx": "border-danger-border bg-danger-soft text-danger-text",             // .sb-http--4xx
  "5xx": "border-danger-border bg-danger-soft text-danger-text",             // .sb-http--5xx
  "403-quota": "border-quota-border bg-quota-soft text-quota-text",          // .sb-http--403-quota
  "504": "border-warning-border bg-warning-soft text-warning-text",          // .sb-http--504
  "503": "border-danger bg-danger-soft text-danger-text font-bold",          // .sb-http--503
  neutral: "border-border bg-subtle text-ink-secondary",                     // 基础 .sb-http（无修饰）
};

function resolveHttpView(props: Pick<HttpCodeProps, "disposition" | "rejectReason">) {
  const { disposition, rejectReason } = props;
  if (disposition === "caller_cancelled") {
    return { text: "—", tone: "neutral" as Tone, detail: "调用方取消（无 HTTP 响应码）" };
  }
  if (disposition === "exec_timeout") {
    return { text: "504", tone: "504" as Tone, detail: "执行超时 execution_timeout（max_exec_seconds）" };
  }
  if (rejectReason) {
    const meta = REJECT_REASON_META[rejectReason];
    return {
      text: String(meta.httpStatus),
      tone: meta.httpClassKind, // "4xx" | "5xx" | "403-quota" | "503" 均为 Tone 的合法键
      detail: `${meta.label} · error.code=${meta.errorCode}`,
    };
  }
  if (disposition === "direct_allow" || disposition === "queued_allow") {
    return { text: "200", tone: "2xx" as Tone, detail: "放行且上游正常响应" };
  }
  return { text: "—", tone: "neutral" as Tone, detail: "未提供 HTTP 状态" };
}

export function HttpCode({ disposition, rejectReason, sseStreamInterrupted, className, ...rest }: HttpCodeProps) {
  const view = resolveHttpView({ disposition, rejectReason });
  const streamHint = sseStreamInterrupted ? "（流式已输出 HTTP 200 头，改发 SSE error 事件）" : "";
  return (
    <span
      title={`${view.detail}${streamHint}`}
      className={cn(
        "inline-flex h-5 min-w-[34px] items-center justify-center rounded-xs border px-[5px] sb-tabular-mono text-2xs font-semibold",
        TONE_CLASS[view.tone],
        className,
      )}
      {...rest}
    >
      {view.text}
    </span>
  );
}
```

注意：`direct_allow` / `queued_allow` 只有在未被 SSE 中断或取消时才显示 `200`；若 `disposition = caller_cancelled` 但上游已经输出部分内容后客户端断开，调用方仍已收到 `200` 头，详情 Drawer 应以「已输出流后取消」说明补充，而不能把 `usage_records` 简单当成「客户端从未收到响应」。列表无额外流状态字段时可显示 `—` 并在详情解释。

---

## 4. TypeScript 精确语义字典（`web/src/lib/shoebill-semantics.ts`）

本章完整对齐 `docs/MVP-TechDesign-v0.1.md` 第 1.3、5.1、6.1 节与 `docs/MVP-PRD-v0.7.md` 第 2、3A、5、6、6A 节。所有枚举值必须与后端 `src/shoebill/ratelimiter/types.ts`、OpenAI 错误 JSON 的 `error.code` 及 `usage_records` 列值一致。

### 4.1 5 个 `Disposition` 枚举与 UI 渲染拆分

后端精确联合类型（5 个值，不多不少）：

```ts
export type Disposition =
  | "direct_allow"
  | "queued_allow"
  | "rejected"
  | "caller_cancelled"
  | "exec_timeout";
```

| `Disposition` 值 | 中文标签 | UI Badge 修饰符（`ui/domain.css`） | 色板与圆点 | 是否计触发限流 | 成功率 `outcome_class` 规则 |
|---|---|---|---|---|---|
| `direct_allow` | 直接放行 | `.sb-disposition--direct` | `success` 绿 + `.sb-dot--success` | 否（未触发限制；若曾被限流判定但实际直连成功则为否——注意 `AcquireResult` 中放行成功的触发原因仅在有排队/拒绝语义时记录） | 上游正常完成（`is_success=1`）→ `upstream_ok`，进分子和分母；若流中异常未正常完成则按失败记（见下方备注） |
| `queued_allow` | 排队后放行 | `.sb-disposition--queued` | `queued` 蓝 + `.sb-dot--queued` | **是**（属于因模型层限制被排队后最终放行，计入「排队后放行」拆分项） | 上游正常完成 → `upstream_ok`（进分子与分母）；并计入触发限流的「排队后放行」项与排队时长指标 |
| `rejected` | 拒绝 | 通用 `.sb-disposition--rejected`；**仅 `rejectReason === 'insufficient_quota'` 时 UI 改用 `.sb-disposition--quota`** | 通用 `danger` 红；额度子态 `quota` 紫 + `.sb-dot--quota` | 取决于 `rejectReason`（见 4.2 表）：额度/权限/401/404 否，网关 429 类是 | 取决于 `rejectReason`：`insufficient_quota`、`model_forbidden` → `excluded`；其余拒绝原因 → `failed` |
| `caller_cancelled` | 调用方取消 | `.sb-disposition--cancelled` | `neutral` 灰 + `.sb-dot--neutral` | **否**（排队中取消不计限流计数、不扣额度；执行中取消也不计入触发限流，单独统计） | **`excluded`**（从成功率分母剔除）；分母为 0 时 UI 显示 `—` |
| `exec_timeout` | 执行超时 | `.sb-disposition--timeout` | `warning` 琥珀 + `.sb-dot--warning` | **否**（属于执行阶段超时，非排队/阈值限流；HTTP 为 `504`） | **`failed`**（留在分母、不进分子），计入执行超时次数统计 |

UI 拆分子态规则（关键）：落库与接口筛选只有 PRD 的 5 个 `Disposition` 值，`insufficient_quota` 的 `disposition` 仍是字符串 `'rejected'`。前端在 `DispositionBadge` 中执行：

```ts
const visualVariant =
  disposition === "rejected" && rejectReason === "insufficient_quota"
    ? "quota"
    : disposition;
// visualVariant === "quota" → 使用 --quota 修饰与 --sb-quota 色板，但文本标签仍为「拒绝」（可附原因标签「额度不足」）
```

筛选下拉传给 `/admin/api/records` 的 `disposition` 参数永远是 5 个原枚举之一，不要发明 `'quota'` 作为第 6 个 `Disposition` 传给后端。

### 4.2 11 个 `RejectReason` 全表（含 `error.code`、HTTP、`outcomeClass` 与触发限流口径）

#### 4.2.1 先澄清两个容易混淆的计数口径

PRD 中存在两处表述，Day-2 必须同时尊重并分开显示，不能混成一个数字：

1. **严格词典「触发限流」**（PRD 第 2 节）：「请求因为**模型层或服务层的限制**被排队或拒绝。额度不足不算。」按此口径，上游厂商返回的 429（`upstream_rate_limit`）和上游 5xx/网络错误（`upstream_error`）**不是网关自身阈值触发的限流**；PRD 验收第 5 条也要求「大盘把上游限流和网关限流分开统计」。
2. **PRD 6.7 大盘「触发限流数量拆分」展示清单**：并列列出 6 个触发条件、服务层限流、单次请求超容量上限、排队已满、**上游限流、上游错误**，以及**排队后放行**和**排队超时拒绝**。因此前端大盘卡片/趋势拆分时，可以把它们放在同一个「限流与容量触发分布」图组里，但必须用分组标题或图例明确区分「网关限流（服务层 + 模型层）」与「上游侧事件（上游 429 / 上游错误）」，并单独展示「额度不足 403（不计入触发限流）」。

下表「是否计触发限流」列同时给出严格口径结论与大盘拆分归属。

| `RejectReason` 枚举值 | 中文文案 / ReasonTag 前缀 | HTTP 状态 | OpenAI 错误 JSON `error.code`（TechDesign 5.1） | `outcomeClass` | 是否计触发限流（严格口径 + 6.7 拆分） | HttpCode 样式 / 特殊说明 |
|---|---|---|---|---|---|---|
| `invalid_key` | Key 无效或停用 · 前缀「鉴」 | `401` | **`invalid_api_key`**（注意：`error.code` 不是 `invalid_key`！） | `excluded` | **否**（鉴权前置失败，不进模型限流也不进队列） | `.sb-http--4xx` 红；`api_key_id` / `user_id` 在 `usage_records` 可为 `NULL` |
| `service_rate_limit` | 服务层限流（单机 QPS） · 前缀「拒」 | `429` | `service_rate_limit` | `failed` | **是**（严格口径：服务层限流；大盘单列「服务层限流」，同时计入 `shoebill_service_qps_rejected_total`） | `.sb-http--4xx` 红；**绝不进入队列**，按路由顺序在 Key 校验 401 之后判定 |
| `model_not_found` | 模型不存在或已停用 · 前缀「拒」 | `404` | `model_not_found` | `excluded` | **否**（模型寻址错误） | `.sb-http--4xx` 红 |
| `model_forbidden` | 用户组未挂载该模型 / 占比 0 · 前缀「拒」 | `403` | `model_forbidden` | `excluded` | **否**（权限准入拒绝） | **红色 `.sb-http--4xx`**（严禁用紫色 `--403-quota`）；与 `insufficient_quota` 严格区分 `error.code`（验收第 4 条） |
| `insufficient_quota` | 美元花费额度不足 · 前缀「拒」 | `403` | **`"100005"`**（无 `type` 字段） | `excluded` | **否（硬排除）**：不进队列、不计触发限流，大盘独立紫色指标展示 | **紫色 `.sb-http--403-quota`** + DispositionBadge `--quota`；`error` 对象额外附带 `remaining_quota_usd` 与 `reset_time` |
| `single_request_over_tpm` | 单次请求超组整分钟 TPM · 前缀「拒」 | `429` | `single_request_over_tpm` | `failed` | **是**（模型层 TPM 容量硬上限直接拒；列入 6.7「单次请求超容量上限」拆分） | `.sb-http--4xx` 红；仅在启用 TPM 限流且 `estTokens > groupTpm` 时触发，**永不入队**（防止永远攒不够卡死队列） |
| `queue_full` | 排队已满（超单用户排队上限） · 前缀「拒」 | `429` | `queue_full` | `failed` | **是**（列入 6.7「排队已满」拆分） | `.sb-http--4xx` 红；本实例该用户排队数达 `user_queue_limit`（默认如 100）时直接拒、不发 MQ |
| `queue_timeout` | 排队超时（超最长等待时间） · 前缀「拒」 | `429` | `queue_timeout` | `failed` | **是**（列入 6.7「排队超时拒绝」拆分；排队阶段因容量限制超时） | `.sb-http--4xx` 红；**返回 429 而不是 504**，记录 `trigger_condition` 可帮助追溯入队原因 |
| `upstream_rate_limit` | 上游限流（上游返回 429） · 前缀「拒」 | `429`（流已输出则为 200 头 + SSE error） | `upstream_rate_limit` | `failed` | **严格网关限流口径：否**（上游厂商限流，非本网关阈值）；**6.7 大盘拆分：是，单列「上游限流」项**并与网关限流分开统计 | `.sb-http--4xx` 红；**不自动重试**；触发 `record_upstream_429.lua`（×0.8 系数、最低 0.5、2s 冷却）与各组按百分比联动降容；独立计数器 `shoebill_upstream_429_total` |
| `upstream_error` | 上游错误（5xx 或首包前网络失败） · 前缀「拒」 | `502` | `upstream_error` | `failed` | **严格网关限流口径：否**（上游故障非限流阈值）；**6.7 大盘拆分：按上游侧并列项「上游错误」单列展示**，不与网关 429 合并 | `.sb-http--5xx` 红；**不自动重试**；留在成功率分母内 |
| `redis_unavailable` | Redis 不可用（Fail-Closed） · 前缀「拒」 | `503` | `redis_unavailable` | `failed`（TechDesign 6.1「其余全部归为 failed」） | **否**（基础设施故障保护，不是限流配额触发） | **`.sb-http--503`**（实色 danger 边框 + 700 字重）+ 加粗「Fail-Closed」文字；任何 Redis 连接异常、Lua 超时（单次阈值 `1000ms`）或集群错误立即 503，**严禁降级放行打穿上游配额** |

**非 `RejectReason` 但参与状态映射的两个值**（表格对照，防止误塞进 11 个枚举）：

- 执行超时：HTTP `504`，`error.code = "execution_timeout"`，`reject_reason` 为 `NULL`（`disposition = 'exec_timeout'`），`outcomeClass = 'failed'`。流已开始输出时同样改发 SSE `data: {"error": ...}\n\n` 并以 `[DONE]` 收尾（TechDesign 5.1 与 7.2 坑点 5）。
- 调用方取消：`disposition = 'caller_cancelled'`，`reject_reason` 为 `NULL`，无对外错误码（客户端主动断开），`outcomeClass = 'excluded'`。

#### 4.2.2 `AcquireResult` 与完整领域枚举的边界（TechDesign 1.3 核对）

`ShoebillRateLimiter.acquire()` 返回的 `AcquireResult` 类型比网关全流程枚举窄，写 `web/` 类型时不能把限流器返回值直接当成全流程接口返回：

```ts
// 摘自 TechDesign 1.3 的精确子集：
export interface AcquireResult {
  allowed: boolean;
  disposition: "direct_allow" | "queued_allow" | "rejected" | "caller_cancelled"; // 不含 exec_timeout
  rejectReason?: Extract<
    RejectReason,
    "single_request_over_tpm" | "queue_full" | "queue_timeout" | "redis_unavailable"
  >;
  triggerCondition?: TriggerCondition;
  queueWaitMs: number;
  lease?: {
    requestId: string;
    userId: number;
    groupId: number;
    modelId: number;
    estTokens: number;
  };
}
```

即：`invalid_key`（401）、`service_rate_limit`（429，网关 `@fastify/rate-limit` 层）、`model_not_found`（404）、`model_forbidden`（403）、`insufficient_quota`（403）都发生在调用 `acquire` 之前的 gateway 鉴权/准入阶段；`upstream_rate_limit`（429）、`upstream_error`（502）、`exec_timeout`（504）发生在 acquire 成功放行之后的 proxy 上游阶段。前端只需知道全流程 `usage_records` 与指标标签可能包含全部 5 + 11 + 6 个值。

### 4.3 6 个 `TriggerCondition` 枚举全表

精确类型：

```ts
export type TriggerCondition =
  | "user_already_queued"
  | "user_concurrency_limit"
  | "instance_public_queued"
  | "group_concurrency_full"
  | "group_rpm_full"
  | "group_tpm_full";
```

`TriggerCondition` 表示「导致请求进入排队路径的条件」，在 `usage_records.trigger_condition` 中保存（`VARCHAR(48)`，可空）。统一展示写法：`<span class="sb-reason"><span class="sb-reason__prefix">触</span>{中文条件名}</span>`（`sb-reason` 为中性灰底方角 21px 标签）。若入队后最终成功，处置为 `queued_allow`；若入队后超时或取消，处置分别变为 `rejected`（`queue_timeout`）或 `caller_cancelled`，此时原始触发条件仍保留在 `trigger_condition` 字段供追溯（列表 UI 应在超时/取消行同时展示拒绝原因与入队触发条件，而非只显示其一）。

| # / PRD 3A 顺序 | `TriggerCondition` 枚举值 | 中文条件文案 | 命中后的排队与调度行为 | 限流计数与 Redis 依据 |
|---|---|---|---|---|
| 1（步骤 7 分支） | `user_already_queued` | 自己已有排队请求 | 排到该用户自己的队尾（LiteTopic `q:{instanceId}:{groupId}:{modelId}:{userId}` 粒度），同用户不插自己的队 | 入队前检查本实例 `userLocalQueueCount` 是否达 `user_queue_limit`，超了直接 `429 queue_full`（`rejectReason = queue_full`），否则发 RocketMQ LiteTopic 消息 |
| 2（步骤 8） | `user_concurrency_limit` | 单用户并发到上限 | 进入该用户自己的队列，**不直接拒绝**（除非超排队上限） | Redis 键 `shoebill:conc:u:{u}:g:{g}:m:{m}`（ZSET）的 `ZCARD >= user_conc_limit`。**关键例外**：仅因此条件排队的用户不算「公共容量排队者」，不阻塞组内有余量的其他用户直连（验收第 8 条） |
| 3（步骤 9） | `instance_public_queued` | 本实例已有公共容量排队 | 本实例该 `(groupId, modelId)` 已有非用户并发上限导致的排队者（含 `readyHeads` 队头预留等待），新请求禁止跳过队列直连 `acquire.lua`，必须入队 | 单实例本地状态判定（防多实例队列无序抢占），保护正在等 TPM 回填的队头不被后来小请求抢走零头容量 |
| 4（步骤 10） | `group_concurrency_full` | 组并发满 | 组实时可用并发（含 429 降容 `eff_group_conc`）已满时入队；请求跑完才释放并发（不随时间自动恢复） | `shoebill:conc:g:{g}:m:{m}` ZSET `ZCARD >= eff_group_conc`；租约 TTL `90000ms`，每 `30s` 心跳续租 |
| 5（步骤 11） | `group_rpm_full` | 组 RPM 满 | 未设不限（`group_rpm > 0`）时校验；GCRA 平滑放行、不允许突发 | Redis STRING `shoebill:rpm:g:{g}:m:{m}` 存 `tat_us`（微秒）；`interval_us = ceil(60000000 / group_rpm)`，`tat_us > now_us` 时返回等待 `ceil((tat_us - now_us)/1000)` ms，TTL `120s` |
| 6（步骤 12） | `group_tpm_full` | 组 TPM 满 | 未设不限（`group_tpm > 0`）时按 `estTokens`（输入估算 + 输出估算）校验连续令牌桶；不足则等回填 | Redis HASH `shoebill:tpm:g:{g}:m:{m}` 字段 `tokens`、`last_refill_ms`；按 `group_tpm / 60000` 每毫秒回填，`wait_ms = ceil((est_tokens - tokens) * 60000 / group_tpm)`。若单次预估就超过整分钟 TPM，提前在步骤 6 返回 `single_request_over_tpm` |

出队公平性补充（影响大盘「排队时长 / 触发条件」解释）：
- 泵 `pump()` 单分片串行、任意时刻最多 1 个 Lua 在途；`dequeue_acquire.lua` 遍历候选用户时先剔除已达单用户并发上限者，按 **「当前运行并发 `c_i` 最小 → 并列取 `enqueued_at_i` 最小（排队最久）」** 选出唯一第一顺位用户。
- 只对选中第一顺位的 `est_tokens` 校验组并发/RPM/TPM；任一不满足立即中止本轮出队，按 `retry_after_ms` 精准定时器重试，**绝不尝试第二顺位小请求**（原地队头预留）。
- 跨实例唤醒：释放并发/退回 TPM 后按 **20ms 节流合并**向 `SHOEBILL_EVENTS` 的 `liteTopic = "release:{groupId}:{modelId}"` 发空事件，配合精准 `retry_after_ms` 与 200ms 兜底定时器驱动下一轮 `pump()`。

### 4.4 可直接落盘的 `shoebill-semantics.ts` 核心代码

```ts
// web/src/lib/shoebill-semantics.ts

export type Disposition =
  | "direct_allow"
  | "queued_allow"
  | "rejected"
  | "caller_cancelled"
  | "exec_timeout";

export type RejectReason =
  | "invalid_key"
  | "service_rate_limit"
  | "model_not_found"
  | "model_forbidden"
  | "insufficient_quota"
  | "single_request_over_tpm"
  | "queue_full"
  | "queue_timeout"
  | "upstream_rate_limit"
  | "upstream_error"
  | "redis_unavailable";

export type TriggerCondition =
  | "user_already_queued"
  | "user_concurrency_limit"
  | "instance_public_queued"
  | "group_concurrency_full"
  | "group_rpm_full"
  | "group_tpm_full";

export type OutcomeClass = "upstream_ok" | "excluded" | "failed";

export const DISPOSITIONS: readonly Disposition[] = [
  "direct_allow",
  "queued_allow",
  "rejected",
  "caller_cancelled",
  "exec_timeout",
];

export const REJECT_REASONS: readonly RejectReason[] = [
  "invalid_key",
  "service_rate_limit",
  "model_not_found",
  "model_forbidden",
  "insufficient_quota",
  "single_request_over_tpm",
  "queue_full",
  "queue_timeout",
  "upstream_rate_limit",
  "upstream_error",
  "redis_unavailable",
];

export const TRIGGER_CONDITIONS: readonly TriggerCondition[] = [
  "user_already_queued",
  "user_concurrency_limit",
  "instance_public_queued",
  "group_concurrency_full",
  "group_rpm_full",
  "group_tpm_full",
];

export const DISPOSITION_LABEL: Record<Disposition, string> = {
  direct_allow: "直接放行",
  queued_allow: "排队后放行",
  rejected: "拒绝",
  caller_cancelled: "调用方取消",
  exec_timeout: "执行超时",
};

export interface RejectReasonMeta {
  label: string;
  prefix: "鉴" | "拒";
  errorCode: string; // OpenAI error.code（invalid_key 对应 invalid_api_key）
  httpStatus: 401 | 403 | 404 | 429 | 502 | 503;
  httpClassKind: "4xx" | "5xx" | "403-quota" | "503";
  outcomeClass: Exclude<OutcomeClass, "upstream_ok">;
  /** PRD 第 2 节严格口径：是否属于模型层或服务层阈值限制导致的拒绝 */
  isGatewayRateLimit: boolean;
  /** PRD 6.7 大盘「触发限流数量拆分」并列展示项（上游项需与网关限流分组标注） */
  inRateLimitBreakdown: boolean;
  /** 首次准入/入队尝试时未经排队直接拒绝（不进入等待队列） */
  rejectedWithoutQueue: boolean;
}

export const REJECT_REASON_META: Record<RejectReason, RejectReasonMeta> = {
  invalid_key: {
    label: "Key 无效或停用", prefix: "鉴", errorCode: "invalid_api_key",
    httpStatus: 401, httpClassKind: "4xx", outcomeClass: "excluded",
    isGatewayRateLimit: false, inRateLimitBreakdown: false, rejectedWithoutQueue: true,
  },
  service_rate_limit: {
    label: "服务层限流", prefix: "拒", errorCode: "service_rate_limit",
    httpStatus: 429, httpClassKind: "4xx", outcomeClass: "failed",
    isGatewayRateLimit: true, inRateLimitBreakdown: true, rejectedWithoutQueue: true,
  },
  model_not_found: {
    label: "模型不存在", prefix: "拒", errorCode: "model_not_found",
    httpStatus: 404, httpClassKind: "4xx", outcomeClass: "excluded",
    isGatewayRateLimit: false, inRateLimitBreakdown: false, rejectedWithoutQueue: true,
  },
  model_forbidden: {
    label: "无权调用该模型", prefix: "拒", errorCode: "model_forbidden",
    httpStatus: 403, httpClassKind: "4xx", outcomeClass: "excluded",
    isGatewayRateLimit: false, inRateLimitBreakdown: false, rejectedWithoutQueue: true,
  },
  insufficient_quota: {
    label: "额度不足", prefix: "拒", errorCode: "insufficient_quota",
    httpStatus: 403, httpClassKind: "403-quota", outcomeClass: "excluded",
    isGatewayRateLimit: false, inRateLimitBreakdown: false, rejectedWithoutQueue: true,
  },
  single_request_over_tpm: {
    label: "单次请求超容量上限", prefix: "拒", errorCode: "single_request_over_tpm",
    httpStatus: 429, httpClassKind: "4xx", outcomeClass: "failed",
    isGatewayRateLimit: true, inRateLimitBreakdown: true, rejectedWithoutQueue: true,
  },
  queue_full: {
    label: "排队已满", prefix: "拒", errorCode: "queue_full",
    httpStatus: 429, httpClassKind: "4xx", outcomeClass: "failed",
    isGatewayRateLimit: true, inRateLimitBreakdown: true, rejectedWithoutQueue: true, // 入队前长度检查直接拒、不发 MQ
  },
  queue_timeout: {
    label: "排队超时", prefix: "拒", errorCode: "queue_timeout",
    httpStatus: 429, httpClassKind: "4xx", outcomeClass: "failed",
    isGatewayRateLimit: true, inRateLimitBreakdown: true, rejectedWithoutQueue: false, // 已排队等待至超时后拒绝
  },
  upstream_rate_limit: {
    label: "上游限流", prefix: "拒", errorCode: "upstream_rate_limit",
    httpStatus: 429, httpClassKind: "4xx", outcomeClass: "failed",
    isGatewayRateLimit: false, inRateLimitBreakdown: true, rejectedWithoutQueue: false, // 已放行到上游后返回 429
  },
  upstream_error: {
    label: "上游错误", prefix: "拒", errorCode: "upstream_error",
    httpStatus: 502, httpClassKind: "5xx", outcomeClass: "failed",
    isGatewayRateLimit: false, inRateLimitBreakdown: true, rejectedWithoutQueue: false, // 已放行到上游后失败
  },
  redis_unavailable: {
    label: "Redis 不可用（Fail-Closed）", prefix: "拒", errorCode: "redis_unavailable",
    httpStatus: 503, httpClassKind: "503", outcomeClass: "failed",
    isGatewayRateLimit: false, inRateLimitBreakdown: false, rejectedWithoutQueue: true,
  },
};
```

字段语义说明：`rejectedWithoutQueue` 表示「在进入等待队列之前即被拒绝」（如 `queue_full` 在发 MQ 前的入队长度检查中拒绝）。其中 `invalid_key`、`service_rate_limit`、`model_not_found`、`model_forbidden`、`insufficient_quota`、`single_request_over_tpm`、`queue_full`、`redis_unavailable` 共 8 项为 `true`；`queue_timeout`（排队等待后超时）、`upstream_rate_limit` 与 `upstream_error`（已放行到上游后失败）3 项为 `false`。该字段仅作前端展示辅助（如解释「未排队等待」），成功率与触发限流统计一律以 `outcomeClass` 与 `isGatewayRateLimit` / 后端指标标签为准。

`TriggerCondition` 元数据同样用静态白名单 `Record<TriggerCondition, { label: string; step: number }>` 维护，禁止把接口返回的未知字符串直接拼进类名或未经白名单回退地当作合法枚举：

```ts
export const TRIGGER_CONDITION_META: Record<TriggerCondition, { label: string; step: number }> = {
  user_already_queued: { label: "自己已有排队请求", step: 7 },
  user_concurrency_limit: { label: "单用户并发到上限", step: 8 },
  instance_public_queued: { label: "本实例已有公共容量排队", step: 9 },
  group_concurrency_full: { label: "组并发满", step: 10 },
  group_rpm_full: { label: "组 RPM 满", step: 11 },
  group_tpm_full: { label: "组 TPM 满", step: 12 },
};
```

### 4.5 PRD 成功率公式、PromQL 与落库核对口径

**PRD 原始公式**（PRD 5.7 / 6A 第 16 条）：

```text
成功率 = 上游正常完成 ÷（所有请求 − 额度不足 − 调用方取消 − 401/403/404）
```

**为什么工程上用 `outcome_class` 而不是在 PromQL 里连减多个标签选择器**：
`insufficient_quota` 本身就是 `403`！若直接在 PromQL 分母里写「所有请求 − insufficient_quota − 所有 403」会把额度不足这一批 403 **重复扣两次**（当某模型请求量少时甚至会算出负分母或错误成功率）。`401`（`invalid_key`）、`403 model_forbidden`、`404 model_not_found`、`403 insufficient_quota`、`caller_cancelled` 都是互斥归因场景，最稳妥的做法是**在写入指标时一次性归入互斥标签 `outcome_class`**，PromQL 只按 `outcome_class` 过滤。

TechDesign 6.1 写定的互斥映射必须原样实现于后端 reporter：
- `outcome_class = "upstream_ok"`：上游正常完成（`disposition` 为 `direct_allow` 或 `queued_allow` 且未发生中途上游错误/超时取消）。
- `outcome_class = "excluded"`：`insufficient_quota`、`caller_cancelled`、`invalid_key`、`model_forbidden`、`model_not_found`（5 类，集合天然互斥）。
- `outcome_class = "failed"`：其余全部——`service_rate_limit`、`single_request_over_tpm`、`queue_full`、`queue_timeout`、`upstream_rate_limit`、`upstream_error`、`redis_unavailable`（503 Fail-Closed）以及 `exec_timeout`（504）。

**核心 PromQL（TechDesign 6.1 原文口径）**：

```promql
sum by (model, group) (rate(shoebill_requests_total{outcome_class="upstream_ok"}[1m]))
/
sum by (model, group) (rate(shoebill_requests_total{outcome_class!="excluded"}[1m]))
```

执行时长 P99（TechDesign 6.1 原文）：

```promql
histogram_quantile(0.99, sum by (model, le) (rate(shoebill_exec_duration_seconds_bucket[5m])))
```

前端展示与核对规则：
1. **分母为 0 或非有限值**：PromQL 除法在分母为 0 时可能返回 `NaN` 或 `+Inf`。React 端渲染前必须 `Number.isFinite(rate)` 判断，非有限或负数时显示 `—`（绝不显示 `NaN%` 或 `Infinity%`）。
2. **指标标签约束**：`shoebill_requests_total` 的 Labels 固定为 `model`、`group`、`disposition`、`reject_reason`、`trigger_condition`、`outcome_class`；**严禁携带 `user_id` 或 `api_key_id`**（防时序基数爆炸，TechDesign 6.1）。空的可选标签后端应归一化为 `""`（或固定 `"none"`，一旦选定全链路统一），查询时不要把空标签当不存在。`shoebill_service_qps_rejected_total` 才有 `instance` 标签。
3. **与 `usage_records` 落库核对（验收第 7 条误差 `≤ ±5%`）**：`usage_records` 表只有 `disposition`、`reject_reason`、`trigger_condition`、`is_success` 等列，**没有 `outcome_class` 或 `http_status` 列**。SQL 侧核对成功率分母时按互斥集合写：
   ```sql
   -- excluded 集合（注意 caller_cancelled 在 disposition 列，其余在 reject_reason 列）
   (disposition = 'caller_cancelled'
    OR reject_reason IN ('insufficient_quota', 'invalid_key', 'model_forbidden', 'model_not_found'))
   ```
   由于每个请求只落一条终态记录（一个主 `disposition` 与至多一个主 `reject_reason`），上述 `OR` 集合在记录层面互斥，不会把额度不足 403 重复扣除。验收压测后对比 `/metrics` 计数与 `usage_records` 总数、成功率、触发限流数，断言误差 `≤ ±5%`（异步落库在请求收敛后执行，核对前需留出写入 flush 窗口）。
4. **并发容量合理性辅助指标**：`并发 ≈ RPM / 60 × 平均执行时长（秒）`，与平均、P95、P99、P999 执行时长及执行超时次数一起辅助管理员判断阈值是否过紧；直方图 buckets 已按 TechDesign 6.1 固定（执行 `0.1 ~ 600s` 12 档，排队 `0.05 ~ 600s` 11 档），不要在前端硬编码不匹配的 bucket 边界。

---

## 5. 技术方案 2.2 精确折算与降容公式规范

本章公式与 `docs/MVP-TechDesign-v0.1.md` 第 2.2 节、第 3.3 节 Lua 逻辑及 `ui/shoebill-ui.js` v0.2 实现逐项一致。Day-2 React 计算器、前端预校验展示与后端配置快照必须使用同一口径，严禁回退到旧 v0.1 文档里的 `round` 或 `floor(avail * pct)` 写法。

### 5.1 组配置容量折算（静态 `capacityPercent`）

设模型总配置为 `totalConcurrency`（整数 `≥ 1`）、`totalRpm`（`number | null`，`null` = 不限）、`totalTpm`（`number | null`，`null` = 不限），组挂载比例为 `capacityPercent`：

| 派生项 | TechDesign 2.2 / `shoebill-ui.js` 精确公式 | 说明与边界 |
|---|---|---|
| 组配置并发 | `groupConfiguredConc = Math.max(1, Math.ceil((totalConcurrency * capacityPercent) / 100))` | **向上取整 `ceil`**，且已挂载组最小为 `1`。仅适用于已挂载（`capacityPercent > 0`）的组 |
| 组 RPM | `groupRpm = totalRpm === null ? null : Math.max(1, Math.floor((totalRpm * capacityPercent) / 100))` | **向下取整 `floor`**，已挂载最小 `1`；模型总 RPM 为 `null`（或界面 `""` / `"unlimited"` 归一化后的 `null`）时，组 RPM 仍为 **`null`（不限）** |
| 组 TPM | `groupTpm = totalTpm === null ? null : Math.max(1, Math.floor((totalTpm * capacityPercent) / 100))` | **向下取整 `floor`**，已挂载最小 `1`；模型总 TPM 为 `null` 时组 TPM 仍为 **`null`（不限）** |

**`pct = 0` 的未挂载前置分支（极其重要）**：如果直接把 `pct = 0` 代入 `Math.max(1, Math.ceil(...))`，会得到 `1` 并发、`1` RPM、`1` TPM，这与「未挂载 → 403 无权调用」矛盾！因此正确顺序必须先判未挂载，再套折算公式（`shoebill-ui.js` 第 373~390 行正是先 `if (pct === 0)` 显示「未挂载 (403)」、`RPM —`、`TPM —`）：

- `capacityPercent === 0`（或 DB 中不存在对应 `group_models` 行）→ **未挂载，不进入容量折算**，调用该模型时返回 `403 model_forbidden`（不是 `insufficient_quota`，不进队列）。
- DB 表 `group_models.capacity_percent` 定义为 `TINYINT UNSIGNED NOT NULL (1 ~ 100)`。因此前端编辑器里的滑块可以拉到 `0` 作为「撤销挂载」的交互预览，但提交 `PUT /admin/api/groups/:id/models` 时应把 `percent === 0` 的项从该组挂载数组中移除（或由后端明确忽略 `0` 项），让最终落库的挂载记录始终满足 `1 ~ 100`。

前端百分比输入的归一化与 `shoebill-ui.js` `recalcAllocator` 完全一致：
- 原始输入 `rawVal` 非数字（`NaN`）时按 `0` 处理；合法数字执行 `Math.round(rawVal)` 四舍五入为整数，再夹紧到 `[0, 100]`：`pct = Math.max(0, Math.min(100, Math.round(rawVal)))`。
- 「不限」判定辅助（对应 JS `isUnlimitedAttr`）：`val === null || val === undefined || val === "" || val === "unlimited"`。在 React API 边界把 `""` / `"unlimited"` 统一归一为 `null` 发送给后端；不要用 `0` 表示不限（Lua 参数协议里 `0` 是内部「不限」标志位，但业务 API / DB 契约明确用 `NULL` 表示不限，前端按 DB/API 契约传 `null`）。

### 5.2 上游 429 自动降容与线性恢复（只作用于并发）

| 环节 | 精确规则 | 来源 / 参数 |
|---|---|---|
| 降容触发条件 | 上游返回 `429`（含流式中途上游 429；不自动重试，直接向调用方透传 429 或流内 error） | 网关调用 `reportUpstream429(modelId)` → `record_upstream_429.lua` |
| 冷却去重窗口 | **2000ms（2 秒）**：若 `now_ms - last_429_ms < cooldown_ms(2000)`，跳过本次降容、不重复刷新 `last_429_ms` | `record_upstream_429.lua`（防同一瞬间大量并发请求同时 429 把 factor 瞬间打到 0.5） |
| 降容步进 | 过了 2s 冷却的 429：先按截至此刻惰性算出恢复后的系数，再执行 `factor = max(0.5, factor * 0.8)` | Redis HASH `shoebill:downscale:m:{m}`，字段 `factor`（`0.5 ~ 1.0`）、`last_429_ms`、`last_recover_ms` |
| 系数范围 | `factor ∈ [0.5, 1.0]`，下限 `0.5`、上限 `1.0`（最低 50% 容量，永远不会降到 0） | TechDesign 2.2 / 3.3；`shoebill-ui.js` 用 `toFixed(4)` 消除浮点尾差后夹紧 |
| 无 429 恢复 | **持续 1 分钟（`60_000ms`）无新的上游 429** 后，按线性 **`+0.1 / min`（即每分钟恢复配置总容量的 10 个百分点系数，即 `+10%/min`）** 恢复至 `1.0` 封顶 | Lua `acquire` 读取哈希时惰性计算：若 `now_ms - last_429_ms >= 60000`，按经过的整分钟数线性恢复，上限 `1.0`。**注意**：`+0.1` 加在系数 `factor` 上（如 `0.5 → 0.6 → ... → 1.0`，5 个周期恢复满），不是 `factor * 1.1`（复利） |
| 模型实时可用总并发 | `effModelConc = Math.max(1, Math.floor(totalConcurrency * factor))` | TechDesign 2.2：先对 `totalConcurrency * factor` **向下取整 `floor`** 再 `max(1, ...)` |
| 组实时可用并发 | `effGroupConc = Math.max(1, Math.ceil((effModelConc * capacityPercent) / 100))` | TechDesign 2.2 / `acquire.lua`：**在 `effModelConc` 基础上向上取整 `ceil`**（不是 `floor(effModelConc * pct / 100)`，也不是直接拿未 floor 的 `total * factor * pct` 取整） |
| 组实时可用 RPM/TPM | **不随 `factor` 缩放**；仍只按 `capacityPercent` 静态折算（即 5.1 中的 `groupRpm` / `groupTpm`） | PRD 第 5 节 / TechDesign 3.3：`acquire.lua` 只重算 `eff_group_conc`，GCRA 的 `group_rpm` 与令牌桶的 `group_tpm` 参数不变 |

示例核对（`totalConcurrency = 101`、`pct = 30%`）：
- 正常 `factor = 1.0`：`effModelConc = floor(101) = 101`，`groupConfiguredConc = ceil(101*30/100) = ceil(30.3) = 31`。
- 一次有效降容后 `factor = 0.8`：`effModelConc = floor(101*0.8) = floor(80.8) = 80`，`effGroupConc = ceil(80*0.3) = ceil(24) = 24`（若错误使用旧 `floor` 会得到 24 在整数例中碰巧相同，换 `factor = 0.7` 时 `effModelConc = 70`、`ceil(70*0.3) = 21`，而错误 `floor(101*0.7*0.3) = floor(21.21) = 21` 与错误 `floor(avail*0.3)` 在 `effModelConc=79` 时会出现 `ceil(23.7)=24` vs `floor(23.7)=23` 的差异，可见组侧必须 `ceil`）。

### 5.3 `ConcurrencyGauge` 视觉与组联动公式（对齐 `shoebill-ui.js` v0.2）

`shoebill-ui.js` 的 `renderDegradeGauge(gauge)` 已严格按 TechDesign 2.2 实现，React 版应复用同一数学结果而不是读 DOM：

| 渲染项 | 精确计算（对应 JS 变量） |
|---|---|
| 系数归一化 | 非数字回退 `1.0`，`factor = Math.max(0.5, Math.min(1.0, Number(factor.toFixed(4))))`，展示文本 `factor=` + `factor.toFixed(2)` |
| 模型可用并发 | `effModelConc = Math.max(1, Math.floor(configured * factor))`，同时写入可用文案 `${active} 占用 / ${effModelConc} 可用（配置 ${configured}）` |
| 状态徽标 | `factor >= 1.0` → success「正常 100%」；`factor <= 0.5` → danger「降容触底 50%」；其余 → warning「降容中 ${Math.round(factor * 100)}%」 |
| 蓝占用条宽度 | `activeWidthPct = Math.min(100, (active / configured) * 100)`（`.sb-gauge__active`） |
| 可用上限竖线位置 | `availPct = (effModelConc / configured) * 100`（`.sb-gauge__avail-marker` 的 `left`） |
| 右侧降容斜纹宽度 | `degradedPct = Math.max(0, 100 - availPct)`（`.sb-gauge__degraded` 从右侧开始覆盖被冻结的容量区间，对应 Tailwind `.bg-hatch-warning`） |
| 每组联动卡片 | 基准 `baseCap = Math.max(1, Math.ceil((configured * groupPct) / 100))`；实时 `effGroupConc = Math.max(1, Math.ceil((effModelConc * groupPct) / 100))`；文本 `${groupRunning} / ${effGroupConc} (原 ${baseCap})`（仅对已挂载展示组渲染；未挂载组不应出现在运行仪表组列表中） |

原型模拟按钮的边界说明：原型里点击 `data-sb-degrade-action="hit-429"` 直接执行 `factor = max(0.5, toFixed4(factor * 0.8))`（手动按钮模拟一次「已过冷却期的降容」，不在前端模拟 2s 冷却锁）；点击 `recover` 执行 `factor = min(1.0, factor + 0.1)`（手动模拟一个无 429 的 1 分钟恢复步）；`reset` 重置为 `1.0`。Day-2 生产控制台**只读展示真实后端 `factor` 与 Gauge 数据**，不要把这三个模拟按钮当成真实改配接口暴露给运维（生产改容量只能改 `totalConcurrency` 或用户组挂载百分比，不能手动篡改 Redis 降容哈希）。

### 5.4 Day-2 纯函数参考实现（`web/src/lib/formulas.ts`）

```ts
export function clampPercentInput(raw: number): number {
  if (Number.isNaN(raw)) return 0;
  return Math.max(0, Math.min(100, Math.round(raw)));
}

export function groupConfiguredConc(totalConcurrency: number, capacityPercent: number): number {
  // 调用方须保证已挂载（capacityPercent >= 1）；pct=0 的未挂载语义在 deriveGroupCapacity 前置分支处理
  return Math.max(1, Math.ceil((totalConcurrency * capacityPercent) / 100));
}

export function groupRpm(totalRpm: number | null, capacityPercent: number): number | null {
  if (totalRpm === null) return null;
  return Math.max(1, Math.floor((totalRpm * capacityPercent) / 100));
}

export function groupTpm(totalTpm: number | null, capacityPercent: number): number | null {
  if (totalTpm === null) return null;
  return Math.max(1, Math.floor((totalTpm * capacityPercent) / 100));
}

export function effModelConc(totalConcurrency: number, factor: number): number {
  return Math.max(1, Math.floor(totalConcurrency * factor));
}

export function effGroupConc(totalConcurrency: number, factor: number, capacityPercent: number): number {
  const modelAvail = effModelConc(totalConcurrency, factor);
  return Math.max(1, Math.ceil((modelAvail * capacityPercent) / 100));
}

export type GroupCapacityPreview =
  | { mounted: false; httpStatus: 403; rejectReason: "model_forbidden"; label: "未挂载 (403)" }
  | { mounted: true; conc: number; rpm: number | null; tpm: number | null };

export function deriveGroupCapacity(
  totalConcurrency: number,
  totalRpm: number | null,
  totalTpm: number | null,
  rawPercent: number,
): GroupCapacityPreview {
  const pct = clampPercentInput(rawPercent);
  if (pct === 0) {
    return { mounted: false, httpStatus: 403, rejectReason: "model_forbidden", label: "未挂载 (403)" };
  }
  return {
    mounted: true,
    conc: groupConfiguredConc(totalConcurrency, pct),
    rpm: groupRpm(totalRpm, pct),
    tpm: groupTpm(totalTpm, pct),
  };
}
```

### 5.5 `Σ <= 100%` 与 MySQL 事务强校验口径

前端编辑器的实时预校验规则（与 `recalcAllocator` 同步）：
- `sum = Σ pct`（用夹紧取整后的整数累加）：
  - `sum > 100`：根容器加 `.is-overflow`（或 Tailwind 危险边框），显示 `sb-alert--danger` 提示，剩余文案「超出 N%」，状态徽标 `sb-badge--danger`「超限 (>100%)」，**禁用保存按钮**。
  - `sum === 100`：状态徽标 `sb-badge--success`「已满额分配」，未分配 `0%`。
  - `0 <= sum < 100`：状态徽标 `sb-badge--neutral`「校验通过」，未分配斜纹区显示「未分配 N%」。注意这仅代表「容量预算合法」，其中 `pct=0` 的模型对该组依然是 403 无权调用，二者不是一回事。

后端最终强校验（TechDesign 2.2 第 1 条，防止两个管理员并发改不同组导致总和超 100%）：
1. 新增或修改 `group_models` 记录时开启 MySQL 事务，先对目标模型行加排他行锁：
   ```sql
   SELECT id FROM models WHERE id = ? FOR UPDATE
   ```
2. 查询其他挂载记录的百分比之和（修改当前行时用 `id != ?` 排除自身）：
   ```sql
   SELECT COALESCE(SUM(capacity_percent), 0) AS total_pct
   FROM group_models
   WHERE model_id = ? AND id != ?
   ```
3. 校验 `total_pct + new_percent <= 100`；若不满足，**回滚事务并返回 HTTP `400` 业务校验错误**（注意：这是 `/admin/api/*` 配置接口的 `400` 表单校验失败，不属于 `/v1/chat/completions` 的 `RejectReason` 枚举，也**不要**让前端把它当成模型 429 限流处理）。前端捕获后弹出 `AlertBanner` 显示后端返回的当前总占比与超限值，并刷新最新挂载数据。
4. 对 `PUT /admin/api/groups/:id/models`（整组替换挂载）的批量场景：应在事务内按固定顺序（如按 `model_id` 升序，防死锁）锁住所有受影响模型的 `models` 行，并对每个模型校验 `其他组已分配百分比之和 + 本组提交的新百分比 <= 100`。任何一个模型超限则整批回滚。
5. 事务提交成功后，网关按 TechDesign 2.4 向 RocketMQ `SHOEBILL_EVENTS` 发送 `liteTopic = "config:reload"` 事件，各实例立即重建只读 `ConfigSnapshot`（并更新动态 QPS 与 `CapacityGauge`），另有 **30 秒定时全量刷新兜底**。前端保存成功后立即重新拉取列表与 `/admin/api/dashboard/live` 即可看到配置并发更新。

---

## 6. 响应式、Grafana 嵌入、`ADMIN_TOKEN` 鉴权、5s 轮询与无障碍（a11y）

### 6.1 响应式断点全表

下表 5 个断点与 `ui/layout.css`、`ui/domain.css`、`ui/primitives.css` 中的媒体查询完全一致：

| 媒体查询 | 来源文件 | 精确生效规则 | Day-2 Tailwind 落地建议 |
|---|---|---|---|
| `@media (max-width: 1200px)` | `layout.css` | `.sb-grid--5` 从 5 列降为 **3 列**（`repeat(3, minmax(0,1fr))`）；`.sb-grid--4` 从 4 列降为 **2 列**；`.sb-grid--2`、`.sb-grid--3` 在该断点暂不变 | 5 张 KPI 大卡用 `grid grid-cols-2 sm:grid-cols-3 xl:grid-cols-5 gap-4` 或显式媒体查询；Tailwind 默认断点是 `min-width`，写 `max-width` 语义时可直接用任意值变体 `max-[1200px]:grid-cols-3 max-[1200px]:...` 保证边界值一致 |
| `@media (max-width: 1120px)` | `layout.css`（TopNav 专用） | TopNav 折叠为**双行**：`.sb-topnav__inner` `flex-wrap: wrap`、左右内边距改 `16px`、`gap: 0`、`min-height: auto`；`.sb-topnav__left` 变为 `display: contents`；品牌 `.sb-topnav__brand` `order: 1; height: 48px`；工具区 `.sb-topnav__utils` `order: 2; height: 48px`；导航 `.sb-topnav__nav` `order: 3; width: 100%; height: 42px`、顶部加 `1px` `--sb-border-subtle` 分隔线、横向滚动且隐藏滚动条 | 折叠后 TopNav 总高度约 `90px`（`48 + 42` + 边框），不再是固定 56px；使用 `position: sticky` 让它自然占位即可，不要给正文写死 `padding-top: 56px`。超窄屏工具按钮文案可隐藏为图标 + `aria-label` 防挤压 |
| `@media (max-width: 1024px)` | `layout.css` | 兼容旧 Sidebar 与通用 Grid：`.sb-shell` 改 `flex-direction: column`；`.sb-sidebar` 宽 `100%`、高自适应、`position: static`、右边框改底部边框；`.sb-sidebar__nav` 横向滚动、组横排；`.sb-nav-label` 和 `.sb-sidebar__footer` 隐藏；`.sb-nav-item` 宽自适应不换行；`.sb-topbar` 与 `.sb-main` 内边距缩为 `--sb-space-4`（`16px`）；`.sb-grid--2/3/4/5` 全部变**单列** `minmax(0, 1fr)` | 注意该断点对 `.sb-shell` 生效而 `.sb-shell--topnav` 本身已是纵向 flex，因此 TopNav 页面主要变化是 `.sb-main` 内边距变 `16px` 与多列 Grid 变单列；在 Tailwind 中用 `max-[1024px]:grid-cols-1` 或等效响应式前缀保持精确像素阈值 |
| `@media (max-width: 900px)` | `domain.css` | `CapacityAllocationRow` 折叠：`.sb-alloc__row` 从桌面 4 列 `minmax(140px, 1.2fr) minmax(160px, 1.6fr) 96px minmax(220px, 2fr)` 变为单列 `minmax(0, 1fr)`；`.sb-alloc__derived` 派生徽标从右对齐改为左对齐（`justify-content: flex-start`） | 桌面 4 列依次是「用户组色块与名称 / 滑块或分配条 / 百分比输入 / 派生并发·RPM·TPM 徽标」，折叠后自上而下顺序阅读更自然 |
| `@media (max-width: 540px)` | `primitives.css` | `KVRow` 折叠：`.sb-kv-row` 从 `grid-template-columns: 140px minmax(0, 1fr)` 变为单列 `minmax(0, 1fr)`，`gap` 缩为 `2px`（键名在上、值在下，`9px 12px` 内边距不变） | 详情 Drawer 在手机/窄屏下键值上下排，避免 140px 固定标签列挤压长 `requestId` 或模型代码；值保持 `break-all` / `word-break: break-word` |

通用规则：表格容器永远保留 `overflow-x: auto`（`.sb-table-wrap`），窄屏优先横向滚动表格，不要强行压缩等宽数值列导致 `1,024 / 518` 换行错位。`.sb-grid--auto` 保持 `repeat(auto-fit, minmax(240px, 1fr))`。

### 6.2 Grafana Kiosk 匿名只读嵌入协议

#### 6.2.1 URL 格式与环境变量前提

- 大盘 URL 模板（来自 `gateway_settings.grafana_embed_url`，TechDesign 示例为 `http://grafana.internal:3000/d/shoebill-mvp?orgId=1&kiosk&refresh=5s`）：
  ```text
  http://grafana.internal:3000/d/shoebill-mvp?orgId=1&kiosk&refresh=5s&theme=light
  http://grafana.internal:3000/d/shoebill-mvp?orgId=1&kiosk&refresh=5s&theme=dark
  ```
  推荐使用带 slug 的标准 Dashboard 路径 `/d/{uid}/{slug}`（也可使用管理员粘贴的合法 `/d-solo/...` 面板地址，但 MVP 默认嵌入整张大屏 `/d/...`）。`kiosk` 隐藏 Grafana 侧边栏和顶栏，`refresh=5s` 让 Grafana 面板每 5 秒刷新数据，与前端 5s Live Polling 节奏协调。
- 导入看板：仓库提供 `docs/grafana-shoebill-dashboard.json` 供管理员直接导入现有 Grafana 容器（TechDesign 明确「直连现有 Prometheus/Grafana 容器，不另起监控 Compose」）。
- Grafana 容器**必需环境变量**（逐字一致）：
  ```text
  GF_AUTH_ANONYMOUS_ENABLED=true
  GF_AUTH_ANONYMOUS_ORG_ROLE=Viewer
  GF_SECURITY_ALLOW_EMBEDDING=true
  ```
  匿名角色只允许 `Viewer`（只读），严禁为嵌入方便配置 `Admin`/`Editor`；Grafana 仅在公司内网可达，**绝不把 `ADMIN_TOKEN`、网关 Key 或任何凭据拼进 iframe URL 查询参数**。
- URL 必须保证**管理员的浏览器**能访问（例如 Grafana 的集群内网域名 `grafana.internal` 或宿主机映射地址），不能填只有网关容器内部才能解析的 Docker 内部服务名。iframe 加载属于浏览器导航请求，不受 CORS 限制，但必须满足上述 `ALLOW_EMBEDDING`（不返回 `X-Frame-Options: DENY` / 限制性 CSP `frame-ancestors`）和匿名 Viewer 开启条件。

#### 6.2.2 `data-theme` 与 `?theme=` 同步机制

零构建原型 `shoebill-ui.js` v0.2 的同步链路（React 需复刻同等语义）：

1. `setTheme(theme)` 将非 `"dark"` 输入归一为 `"light"`，执行 `document.documentElement.setAttribute("data-theme", resolved)`，写入 `localStorage["sb-theme"]`（读写均用 `try/catch` 包裹，隐私模式/禁用存储时不抛错），并设置 `[data-sb-theme-set]` 按钮的 `.is-active` 与 `aria-pressed`、`[data-sb-theme-label]` 文案（`深色 Dark` / `浅色 Light`）。
2. `updateGrafanaThemeUrls(resolved)` 遍历 `[data-sb-grafana-src]`：取基准 URL 调用 `setQueryParam(base, "theme", theme)`：
   - 若正则 `([?&])theme=[^&]*` 匹配到已有 `theme` 参数 → 原地替换为 `theme=` + `encodeURIComponent(theme)`；
   - 若没有 → 按 URL 是否已含 `?` 追加 `?theme=<theme>` 或 `&theme=<theme>`。
   - 写回 `iframe` 的 `data-sb-grafana-src` 属性；**仅当元素当前已经存在 `src` 属性时**才同步覆盖 `src`（避免把仅用于存模板的未激活 iframe 提前加载）。当前 `ui/index.html` 正是利用了这一分支：它的 `<iframe>` 故意**不写 `src`** 且带 `hidden` 属性、只写 `data-sb-grafana-src`，以便离线 `file://` 预览时不向内网 Grafana 发请求而展示内联 SVG 折线，同时 `theme` 徽标与 URL 文本仍会实时同步。Day-2 生产环境则必须渲染真实 `src={iframeSrc}` 并去掉离线 SVG 占位（或把 SVG 仅作为 `is-error` / 未配置态的兜底）。
3. 同步更新 `[data-sb-grafana-url-label]`（展示重写后的 URL 模板字符串）与 `[data-sb-grafana-theme-pill]`（文本设为 `theme=light` 或 `theme=dark`）。

Day-2 React 推荐做法：不用 DOM 属性监听，而是纯派生：
- 用全局 `ThemeContext` 保存 `theme`（初始化读 `localStorage["sb-theme"]`，校验值后回退 `"light"`），`useEffect` 同步 `document.documentElement.dataset.theme = theme` 与 localStorage。
- `const iframeSrc = useMemo(() => grafanaBaseUrl ? upsertQueryParam(grafanaBaseUrl, "theme", theme) : "", [grafanaBaseUrl, theme])`，再同时用 `URL` API 兜底规范化 `orgId`、`kiosk`、`refresh`（对无协议或相对路径先做好错误捕获）。
- 注意：修改 `src` 会重新加载 iframe，所以只在 `grafanaBaseUrl` 或 `theme` 真正变化时产生新字符串（`useMemo`），不要在每次 5s 轮询 render 时重建无意义的 iframe DOM。

#### 6.2.3 三态降级协议

`.sb-grafana` 根节点在 `domain.css` 中要求状态类三选一：`is-loading` / `is-loaded` / `is-error`，且默认 `.sb-grafana__state { display: none }`，只有与根状态匹配的 `__state--loading` / `__state--loaded` / `__state--error` 子块会 `display: flex`。React 推荐按状态条件渲染对应子树（或在根节点正确切换类名），三态内容契约：

| 状态 | 根类 / 状态类 | 展示内容与交互 |
|---|---|---|
| 加载中 | `.is-loading` → `.sb-grafana__state--loading` | 骨架屏占位（保持 iframe 容器高度不跳动），文案「正在连接 Grafana 只读大盘…」。挂载初始进入 `loading`；超时建议 8~10s 未触发 iframe `onLoad` 转 `error` |
| 已加载 | `.is-loaded` → `.sb-grafana__state--loaded` | 渲染真实 `<iframe className="sb-grafana__iframe" src={iframeSrc} title={panelTitle} loading="lazy" />`；头部 `__meta` 显示 `[data-sb-grafana-theme-pill]` 对应的 `theme=light\|dark` Badge 与「匿名只读」说明。跨域限制下 `onLoad` 只能说明文档到达（Grafana 自身错误页也可能触发 load），因此保留手动「重新加载」与「新窗口打开」按钮 |
| 异常降级 | `.is-error` → `.sb-grafana__state--error` | `.sb-empty` 风格说明：提示检查内网连通性、3 个 `GF_*` 环境变量与 Dashboard URL 配置；提供「重试」（重设状态并递增 iframe `key` 强制重载）与「在浏览器新标签页打开 Grafana」（`<a target="_blank" rel="noopener noreferrer">`）降级入口。若 URL 未配置（系统设置为空），直接显示引导管理员去「系统设置」填写 `grafana_embed_url` 的空态，不渲染空白 iframe 黑框。同时页面上方保留原生 HTML KPI/表格与 `/live` 实时并发数据，确保 Grafana 挂掉不影响核心容量与队列排障 |

### 6.3 `ADMIN_TOKEN` Bearer 鉴权流程

依据 TechDesign 1.4、6.3 节：
- 后端环境变量 `ADMIN_TOKEN`（默认空）：
  - **未配置或为空字符串**：`/admin/api/*` 鉴权中间件直接放行（**内网免登**），前端请求不带 token 也能成功。
  - **已配置为非空**：所有 `/admin/api/*` 请求必须携带 `Authorization: Bearer <ADMIN_TOKEN>`；缺失或错误时返回 **HTTP `401`**。

前端标准状态机与交互流程：

1. **存储位置与键名**：生产前端存 `localStorage`，TechDesign 未规定键名。建议生产键命名为 `"sb-admin-token"`；注意原型 `shoebill-ui.js` 演示专用键是 **`"sb-admin-token-demo"`**（演示脚本只检查它非空就把药丸渲染为「Token 已验证」，**并没有真正发请求验证**）。生产 `web/` 必须主动校验，不能沿用 demo 脚本逻辑。
2. **统一请求封装（`apiFetch`）**：
   - 每次请求 `/admin/api/*` 时读取 token；非空则附加请求头 `Authorization: Bearer ${token}`（`Headers` 对象合并，避免覆盖已有 header）。生产使用相对路径 `/admin/api/...` 同源访问。
   - 响应为 `401`（来自 `/admin/api/*` 鉴权中间件）时：抛出专用 `AdminAuthError`，**不要**当作普通业务数据错误静默吞掉；触发全局 `AuthModal` 打开，弹窗标题区分「请输入 ADMIN_TOKEN」（首次或内网免登失败时）与「ADMIN_TOKEN 已失效，请重新输入」（已有 token 仍 401）。该 401 与网关业务错误码 `invalid_api_key`（外部 `/v1` Key 无效）属于不同接口域。
3. **输入与保存**：
   - 弹窗用 Radix `Dialog`（不可被随意点击遮罩跳过——虽然技术上允许内网免登，但在已收到 401 的环境下不输入正确 token 后续请求都会继续失败，可提供「稍后重试」关闭按钮让用户先看离线说明）。
   - 用户提交后把 trim 后的 token 存入 `localStorage["sb-admin-token"]`，立即发起一次真实探针请求（如 `GET /admin/api/settings` 或重新发起刚才失败的原始请求）：
     - 探针成功（`2xx`）→ 关闭弹窗、更新 `AuthTokenPill` 为 `status="verified"`（`.is-protected`，文案「Token 已验证」），并重试之前被 401 中断的查询/页面加载。
     - 仍返回 `401` → 保持弹窗打开，输入框下方显示 `.sb-error-text`「令牌校验失败（401），请核对服务端环境变量 ADMIN_TOKEN」，药丸显示 `status="invalid"`（红色或警示文案），**不要**继续标记为已验证。
4. **免登态识别**：初始未存 token 直接请求 `/admin/api/dashboard/live` 或 `/admin/api/settings`：若 `2xx` 成功，说明服务端未配 `ADMIN_TOKEN`（内网免登），药丸显示 `status="open"` 文案「内网免登」（中性灰点，不加 `.is-protected`）。管理员仍可点击药丸预先填入 token。
5. **安全细节**：清除按钮同时移除 `localStorage` 键并刷新受保护数据为未授权态；token 绝不写入 URL、绝不打印日志、绝不发送给非 `/admin/api/*` 域；使用 `type="password"` + `autoComplete="off"` 的输入框防止肩窥与表单自动填充污染。`localStorage` 读写同样包 `try/catch` 降级为内存态。

### 6.4 5s Live Polling 契约

- **唯一实时大盘接口**：`GET /admin/api/dashboard/live`（聚合模型/组可用 vs 配置并发、各模型×用户组下每个用户并发占用数与排队数）。
- **数据链路时效对齐**：后端实时并发读 Redis ZSET（剔除过期 score），各实例每 **1 秒**把非空 `getLocalQueueSnapshot()` 写入 Redis STRING `shoebill:inst_queue:{instanceId}` 并设 **`EX 5`（5s TTL）**；大盘查询扫描所有存活实例快照聚合。因此前端按 **5000ms** 间隔拉取，队列快照最坏延迟在秒级到 5s 级；若某实例停止写入，5s 后其排队快照自动过期剔除（不会造成永久幽灵排队）。
- **触发范围**：只在「限流大盘」视图处于激活状态时开启定时轮询（或仅对该接口的订阅者开启）；切到「使用记录」「系统设置」等其他视图时停止无意义的后台请求，返回大盘时立即拉一次并恢复计时。
- **防请求堆叠**：不要用裸 `setInterval` 在请求耗时超过 5s 时并发叠加请求。推荐使用**请求完成后再排下一次的递归 `setTimeout`**（周期 5000ms），或在 `inFlight` Promise 未完成时跳过重入，并用 `AbortController` 在组件卸载、暂停轮询时取消在途请求。

React Hook 状态机建议把「用户手动暂停」与「标签页不可见暂停」拆成两个独立布尔值，避免标签页切回时覆盖用户手动暂停的选择：

```ts
// 伪代码契约（可落在 web/src/hooks/use-live-polling.ts）
const [manualPaused, setManualPaused] = useState(false);
const [pageHidden, setPageHidden] = useState(() => document.hidden);

useEffect(() => {
  const onVisibility = () => setPageHidden(document.hidden); // document.visibilityState === "hidden"
  document.addEventListener("visibilitychange", onVisibility);
  return () => document.removeEventListener("visibilitychange", onVisibility);
}, []);

const effectivelyPaused = manualPaused || pageHidden; // 任一成立即不轮询
```

- **手动暂停 / 恢复**：`LivePollingPill` 根元素切 `.is-paused`（或 Tailwind 灰底样式）；状态文字在「`5s 实时`」与「`已暂停`」间切换；圆点从 `sb-dot--success sb-dot--pulse`（绿带光晕）切为 `sb-dot--neutral`（灰）。切换按钮在原型中的属性为：`aria-pressed = String(paused)`、`aria-label` 和 `title` 在暂停时均为「恢复 5s 轮询」、运行时为「暂停 5s 轮询」，符号文本原型用 `▶` / `❚❚`（React 用 Lucide `Play` / `Pause` 图标 + `aria-hidden="true"` 更清晰）。手动点击「恢复」后立即触发一次拉取并重新计时；也可提供独立「立即刷新」按钮（对应原型 `[data-sb-poll-refresh]`）。
- **标签页不可见暂停（`document.hidden` 建议）**：当 `document.hidden === true` 时取消计时器并中止在途请求（避免后台标签页空跑）。切回可见（`visibilitychange` 后 `!document.hidden`）时，如果 `manualPaused === false`，**立即拉取一次最新快照并恢复 5s 周期**，同时在 `LivePollingPill` 更新时间戳。页面隐藏期间 pill 可保持「5s 实时」或附加「后台休眠」提示（重新可见即刷新）。
- **时间戳与错误降级**：显示最近成功拉取的本地时间（HH:MM:SS，等宽 `sb-tabular-mono`，对齐原型 `[data-sb-poll-time]`）。若某次 401 失败转交鉴权弹窗流程；其他网络错误不清空已有画面，保留上一次快照并在 KPI 区显示非阻断 warning「实时快照刷新失败，正在重试（显示 HH:MM:SS 数据）」，防止运维在抖动期间看到全 0 误判容量恢复。
- **时间尺度区分**：`/admin/api/dashboard/live` 是 **5s 实时状态轮询**；Grafana URL 的 `refresh=5s` 是 Grafana 面板**重新查询 Prometheus 的间隔**；而原型徽标示例中的「Prometheus 15s 采集」指 Prometheus 抓取 exporter `/metrics` 的采集周期。三者概念不同：Prometheus 若 15s 才抓一次，Grafana 5s refresh 只是更频繁查同一个时序库，不会把时序精度提升到 5s。文案上不要把三者混写成一个指标。

### 6.5 无障碍（a11y）检查清单

| 检查项 | 落地规范与源码核对 |
|---|---|
| Radix Focus Trap、Focus Restore 与 `Escape` | 5 个 Radix 组件开箱处理对应键盘模式：`Dialog`（含 Modal/ConfirmDialog/Drawer）自动 focus trap、打开聚焦首个可交互元素、关闭把焦点还给触发按钮、按 `Escape` 只关闭最上层弹层并触发 `onOpenChange(false)`；`Select`/`Tabs` 方向键导航；`Tooltip` 键盘聚焦触发、Escape 关闭；`Switch` 空格切换。**严禁**在 React 页面同时加载 `shoebill-ui.js`——原型的全局 `keydown` 监听在 `Escape` 时会调用 `closeAllOverlays()` 一次性关闭**所有** `.is-open` 弹层，而 Radix 是关闭栈顶一层，混用会产生竞态。弹窗必须有 `Dialog.Title` 与描述关联（`aria-labelledby` / `aria-describedby` 由 Radix 自动接线），关闭图标按钮带中文 `aria-label="关闭弹窗"` |
| 全局 `:focus-visible` 焦点环 | `tailwind.theme.css` 的 `@layer base` 已定义 `:focus-visible { outline: 2px solid var(--sb-accent); outline-offset: 2px; }`；`base.css` 也相同。不得写裸 `outline: none` 而不提供替代样式。Input/InputGroup 聚焦可用 `--sb-accent` 边框 + 3px `--sb-accent-soft` 光晕（对应 `.sb-input:focus` / `.sb-input-group:focus-within`）；使用 Tailwind `ring` 类时 ring 偏移色通过 `--sb-ring-offset`（`ring-offset-[var(--sb-ring-offset)]`）适配 Dark 表面。Switch 焦点环落在可见轨道上 |
| `prefers-reduced-motion`（关键差异提醒） | `ui/base.css` 第 142~150 行已有全局降级：`animation-duration: 0.01ms !important; animation-iteration-count: 1 !important; transition-duration: 0.01ms !important;`，**但 `ui/tailwind.theme.css` 没有 `@import "./base.css"`，它自身的 `@layer base` 里也没有这段规则**！因此若 `web/src/index.css` 只引入 `tailwind.theme.css`，必须在 `web/src/index.css` 中自行补上这段媒体查询（示例见 7.3），并给进度条/Drawer 过渡加 `motion-reduce:transition-none`，确保按钮 spinner、骨架 shimmer 与进度条动画都被压缩 |
| 双编码对比度（颜色 + 中文文案 + 前缀 + HTTP 码） | 任何状态不得只靠红/绿/蓝/紫颜色区分：必须同时有 ① 中文状态文案（如「直接放行」「额度不足」「Fail-Closed」）+ ② 色点或 ReasonTag 前缀（「鉴」「拒」「触」「超」）+ ③ HTTP 数字徽标（`200`/`401`/`403`/`429`/`502`/`503`/`504`/`—`）。徽标配色统一 `soft` 底 + `border` 边 + `text` 字，目标对比度 ≥ 4.5:1（如 Light 紫字 `#6D28D9` on `#F5F3FF`、红字 `#B91C1C` on `#FEF2F2`；Dark 用亮 `-text` 配半透明 `-soft` 底）。`--sb-text-muted` 只用于辅助说明，额度数字和错误原因正文用 `--sb-text-primary` 或对应 `-text`。`503` 额外用实色 `--sb-danger` 边框 + `700` 字重强化 Fail-Closed 级别 |
| ARIA 状态同步与语义 | ① 主导航当前项 `aria-current="page"`；② Radix `Tabs` 自动维护 `role="tablist"` / `role="tab"`、`aria-selected` 与 `aria-controls`（原型手动切 `aria-selected` 的代码不要重复接管 Radix 内部状态）；③ 主题分段按钮、`UnlimitedToggle`、轮询暂停按钮等切换钮显式维护 `aria-pressed`（布尔字符串）；④ 进度条与并发轨道加 `role="progressbar"`、`aria-label`、`aria-valuemin={0}`、`aria-valuemax={max}`、`aria-valuenow={value}`（若 Gauge 表达「占用 vs 配置」建议拆成可见文字统计，不只用一条视觉彩条）；⑤ 所有 Lucide 装饰图标加 `aria-hidden="true"`；⑥ 纯视觉隐藏辅助文本用 `sr-only`（Tailwind 内置）；⑦ 表格 `th` 配 `scope="col"`，数值列加 `.is-num` / `text-right` 与表头对齐；⑧ `QuotaMeter` 的 `reset_time` 等绝对时间同时用 `<time dateTime={...}>` 提供机器可读值 |
| 表单与错误反馈可访问性 | 所有输入控件有可见 `<label htmlFor>` 或 `aria-label`；校验失败输入加 `aria-invalid="true"` 并通过 `aria-describedby` 指向 `.sb-error-text`（错误文案如「总和超过 100%，请调低至少 N%」）；`Select` 等下拉选项不用仅颜色表达 disabled；复制成功反馈文案变化用 `aria-live="polite"` 的小区域播报「已复制」（但不把 Key 全文放进 `aria-live` 大声朗读，只播报状态） |

---

## 7. Day-2 `web/` 工程初始化蓝图与迁移清单

### 7.1 推荐目录结构

遵循 TechDesign 1.2 单项目多目录约定：`web/` 是独立前端包（含自己的 `package.json`），与后端 `src/` 同仓，不引入 `src/gateway` 服务端代码，仅通过 HTTP `/admin/api/*` 通信。建议完整结构如下：

```text
shoebill-gateway/
├── package.json                      # 后端 Node.js 20/22 + Fastify 包（按后端蓝图落地）
├── tsconfig.json
├── ui/                               # 保留：零构建原型与共享 Token / Tailwind 桥接单一事实源
│   ├── tokens.css
│   ├── tokens.json                   # version 0.2.0, tailwindBridge: "./tailwind.theme.css"
│   ├── tailwind.theme.css
│   ├── layout.css / primitives.css / domain.css / base.css / shoebill-ui.css
│   ├── shoebill-ui.js                # 仅 ui/index.html 使用，不被 web/ import
│   └── index.html                    # 零构建组件展厅
└── web/                              # Day-2 新建：React + Vite + TS + Tailwind CSS v4
    ├── package.json
    ├── index.html                    # Vite HTML 入口（含防主题闪烁的 data-theme 初始化小脚本）
    ├── vite.config.ts
    ├── tsconfig.json
    └── src/
        ├── main.tsx                  # 挂载 <App />，包 TooltipProvider 等全局 Provider
        ├── App.tsx                   # TopNav AppShell、6 视图切换（hash/query 同步）、全局 Dialog 宿主
        ├── index.css                 # 引入 tailwind.theme.css + 补 reduced-motion / 少量工具样式
        ├── lib/
        │   ├── utils.ts              # cn() = twMerge(clsx(...))
        │   ├── shoebill-semantics.ts # 第 4 章 5/11/6 枚举、REJECT_REASON_META、标签与 outcome_class 映射
        │   ├── formulas.ts           # 第 5 章 ceil/floor/max(1)/pct=0/Σ<=100% 纯函数
        │   ├── api.ts                # apiFetch：Bearer 注入、401 触发鉴权流、JSON 错误解析、AbortSignal
        │   └── query-string.ts       # Grafana URL 参数 upsert（theme/orgId/kiosk/refresh）
        ├── hooks/
        │   ├── use-theme.ts          # data-theme + localStorage["sb-theme"] + Grafana theme 同步状态
        │   ├── use-admin-token.ts    # localStorage token、401 弹窗队列、探针验证状态
        │   └── use-live-polling.ts   # 5s 递归 setTimeout、manualPaused + document.hidden、AbortController
        ├── components/
        │   ├── layout/
        │   │   └── TopNav.tsx        # .sb-topnav 或 Tailwind 等价骨架、6 视图项、右侧工具条
        │   ├── ui/                   # 15 个基础原语（第 3.2 节）
        │   │   ├── button.tsx
        │   │   ├── badge.tsx
        │   │   ├── status-dot.tsx
        │   │   ├── card.tsx
        │   │   ├── input.tsx         # 含 InputGroup / UnlimitedToggle（也可单独拆 input-group.tsx）
        │   │   ├── select.tsx        # Radix
        │   │   ├── switch.tsx        # Radix
        │   │   ├── slider.tsx        # 原生 range
        │   │   ├── tabs.tsx          # Radix
        │   │   ├── tooltip.tsx       # Radix
        │   │   ├── dialog.tsx        # Radix Dialog：Dialog + ConfirmDialog
        │   │   ├── drawer.tsx        # Radix Dialog：右侧 Drawer
        │   │   ├── data-table.tsx    # 含/拆 Skeleton、Empty、Pagination（建议拆 4 个小文件）
        │   │   ├── alert.tsx         # AlertBanner（info/warning/danger/quota）
        │   │   ├── secret-box.tsx    # 一次性明文 Key 框
        │   │   └── status-pills.tsx  # LivePollingPill、AuthTokenPill（KVList 可同文件或拆 kv-list.tsx）
        │   ├── domain/               # 10 个领域组件（第 3.3 节，共 12 个具名导出）
        │   │   ├── metric-card.tsx
        │   │   ├── concurrency-gauge.tsx
        │   │   ├── capacity-allocation.tsx # Bar + Editor
        │   │   ├── status-tags.tsx         # DispositionBadge / ReasonTag / HttpCode
        │   │   ├── quota-meter.tsx
        │   │   ├── queue-depth-cell.tsx
        │   │   ├── grafana-panel-frame.tsx
        │   │   ├── masked-key-cell.tsx
        │   │   ├── cancel-cap-badge.tsx
        │   │   └── provider-key-pool.tsx   # ProviderKeyPool + InstanceTag
        │   └── component-spec-drawer.tsx # 「组件库规范」工具打开的规范速查抽屉（非第 7 业务页）
        ├── pages/                    # 严格 6 个一级业务页面
        │   ├── dashboard-page.tsx          # 限流大盘
        │   ├── records-page.tsx            # 使用记录
        │   ├── groups-capacity-page.tsx    # 用户组与容量
        │   ├── providers-models-page.tsx   # 供应商与模型
        │   ├── users-keys-quota-page.tsx   # 用户 / Key / 额度
        │   └── settings-page.tsx           # 系统设置
        └── styles/                   # 可选：离线复制 tokens.css / tailwind.theme.css 时放这里（见 7.3 方案 B）
```

关于 6 视图切换路由：TechDesign 未要求前端路由库，因此**不强制安装 `react-router-dom`**。Day-2 最轻方案是用 `URLSearchParams(location.search).get('view')`（如 `?view=dashboard`）或 hash（`#/dashboard`）配合 `window.addEventListener('popstate'/'hashchange')` 与 `history.pushState` 实现深链和浏览器前进后退；默认缺省 `view` 为 `'dashboard'`。这样 Vite 生产构建后即便用户刷新带 `?view=` 的地址，`/` 路径也能直接被 `@fastify/static` 命中，连 history fallback 都更简单。

### 7.2 精确依赖清单

以下包名严格按 Day-2 要求列出，不额外引入其他 UI 框架或 Radix 白名单外包。

#### 运行时依赖（`dependencies`）

| 包名 | 用途 | 备注 |
|---|---|---|
| `react` | UI 视图库 | 与后端 Node 20/22 LTS 环境无关，浏览器运行 |
| `react-dom` | DOM 渲染入口（`createRoot`） | 与 `react` 保持主版本一致 |
| `class-variance-authority` | 变体声明（CVA `cva` + `VariantProps`） | 15 个原语和领域组件变体统一使用 |
| `clsx` | 条件类名合并 | 供 `cn()` 使用 |
| `tailwind-merge` | 冲突 Tailwind 工具类合并 | 供 `cn()` 使用 |
| `lucide-react` | 轻量线性图标（关闭、复制、主题、Play/Pause、Chevron、Info 等） | 图标 `aria-hidden="true"`，通过文字保证可访问性 |
| `@radix-ui/react-dialog` | Modal、ConfirmDialog、Drawer（右侧抽屉复用 Dialog） | 5 个允许的 Radix 包之一；不提供 Drawer 的独立 Radix 包 |
| `@radix-ui/react-select` | `Select` | 5 个允许的 Radix 包之二 |
| `@radix-ui/react-tabs` | `Tabs` | 5 个允许的 Radix 包之三 |
| `@radix-ui/react-tooltip` | `Tooltip` | 5 个允许的 Radix 包之四 |
| `@radix-ui/react-switch` | `Switch` | 5 个允许的 Radix 包之五（**禁止**为 Slider 额外引入 `react-slider`） |

#### 开发 / 构建依赖（`devDependencies`）

| 包名 | 用途 | 备注 |
|---|---|---|
| `tailwindcss` | Tailwind CSS v4 核心与 `@theme inline` 编译器 | **纯构建期依赖**（Tailwind v4 无浏览器运行时 JS），放 `devDependencies` |
| `@tailwindcss/vite` | Vite 的 Tailwind v4 插件 | **纯构建期依赖**，在 `vite.config.ts` 注册 |
| `vite` | 构建工具与开发服务器 | 运行 `npm run dev` / `npm run build` |
| `@vitejs/plugin-react` | React JSX / Fast Refresh 支持 | Vite 官方 React 插件 |
| `typescript` | TypeScript 类型检查 | 严格开启 `"strict": true` |
| `@types/react` | React 类型声明 | 与 React 版本匹配 |
| `@types/react-dom` | React DOM 类型声明 | 与 React DOM 版本匹配 |

明确**不安装**：`shadcn`（它是 CLI 源码脚手架而非必须运行时）、`@radix-ui/react-slot`、`@radix-ui/react-alert-dialog`、`@radix-ui/react-slider`、`@radix-ui/react-popover`、`vaul`、`antd`、`element-plus`、图表重型包（MVP 趋势图走 Grafana 原生嵌入，少量自绘图形用原生 SVG + `--sb-series-*` CSS 变量即可）。

在 `web/` 目录执行（Node 20/22 LTS）：

```bash
npm install react react-dom \
  class-variance-authority clsx tailwind-merge lucide-react \
  @radix-ui/react-dialog @radix-ui/react-select @radix-ui/react-tabs \
  @radix-ui/react-tooltip @radix-ui/react-switch

npm install -D tailwindcss @tailwindcss/vite vite @vitejs/plugin-react \
  typescript @types/react @types/react-dom
```

`vite.config.ts` 基础配置示例（含开发期 `/admin` 代理，避免跨端口 CORS）：

```ts
import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import tailwindcss from "@tailwindcss/vite";

export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    port: 5173,
    proxy: {
      "/admin": {
        target: "http://127.0.0.1:3000",
        changeOrigin: true,
      },
    },
  },
  build: {
    outDir: "dist",
    sourcemap: false,
  },
});
```

如果示例代码中使用 `@/` 路径别名，需在 `vite.config.ts` 的 `resolve.alias` 与 `tsconfig.json` 的 `compilerOptions.paths`（`"@/*": ["./src/*"]`）同时配置；不配别名时统一使用相对路径（如本文代码示例）。

### 7.3 `web/src/index.css` 入口示例（两种共享方式）

#### 方式 A（首选）：直接引用仓库 `ui/tailwind.theme.css`（单一事实源）

`web/src/index.css` 位于 `web/src/`，所以向上两级是仓库根目录的 `ui/`：

```css
/* web/src/index.css */
@import "../../ui/tailwind.theme.css";
/* 注意：tailwind.theme.css 内部已经包含：
   @import "tailwindcss";
   @import "./tokens.css";（解析为 ui/tokens.css）
   因此这里不要再重复 @import "tailwindcss" 或 @import ui/tokens.css，避免重复打包与层叠顺序混乱。 */

/* 补齐 ui/base.css 中有、但 tailwind.theme.css 中未包含的 prefers-reduced-motion 降级 */
@media (prefers-reduced-motion: reduce) {
  *,
  *::before,
  *::after {
    animation-duration: 0.01ms !important;
    animation-iteration-count: 1 !important;
    transition-duration: 0.01ms !important;
  }
}

/* 可选：表格数值右对齐等少量复用工具（其余直接用 Tailwind 类） */
.sb-num {
  font-family: var(--sb-font-mono);
  font-variant-numeric: tabular-nums;
  text-align: right;
  white-space: nowrap;
}
```

Vite 的 CSS 解析器会从 `ui/tailwind.theme.css` 所在目录正确解析其中的 `@import "./tokens.css"`（即 `ui/tokens.css`），因此 `@theme inline` 引用的全部 `--sb-*` 变量在运行时可用，Tailwind 扫描 `web/src/**/*.{ts,tsx}` 中的类名生成工具样式。

#### 方式 B（解耦拷贝部署）：复制 `ui/tokens.css` + `ui/tailwind.theme.css` 到 `web/src/styles/`

若团队希望 `web/` 前端包可以完全脱离上级 `ui/` 目录独立构建/交付：

1. 把 `ui/tokens.css` 复制为 `web/src/styles/tokens.css`；
2. 把 `ui/tailwind.theme.css` 复制为 `web/src/styles/tailwind.theme.css`（因为原文件内写的是相对路径 `./tokens.css`，两个文件放在同一个 `styles/` 目录时无需修改它的 `@import "./tokens.css"` 一行）；
3. 在 `web/src/index.css` 中写：
   ```css
   @import "./styles/tailwind.theme.css";
   /* 同上方补上 prefers-reduced-motion 块 */
   ```
4. 后续若 `ui/` 的 Token 发生修订，用脚本或手动同步这两个文件，并核对 `tokens.json` 的 `version`（当前 `0.2.0`）。切忌只复制 `tokens.css` 却仍 import 原 `ui/tailwind.theme.css`——那样原桥接文件还是会去加载原目录 `ui/tokens.css`，失去解耦意义。

#### 可选兼容：需要复用现成 `.sb-*` 类时

若某个迁移阶段希望直接搬 `ui/index.html` 里的 HTML 结构（使用 `class="sb-card"`、`sb-metric--quota`、`sb-table` 等）减少重写样式工作量，可在 `index.css` 中**额外**引入零构建样式总入口：

```css
@import "../../ui/shoebill-ui.css";       /* 已按序 import tokens/base/layout/primitives/domain */
@import "../../ui/tailwind.theme.css";
```

注意事项：
1. 顺序建议先 `shoebill-ui.css` 后 `tailwind.theme.css`，并牢记 3.1 的层叠优先级事实：`.sb-*` 是非分层规则，优先级高于 `@layer utilities` 中的 Tailwind 工具类，不要用 Tailwind 类去覆盖 `.sb-*` 已有尺寸属性。
2. **只引入 CSS，绝不 `<script>` 或 `import` `shoebill-ui.js`**。例如你用了 `<div className="sb-card">` 纯样式类完全没有问题；但如果写了 `data-sb-modal-open` 又没有加载 JS，按钮不会有反应；如果加载了 JS 又会和 React 状态打架。
3. 复用 `.sb-kv-list` 时配 `.sb-kv-row` / `.sb-kv-key` / `.sb-kv-val` 结构（`primitives.css` 与当前 `index.html` 均已采用这套 `div` 结构，直接使用即可，无 dt/dd 样式冲突）。

### 7.4 Vite 同源托管（`@fastify/static`）注意点

TechDesign 选型明确：生产环境前端编译产物由 Fastify 插件 **`@fastify/static`** 与后端 API **同源托管**（浏览器只访问网关同一域名/端口，无跨域，Cookie/Token/代理路径简单）。

落地检查清单：
1. **构建输出目录**：`web/vite.config.ts` 的 `build.outDir` 设为 `dist`（默认即 `web/dist`）。Fastify 启动时注册 `@fastify/static`，`root` 指向绝对路径解析后的 `web/dist`（例如基于项目根目录 `path.resolve(process.cwd(), "web/dist")`，或按编译后入口文件位置稳健推导 `web/dist`，并在 README/启动日志校验目录存在，避免进程 cwd 不一致导致 404）。
2. **静态资源与 API 路由边界**：Fastify 路由按前缀隔离：
   - `/admin/api/*`：管理 JSON 接口（含 `ADMIN_TOKEN` 中间件），**绝不能**被静态 fallback 拦截返回 `index.html`。否则前端遇到 API 401/404 时收到 HTML 字符串，`response.json()` 直接抛 SyntaxError，掩盖真实鉴权或路由错误。
   - `/v1/*`：OpenAI 网关接口（Key 鉴权、流式 SSE），保持原有路由优先级。
   - `/metrics`：Prometheus 指标文本端点，不能返回 SPA HTML。
   - 前端静态文件与 SPA 入口：仅对非上述 API 前缀的 `GET` 页面导航请求（如 `/` 或约定的前端路径，且 `Accept` 包含 `text/html`）在文件未命中时回退 `reply.sendFile("index.html")`。`/assets/...` 等带 hash 的静态资源不存在时应正常返回 404，不要回退成 HTML。
3. **缓存策略**：Vite 生成的 `/assets/[name]-[hash].js|css` 带内容指纹，可配置长缓存（如 `Cache-Control: public, max-age=31536000, immutable`）；而 `index.html` 应设 `Cache-Control: no-cache`，确保后端发版或刷新后用户拿到最新资源引用。若使用 `@fastify/static` 的 `setHeaders` 钩子，按文件后缀区分设置。
4. **只托管 `web/dist`，不要把仓库根目录或 `ui/` 整目录暴露到公网根路径**：避免误暴露源码、`tokens.json` 之外的仓库文件或 `.env`。内部控制台页面虽然部署在内网，也遵循最小静态根目录原则。
5. **同源 API Base URL**：生产代码中 `apiFetch` 默认 base 为 `""`（请求路径写 `/admin/api/...`）；开发环境走 `web/src` 的 Vite proxy 转发到 `127.0.0.1:3000`。不要把 `http://localhost:3000` 硬编码进生产 bundle。
6. **Grafana iframe 与同源策略**：Grafana 嵌入地址来自 `grafana_embed_url` 配置（如 `http://grafana.internal:3000/...`），通常与 Fastify 端口不同源。这在 `<iframe>` 中完全允许（Grafana 已配 `GF_SECURITY_ALLOW_EMBEDDING=true`），但要求浏览器能解析并访问该地址，且 iframe 内请求不会自动携带网关的 `Authorization` 头——这正是 Grafana 端必须开匿名只读 `Viewer` 的原因。
7. **`web/index.html` 防主题闪烁（FOUC）**：在打包入口 JS 加载前放一段同步内联小脚本（只做读 `sb-theme` 并写 `document.documentElement.dataset.theme`，不 fetch、不依赖模块）：
   ```html
   <script>
     try {
       var t = localStorage.getItem("sb-theme");
       document.documentElement.setAttribute("data-theme", t === "dark" ? "dark" : "light");
     } catch (e) {
       document.documentElement.setAttribute("data-theme", "light");
     }
   </script>
   ```
   注意这不是 `shoebill-ui.js` 业务脚本，只是 5 行纯主题初始化，生产环境可放心内联（若后端设置严格 CSP 需为其配置 nonce/hash 或改用外部静态脚本文件）。

### 7.5 从 `ui/index.html` 原型迁入 `web/` 的分步检查清单

**迁移起点实况核对**：当前 `ui/index.html` 已是 v0.2 业务控制台原型（不再是旧 v0.1 的 Sidebar 4 展厅视图）：它已经有 6 个现成的主业务 `<section data-sb-view>`（`dashboard`、`records`、`groups`、`providers`、`users-keys`、`settings`）、顶部 `.sb-topnav`（右上角第 7 个 `data-sb-view="design-system"` 仅由规范工具按钮激活），以及 main 之外的 5 个全局浮层（`#modal-admin-token`、`#modal-create-key`、`#drawer-record-detail`、`#drawer-model-edit`、`#modal-confirm-disable`）。因此迁移是把这 6 个 `<section>` 与 5 个浮层逐一平移为对应的 React 页面与受控组件，并把它们里面的静态 mock 数据与 `data-sb-*` 命令式钩子替换为真实接口与 React State。原型内联 `<style>` 中的辅助类（`.sb-swatch-grid`、`.sb-preview-well`、`.sb-mini-chart`、`.sb-grafana__subhead`、`.sb-kpi-breakdown`、`.sb-form-grid`、`.sb-code-block`、`.sb-cell-sub`、`.sb-row-wrap-top` 等）只服务于原型展示，React 端用 Tailwind 工具类替代（`.sb-kv-*` 已正式在 `primitives.css` 中，不属于原型私有类）。

按下列 8 步顺序执行，每步完成后打勾验收：

- [ ] **Step 1：工程脚手架与依赖锁定**
  - 在 `web/` 初始化 `package.json`、`tsconfig.json`（`strict: true`、JSX `react-jsx`）、`vite.config.ts`（含 `react()`、`tailwindcss()` 和 `/admin` 开发代理）。
  - 严格按 7.2 清单安装依赖；确认 `package.json` 的 Radix 依赖只有那 5 个包，Tailwind 为 v4（`tailwindcss` + `@tailwindcss/vite`），无 `shadcn` 运行时或额外 Radix 包。
- [ ] **Step 2：接入共享 Token 与双主题底座**
  - 写入 `web/src/index.css`：用方式 A 直接 `@import "../../ui/tailwind.theme.css";`（或方式 B 成对复制到 `web/src/styles/`），**手动补上 `prefers-reduced-motion` 块**。
  - 在 `web/index.html` 加 `sb-theme` 预初始化小脚本；实现 `useTheme`（写 `<html data-theme>`、持久化 `sb-theme`、更新主题按钮 `aria-pressed` 与派生 Grafana URL）。
  - 验收：切换 Light/Dark 后 `bg-canvas`、`bg-surface`、`bg-header`、`text-ink`、`bg-quota-soft`、`text-quota-text`、`bg-hatch-warning` 等颜色/纹理立即变化，`dark:` 变体（若使用）也只跟随 `data-theme="dark"`。
- [ ] **Step 3：落地纯函数字典与 API 基座（先写边界测试）**
  - 落盘 `src/lib/utils.ts`（`cn`）、`src/lib/shoebill-semantics.ts`（第 4.4 节，含 `errorCode: invalid_api_key` 特殊映射、403 权限红/额度紫区分、11 个 `httpStatus`/`outcomeClass`）与 `src/lib/formulas.ts`（第 5.4 节）。
  - 用最小测试脚本或 Vitest（可选 dev 工具）断言边界：
    1. `totalConc=100, pct=33` → 并发 `ceil(33)=33`，`pct=33.3` 输入归一为 `33`；
    2. `totalRpm=1200, pct=1` → `RPM = max(1, floor(12)) = 12`；`totalRpm=5, pct=10` → `max(1, floor(0.5)) = 1`（验证不是 round/0）；`totalRpm=null` → `null`（显示「不限」）；
    3. `pct=0` → `{ mounted:false, rejectReason:"model_forbidden", httpStatus:403 }` 而不是并发 1；
    4. `totalConc=101, factor=0.8, pct=30` → `effModelConc=80`、`effGroupConc=ceil(24)=24`；`factor=0.7` 边界组值使用 `ceil` 而非 `floor`；
    5. `sum=100` 可保存、`sum=101` 禁用保存并报「超出 1%」；
    6. `successRate` 分母使用互斥 `outcome_class != "excluded"`，分母 0 显示 `—`。
  - 实现 `apiFetch`（Bearer 头注入、`401` 抛 `AdminAuthError` 并唤起 Radix Dialog 输入 token、探针验证通过后才点亮 `AuthTokenPill`、请求可传 `AbortSignal`）。确认生产键 `"sb-admin-token"` 与原型 `"sb-admin-token-demo"` 隔离。
- [ ] **Step 4：实现 15 个基础原语 + 10 组领域组件（受控无全局 JS）**
  - 按 3.2、3.3 表格实现组件；严格核对 5 个 Radix 白名单，其余全部纯 Tailwind + CVA / 原生 HTML。
  - 用 `ui/primitives.css` / `ui/domain.css` 对照视觉：Badge 22px（sm 19px）、`.sb-http` 20px、Gauge 轨道 12px + 2px 标记线、SecretBox 琥珀软底与明文等宽块、`.sb-http--503` 实色红边加粗。
  - 所有 `shoebill-ui.js` 中的原型交互改为 React 受控：UnlimitedToggle 保存并恢复前值（对应 `data-sb-prev-val`）；复制 1500ms 恢复文案（Lucide `Check` 替代手写类）；SecretBox 弹窗关闭即清空明文内存（对齐 `resetKeyIssueModal`）；KVList 直接沿用原型与 `primitives.css` 已统一的 `.sb-kv-list` / `.sb-kv-row` / `.sb-kv-key` / `.sb-kv-val` 结构。
  - 确认 `web/` 任何 HTML/TSX 中**不存在**对 `./shoebill-ui.js` 或 `window.ShoebillUI` 的引用，也不给受控组件挂 `data-sb-modal-open` / `data-sb-drawer-open` / `data-sb-view-target` / `data-sb-copy`。
- [ ] **Step 5：搭建 TopNav AppShell 与右侧工具条，安置「组件库规范」**
  - 用 `.sb-topnav` 结构（或完全等价的 Tailwind sticky 毛玻璃骨架，`bg-[var(--sb-bg-header)] backdrop-blur-[10px] border-b`）搭建 `TopNav.tsx`，内部最大宽 `1440px`（`--sb-max-w`），桌面最小高 `56px`（`--sb-topbar-h`）。
  - 放入 6 个主视图项：`限流大盘`、`使用记录`、`用户组与容量`、`供应商与模型`、`用户 / Key / 额度`、`系统设置`，点击切换视图（同步 `?view=` 或 hash）、设置当前项 `aria-current="page"` 与底部 2px accent 激活条。`viewId` 与原型 `data-sb-view` 完全一致：`dashboard`、`records`、`groups`、`providers`、`users-keys`、`settings`。
  - 验证 `max-width: 1120px` 下折叠为品牌/工具（48px）+ 横向滚动 Nav（42px）双行。
  - 右侧工具条平移原型顺序：「组件库规范」按钮（原型可见文字 `组件库`，对应 `data-sb-view-target="design-system"`）+ `AuthTokenPill`（原型顺序在分隔线之前）+ 分隔线（`.sb-topnav__divider`）+ 主题切换 `.sb-segmented`（「浅色」「深色」）。Day-2 点击「组件库规范」切换到非业务辅助视图 `viewId = "design-system"`（直接迁移原型 `<section data-sb-view="design-system">` 中的 3 个 Tab：`ds-tokens`、`ds-primitives`、`ds-domain`，可保留其纯展示预览，去掉模拟动作按钮对全局状态的影响）或用规范 Drawer 承载；此时 6 个主导航均不高亮，规范按钮显示 `.is-active` + `aria-pressed="true"`（不标 `aria-current="page"`），业务数据轮询在离开 `dashboard` 时暂停。
- [ ] **Step 6：拆解现有 6 个 `<section>` 与 5 个全局浮层到 React 页面（按当前原型真实 ID 映射）**
  - **`DashboardPage.tsx`（`data-sb-view="dashboard"`）**：顶部 KPI 行升级为 **6 卡布局**（`xl:grid-cols-6`）：① 总请求量、② PRD 成功率、③ 触发限流及分项明细、④「额度不足 (403)」固定紫色卡（`#100005`，美元花费额度独立池，不计限流、剔除成功率分母）、⑤ 执行时长 P99 / 均值 / P95 / 504 超时、⑥ 新增「周期花费 / 缓存」（`USD` 徽标、周期总美元花费、缓存命中率与命中 Token 数）。
  - **`RecordsPage.tsx`（`data-sb-view="records"`）**：筛选栏包含 `search`（覆盖 `request_id` / 用户名 / Key 前缀 / 模型 / 推理强度）、`modelId`、`groupId`、`disposition`、`rejectReason` 与新增 `reasoningEffort`（全部 / `low` / `medium` / `high` / `xhigh` / `__none__` 未指定）。明细表格在保留原有「Token 入 / 出（含缓存）」列的基础上，新增「推理强度」与「本次花费 (USD)」两列（共 11 列）。详情抽屉展示 `reasoning_effort`、2×2 四格指标卡（`prompt_tokens`、`cached_prompt_tokens` 含命中率、`completion_tokens`、紫色高亮 `cost_usd` 精确 6 位小数）及 `#100005` 说明（附 `remaining_quota_usd` 与 `reset_time`，无 `type` 字段）。
  - **`GroupsPage.tsx`（`data-sb-view="groups"`）**：迁移「用户组列表」表与容量分配卡，按百分比硬隔离，保存走 `PUT /admin/api/group-models`。
  - **`ProvidersPage.tsx`（`data-sb-view="providers"`）**：管理供应商、上游 Key 轮询池与对外模型总容量及美元单价；模型表新增「单价 ($/1M)」列（入 / 出 / 缓三档美元单价），模型编辑抽屉新增「模型单价（USD / 1M Tokens）」三栏输入（`inputPricePerMillion` / `cachedInputPricePerMillion` / `outputPricePerMillion`，`DECIMAL(24,6)`，最多 6 位小数，全 0 表示免费模型）。
  - **`UsersKeysPage.tsx`（`data-sb-view="users-keys"`）**：全面升级为「美元花费额度（USD，基准 `$1.00`）」；周期 `5h` / `1w` / `1m`，`quotaLimit = null` 为不限；请求前仅校验剩余额度 `> $0`（允许最后一笔轻微超支），结束后按模型供应商三档单价扣减实际花费。`QuotaMeter` 区分三态（正常紫色、接近上限 `>= 85%` 预警、`remaining <= 0` 已耗尽含超支提示与「已用尽 · 403」徽标）及不限态；额度上限 `InputGroup` 单位 `USD`，取消「不限」默认恢复 `$1.00`。
  - **`SettingsPage.tsx`（`data-sb-view="settings"`）**：配置第一层单机 QPS、Grafana Kiosk 嵌入 URL 及运行契约只读清单。
- [ ] **Step 7：API 字段与状态映射收口**
  - 在后端响应边界做一次字段命名适配：DB/Drizzle 列多为 `snake_case`（`quota_limit`、`quota_period`、`supports_cancel`、`total_concurrency`、`total_rpm`、`total_tpm`、`capacity_percent`、`user_concurrency_limit`、`user_queue_limit`、`model_code`、`key_prefix`、`queue_wait_ms`、`exec_duration_ms`、`reject_reason`、`trigger_condition`、`instance_id`、`is_success`），前端内部 Props 推荐统一为 `camelCase`，转换集中在 `api.ts` mapper 中完成（不要在 JSX 中混写一半 `row.quota_limit` 一半 `row.quotaPeriod`）。
  - 检查所有列表与详情的状态渲染三件套：`DispositionBadge` + `ReasonTag`（前缀 `鉴/拒/触/超`）+ `HttpCode`。抽查 5 个关键边界样本：
    - `insufficient_quota`：紫色 `--quota` 徽标 + `sb-http--403-quota`（403）+「不计入限流」；
    - `model_forbidden`：红色 `--rejected` + `sb-http--4xx`（403）；
    - `invalid_key`：`error.code` 语义为 `invalid_api_key`，HTTP 401 红徽标 + 「鉴」前缀；
    - `redis_unavailable`：`.sb-http--503` 实色红边粗体 +「Fail-Closed」文字，`outcome_class = failed`；
    - `exec_timeout`：琥珀 `--timeout` + `504` 徽标，且 `rejectReason` 为空时详情正确显示 `error.code = execution_timeout`。
- [ ] **Step 8：生产构建、Fastify 托管与端到端验收**
  - 在 `web/` 执行 `npx tsc --noEmit`（或 `npm run build` 内串 `tsc`）与 `npm run build`，确保无 TS 类型错误、产物生成在 `web/dist`。
  - 后端注册 `@fastify/static` 指向 `web/dist` 后验证：
    1. 访问 `http://<host>:3000/` 返回 SPA HTML，刷新 `/?view=records` 仍返回正常页面而非 404；
    2. `/admin/api/*` 未认证时返回 JSON `401` 而**不是** HTML `index.html`，前端弹窗输入 token 后探针验证成功并重载页面数据；
    3. `/v1/chat/completions` SSE 与 `/metrics` 不受静态 fallback 干扰；
    4. 5 个响应式断点（1200 / 1120 / 1024 / 900 / 540px）逐一用浏览器 DevTools 宽度验收，TopNav 1120px 双行无重叠、容量行 900px 单列、KV 540px 上下排列；
    5. Grafana 三态（loading / loaded / error）与主题 `?theme=light|dark` 切换同步正常；
    6. 限流大盘 5s 轮询在手动暂停、切走标签页（`document.hidden`）、切到其他主视图时均正确停止网络请求，恢复可见且无手动暂停时立即补拉一次；
    7. 键盘 Tab / Shift+Tab / Escape 遍历 Dialog、ConfirmDialog、Drawer、Select、Tabs、Tooltip、Switch 无焦点逃逸、关闭后焦点归还触发按钮；
    8. `prefers-reduced-motion: reduce` 模拟开启后 spinner、shimmer、Drawer/进度条过渡全部停止；
    9. 零构建原型 `ui/index.html` 仍能通过 `file://` 直接双击打开且不受 `web/` 工程改动影响（回归验证 `tailwind.theme.css` 没有被误 import 进 `ui/shoebill-ui.css`）。
