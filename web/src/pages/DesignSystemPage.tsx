import * as React from 'react';
import { Info, Layers, Palette, ShieldAlert } from 'lucide-react';
import type { Disposition, RejectReason } from '@/api/types';
import { ERROR_CODE_DICTIONARY } from '@/api/errorCodes';
import { cn } from '@/lib/cn';
import { Badge, StatusDot } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardBody, CardHeader, CardTitle } from '@/components/ui/card';
import { Input, InputGroup } from '@/components/ui/input';
import { Select } from '@/components/ui/select';
import { Switch } from '@/components/ui/switch';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { Tooltip } from '@/components/ui/tooltip';
import { ConcurrencyGauge } from '@/components/domain/ConcurrencyGauge';
import { DispositionBadge, ReasonTag } from '@/components/domain/DispositionBadge';
import { HttpCodeBadge } from '@/components/domain/HttpCodeBadge';
import { QuotaMeter } from '@/components/domain/QuotaMeter';

const SURFACE_TOKENS = [
  { name: 'canvas', cssVar: '--sb-bg-canvas', cls: 'bg-canvas', hex: '#F7F8FA / #0B0D11', swatchCls: 'bg-canvas' },
  { name: 'surface', cssVar: '--sb-bg-surface', cls: 'bg-surface', hex: '#FFFFFF / #12151B', swatchCls: 'bg-surface' },
  { name: 'subtle', cssVar: '--sb-bg-subtle', cls: 'bg-subtle', hex: '#F1F3F6 / #191D26', swatchCls: 'bg-subtle' },
  { name: 'hover', cssVar: '--sb-bg-hover', cls: 'bg-hover', hex: '#ECEFF4 / #202633', swatchCls: 'bg-hover' },
  { name: 'header', cssVar: '--sb-bg-header', cls: 'bg-header', hex: 'rgba(255,255,255,.88)', swatchCls: 'bg-header' },
  { name: 'elevated', cssVar: '--sb-bg-elevated', cls: 'bg-elevated', hex: '#FFFFFF / #171B24', swatchCls: 'bg-elevated' },
];

const BORDER_TOKENS = [
  { name: 'subtle', cssVar: '--sb-border-subtle', cls: 'border-border-subtle', hex: '#EAEEF4 / #1E2330', boxCls: 'border-border-subtle' },
  { name: 'default', cssVar: '--sb-border-default', cls: 'border-border', hex: '#DDE3EC / #282F3F', boxCls: 'border-border' },
  { name: 'strong', cssVar: '--sb-border-strong', cls: 'border-border-strong', hex: '#C5CFDD / #3B455B', boxCls: 'border-border-strong' },
];

const INK_TOKENS = [
  { name: 'primary', cssVar: '--sb-text-primary', cls: 'text-ink', hex: '#0F172A / #F1F5F9', textCls: 'text-ink' },
  { name: 'secondary', cssVar: '--sb-text-secondary', cls: 'text-ink-secondary', hex: '#475569 / #94A3B8', textCls: 'text-ink-secondary' },
  { name: 'muted', cssVar: '--sb-text-muted', cls: 'text-ink-muted', hex: '#7B8798 / #64748B', textCls: 'text-ink-muted' },
  { name: 'inverse', cssVar: '--sb-text-inverse', cls: 'text-ink-inverse', hex: '#FFFFFF / #0B0D11', textCls: 'text-ink-inverse', darkBg: true },
];

const SEMANTIC_TOKENS = [
  {
    name: 'success',
    hex: '#059669',
    usage: '直接放行、健康启用、factor = 1.0、supports_cancel = true',
    badgeVariant: 'success' as const,
    dotTone: 'success' as const,
    baseBg: 'bg-success',
    softBg: 'bg-success-soft',
    borderBox: 'border-success-border',
    textOnSoft: 'text-success-text',
  },
  {
    name: 'queued',
    hex: '#0284C7',
    usage: '排队后放行、排队中、信息提示（info）',
    badgeVariant: 'queued' as const,
    dotTone: 'queued' as const,
    baseBg: 'bg-queued',
    softBg: 'bg-queued-soft',
    borderBox: 'border-queued-border',
    textOnSoft: 'text-queued-text',
  },
  {
    name: 'warning',
    hex: '#D97706',
    usage: '上游 429 降容斜纹、504 exec_timeout、supports_cancel=false',
    badgeVariant: 'warning' as const,
    dotTone: 'warning' as const,
    baseBg: 'bg-warning',
    softBg: 'bg-warning-soft',
    borderBox: 'border-warning-border',
    textOnSoft: 'text-warning-text',
  },
  {
    name: 'danger',
    hex: '#DC2626',
    usage: '网关 429 限流、401/403 权限拒绝、404、502、503 Fail-Closed、降容触底',
    badgeVariant: 'danger' as const,
    dotTone: 'danger' as const,
    baseBg: 'bg-danger',
    softBg: 'bg-danger-soft',
    borderBox: 'border-danger-border',
    textOnSoft: 'text-danger-text',
  },
  {
    name: 'quota',
    hex: '#7C3AED',
    usage: '专用于额度池 Meter、额度 KPI 与 403 insufficient_quota (#100005)',
    badgeVariant: 'quota' as const,
    dotTone: 'quota' as const,
    baseBg: 'bg-quota',
    softBg: 'bg-quota-soft',
    borderBox: 'border-quota-border',
    textOnSoft: 'text-quota-text',
  },
  {
    name: 'neutral',
    hex: '#475569',
    usage: '调用方取消、停用/禁用、不限（null）、未分配容量、轮询暂停',
    badgeVariant: 'neutral' as const,
    dotTone: 'neutral' as const,
    baseBg: 'bg-neutral',
    softBg: 'bg-neutral-soft',
    borderBox: 'border-neutral-border',
    textOnSoft: 'text-neutral-text',
  },
];

const SERIES_TOKENS = [
  { index: 1, light: '#2563EB', dark: '#3B82F6', cls: 'bg-series-1' },
  { index: 2, light: '#0EA5E9', dark: '#38BDF8', cls: 'bg-series-2' },
  { index: 3, light: '#10B981', dark: '#34D399', cls: 'bg-series-3' },
  { index: 4, light: '#8B5CF6', dark: '#A78BFA', cls: 'bg-series-4' },
  { index: 5, light: '#F59E0B', dark: '#FBBF24', cls: 'bg-series-5' },
  { index: 6, light: '#64748B', dark: '#94A3B8', cls: 'bg-series-6' },
];

const BUTTON_VARIANTS = [
  { variant: 'primary' as const, label: 'Primary' },
  { variant: 'secondary' as const, label: 'Secondary' },
  { variant: 'ghost' as const, label: 'Ghost' },
  { variant: 'danger' as const, label: 'Danger' },
  { variant: 'danger-soft' as const, label: 'Danger Soft' },
];

const BADGE_VARIANTS = [
  'default',
  'success',
  'queued',
  'warning',
  'danger',
  'quota',
  'neutral',
  'accent',
  'outline',
] as const;

const DOT_TONES = ['success', 'queued', 'warning', 'danger', 'quota', 'neutral'] as const;

const DISPOSITIONS: Disposition[] = [
  'direct_allow',
  'queued_allow',
  'rejected',
  'exec_timeout',
  'caller_cancelled',
];

export function DesignSystemPage() {
  const [rpmValue, setRpmValue] = React.useState<number | null>(1200);
  const [tpmValue, setTpmValue] = React.useState<number | null>(null);
  const [sampleSelect, setSampleSelect] = React.useState<string>('5m');
  const [switchEnabled, setSwitchEnabled] = React.useState(true);
  const [switchCancel, setSwitchCancel] = React.useState(false);

  return (
    <div className="space-y-4">
      <section className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-[20px] font-semibold tracking-tight text-ink">设计规范与组件资产</h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            Minimalist Precision Ops Console v0.4 · 单一事实源 ui/tokens.css + Tailwind v4
          </p>
        </div>
        <Badge variant="accent" className="h-[26px] px-2.5">
          非业务主导航辅助视图
        </Badge>
      </section>

      <Tabs defaultValue="tokens" className="space-y-4">
        <TabsList>
          <TabsTrigger value="tokens">Tokens &amp; 语义色板</TabsTrigger>
          <TabsTrigger value="primitives">Layer 1 基础原语</TabsTrigger>
          <TabsTrigger value="domain">Layer 2 领域与 503/降容态</TabsTrigger>
        </TabsList>

        <TabsContent value="tokens" className="space-y-4 outline-none">
          <Card>
            <CardHeader>
              <div className="flex items-center gap-2">
                <Palette className="h-4 w-4 text-ink-secondary" aria-hidden="true" />
                <CardTitle>Surface / Border / Ink 基础层级</CardTitle>
              </div>
              <Badge size="sm" mono>
                border-first · 1px 分隔
              </Badge>
            </CardHeader>
            <CardBody className="space-y-5">
              <div>
                <div className="mb-2 text-xs font-semibold text-ink-secondary">Surface 表面（浅色 / 深色）</div>
                <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-3">
                  {SURFACE_TOKENS.map((t) => (
                    <div key={t.name} className="rounded-md border border-border bg-canvas p-2.5">
                      <div
                        className={cn('h-12 rounded-sm border border-border-subtle shadow-sm', t.swatchCls)}
                      />
                      <div className="mt-2 flex items-center justify-between gap-2 text-xs">
                        <span className="font-semibold text-ink">{t.name}</span>
                        <code className="sb-tabular-mono text-2xs text-ink-secondary">{t.cls}</code>
                      </div>
                      <div className="sb-tabular-mono mt-1 text-2xs text-ink-muted">
                        {t.cssVar} · {t.hex}
                      </div>
                    </div>
                  ))}
                </div>
              </div>

              <div>
                <div className="mb-2 text-xs font-semibold text-ink-secondary">Border 边框</div>
                <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
                  {BORDER_TOKENS.map((t) => (
                    <div
                      key={t.name}
                      className={cn('rounded-md border bg-surface p-3', t.boxCls)}
                    >
                      <div className="flex items-center justify-between text-xs">
                        <span className="font-semibold text-ink">{t.name}</span>
                        <code className="sb-tabular-mono text-2xs text-ink-secondary">{t.cls}</code>
                      </div>
                      <div className="sb-tabular-mono mt-1 text-2xs text-ink-muted">
                        {t.cssVar} · {t.hex}
                      </div>
                    </div>
                  ))}
                </div>
              </div>

              <div>
                <div className="mb-2 text-xs font-semibold text-ink-secondary">Ink 文字</div>
                <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-4">
                  {INK_TOKENS.map((t) => (
                    <div
                      key={t.name}
                      className={cn(
                        'rounded-md border border-border-subtle p-3',
                        t.darkBg ? 'bg-[#0F172A]' : 'bg-surface',
                      )}
                    >
                      <div className={cn('text-sm font-semibold', t.textCls)}>网关容量治理 Aa 0123</div>
                      <div
                        className={cn(
                          'sb-tabular-mono mt-1 text-2xs',
                          t.darkBg ? 'text-slate-300' : 'text-ink-muted',
                        )}
                      >
                        {t.cls} · {t.hex}
                      </div>
                    </div>
                  ))}
                </div>
              </div>
            </CardBody>
          </Card>

          <Card>
            <CardHeader>
              <CardTitle>6 大语义色（四级变量严格成组）</CardTitle>
              <span className="sb-tabular-mono text-2xs text-ink-muted">
                --sb-&lt;name&gt; / -soft / -border / -text
              </span>
            </CardHeader>
            <CardBody className="space-y-3">
              <div className="grid grid-cols-1 gap-3 md:grid-cols-2 lg:grid-cols-3">
                {SEMANTIC_TOKENS.map((s) => (
                  <div
                    key={s.name}
                    className={cn(
                      'rounded-lg border p-3.5',
                      s.name === 'quota'
                        ? 'border-quota bg-quota-soft/50 ring-1 ring-quota/30'
                        : 'border-border bg-surface',
                    )}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <div className="flex items-center gap-2">
                        <span className={cn('h-5 w-5 rounded-xs', s.baseBg)} />
                        <span className="text-sm font-semibold text-ink">{s.name}</span>
                        <StatusDot tone={s.dotTone} />
                      </div>
                      <code className="sb-tabular-mono text-2xs font-semibold text-ink-secondary">
                        {s.hex}
                      </code>
                    </div>

                    <div className="mt-3 grid grid-cols-4 gap-1.5">
                      <div className={cn('h-8 rounded-xs', s.baseBg)} title={`--sb-${s.name}`} />
                      <div
                        className={cn('h-8 rounded-xs border border-border-subtle', s.softBg)}
                        title={`--sb-${s.name}-soft`}
                      />
                      <div
                        className={cn('h-8 rounded-xs border-2', s.borderBox)}
                        title={`--sb-${s.name}-border`}
                      />
                      <div
                        className={cn(
                          'flex h-8 items-center justify-center rounded-xs text-xs font-bold',
                          s.softBg,
                          s.textOnSoft,
                        )}
                        title={`--sb-${s.name}-text`}
                      >
                        Aa
                      </div>
                    </div>

                    <div className="mt-2.5 flex flex-wrap items-center justify-between gap-2">
                      <Badge variant={s.badgeVariant} size="sm" mono>
                        {s.name}
                      </Badge>
                      <span className="sb-tabular-mono text-2xs text-ink-muted">
                        bg-{s.name}-soft · text-{s.name}-text
                      </span>
                    </div>
                    <p className="mt-2 text-xs leading-relaxed text-ink-secondary">{s.usage}</p>
                  </div>
                ))}
              </div>

              <div className="flex items-start gap-2.5 rounded-lg border border-quota-border bg-quota-soft px-3.5 py-3 text-xs text-quota-text">
                <ShieldAlert className="mt-0.5 h-4 w-4 shrink-0 text-quota" aria-hidden="true" />
                <div className="space-y-1">
                  <div className="font-semibold">
                    Quota 紫 #7C3AED 严格隔离于限流告警：仅用于额度池与 HTTP 403 #100005（insufficient_quota）
                  </div>
                  <p className="leading-relaxed">
                    额度不足属于「本周期预算花完」，不进队列、不计触发限流、从 PRD 成功率分母剔除；严禁渲染为 danger
                    红或混入 429 限流统计。反之，403 #100004（model_forbidden 权限不足）必须使用{' '}
                    <Badge variant="danger" size="sm" mono>
                      danger 红
                    </Badge>{' '}
                    而非 quota 紫。
                  </p>
                </div>
              </div>
            </CardBody>
          </Card>

          <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
            <Card>
              <CardHeader>
                <CardTitle>Group 序列色 series-1..6</CardTitle>
                <Badge size="sm" mono>
                  (index % 6) + 1 循环
                </Badge>
              </CardHeader>
              <CardBody>
                <div className="grid grid-cols-2 gap-3 sm:grid-cols-3">
                  {SERIES_TOKENS.map((s) => (
                    <div key={s.index} className="rounded-md border border-border-subtle p-2.5">
                      <div className={cn('h-10 rounded-xs', s.cls)} />
                      <div className="mt-2 flex items-center justify-between text-xs">
                        <span className="font-medium text-ink">组序列 {s.index}</span>
                        <code className="sb-tabular-mono text-2xs text-ink-secondary">{s.cls}</code>
                      </div>
                      <div className="sb-tabular-mono mt-1 text-2xs text-ink-muted">
                        {s.light} / {s.dark}
                      </div>
                    </div>
                  ))}
                </div>
                <p className="mt-3 text-xs text-ink-muted">
                  超过 6 个组时循环取模或合并「其他」，图例必须同时附带组名文字，不可只靠颜色辨认。
                </p>
              </CardBody>
            </Card>

            <Card>
              <CardHeader>
                <CardTitle>斜纹纹理 Token</CardTitle>
                <span className="sb-tabular-mono text-2xs text-ink-muted">
                  仅定义于 tokens.css · -45deg 8px 周期
                </span>
              </CardHeader>
              <CardBody className="space-y-3">
                <div className="rounded-md border border-warning-border bg-surface p-3">
                  <div className="bg-hatch-warning h-14 w-full rounded-xs border border-warning-border bg-subtle" />
                  <div className="mt-2 flex items-center justify-between text-xs">
                    <span className="font-semibold text-ink">降容冻结区斜纹（ConcurrencyGauge）</span>
                    <Badge variant="warning" size="sm" mono>
                      bg-hatch-warning
                    </Badge>
                  </div>
                  <p className="sb-tabular-mono mt-1 text-2xs text-ink-muted">
                    background-image: var(--sb-hatch-warning)
                  </p>
                </div>
                <div className="rounded-md border border-border bg-surface p-3">
                  <div className="bg-hatch-unalloc h-14 w-full rounded-xs border border-border-strong bg-subtle" />
                  <div className="mt-2 flex items-center justify-between text-xs">
                    <span className="font-semibold text-ink">未分配容量余量斜纹（容量分配条）</span>
                    <Badge variant="neutral" size="sm" mono>
                      bg-hatch-unalloc
                    </Badge>
                  </div>
                  <p className="sb-tabular-mono mt-1 text-2xs text-ink-muted">
                    background-image: var(--sb-hatch-unalloc)
                  </p>
                </div>
              </CardBody>
            </Card>
          </div>
        </TabsContent>

        <TabsContent value="primitives" className="space-y-4 outline-none">
          <Card>
            <CardHeader>
              <CardTitle>Button（5 变体 · 3 尺寸 · loading 态）</CardTitle>
              <Badge size="sm" mono>
                button.tsx
              </Badge>
            </CardHeader>
            <CardBody className="space-y-4">
              <div className="flex flex-wrap items-center gap-3">
                {BUTTON_VARIANTS.map((b) => (
                  <Button key={b.variant} variant={b.variant}>
                    {b.label}
                  </Button>
                ))}
              </div>
              <div className="flex flex-wrap items-center gap-3 border-t border-border-subtle pt-4">
                <Button variant="primary" loading>
                  保存中…
                </Button>
                <Button variant="secondary" loading>
                  加载配置
                </Button>
                <Button variant="danger-soft" loading>
                  降容生效中
                </Button>
                <span className="h-5 w-px bg-border" />
                <Button variant="primary" size="sm">
                  小号 sm (26px)
                </Button>
                <Button variant="secondary" size="md">
                  中号 md (32px)
                </Button>
                <Button variant="secondary" size="lg">
                  大号 lg (36px)
                </Button>
                <Button variant="secondary" disabled>
                  禁用 Disabled
                </Button>
              </div>
            </CardBody>
          </Card>

          <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
            <Card>
              <CardHeader>
                <CardTitle>Badge（9 变体）与 StatusDot</CardTitle>
                <Badge size="sm" mono>
                  badge.tsx
                </Badge>
              </CardHeader>
              <CardBody className="space-y-4">
                <div className="flex flex-wrap items-center gap-2">
                  {BADGE_VARIANTS.map((v) => (
                    <Badge key={v} variant={v}>
                      {v}
                    </Badge>
                  ))}
                </div>
                <div className="flex flex-wrap items-center gap-2">
                  {BADGE_VARIANTS.map((v) => (
                    <Badge key={v} variant={v} size="sm" mono>
                      #{v}
                    </Badge>
                  ))}
                </div>
                <div className="flex flex-wrap items-center gap-4 border-t border-border-subtle pt-3">
                  {DOT_TONES.map((tone) => (
                    <span
                      key={tone}
                      className="inline-flex items-center gap-1.5 text-xs text-ink-secondary"
                    >
                      <StatusDot tone={tone} />
                      <span>{tone}</span>
                    </span>
                  ))}
                  <span className="inline-flex items-center gap-1.5 text-xs text-ink-secondary">
                    <StatusDot tone="success" pulse />
                    <span>pulse</span>
                  </span>
                </div>
              </CardBody>
            </Card>

            <Card>
              <CardHeader>
                <CardTitle>Select / Switch / Tooltip 交互</CardTitle>
                <Badge size="sm" mono>
                  Radix 原语
                </Badge>
              </CardHeader>
              <CardBody className="space-y-4">
                <div className="flex flex-wrap items-center gap-4">
                  <div className="flex items-center gap-2">
                    <span className="text-xs text-ink-secondary">窗口:</span>
                    <Select
                      value={sampleSelect}
                      onValueChange={setSampleSelect}
                      className="min-w-[150px]"
                      ariaLabel="示例时间窗口"
                      options={[
                        { value: '5m', label: '最近 5 分钟' },
                        { value: '1h', label: '最近 1 小时' },
                        { value: '24h', label: '最近 24 小时' },
                        { value: 'custom', label: '自定义（禁用项演示）', disabled: true },
                      ]}
                    />
                  </div>
                  <Tooltip content="用于非阻断式补充说明，不承载关键必填信息">
                    <Button variant="ghost" size="sm">
                      悬停查看 Tooltip
                    </Button>
                  </Tooltip>
                </div>

                <div className="space-y-3 border-t border-border-subtle pt-3">
                  <div className="flex items-center justify-between gap-3 rounded-md border border-border-subtle px-3 py-2.5">
                    <div>
                      <div className="text-xs font-medium text-ink">启用模型容量隔离</div>
                      <div className="text-2xs text-ink-muted">checked = {String(switchEnabled)}</div>
                    </div>
                    <Switch
                      checked={switchEnabled}
                      onCheckedChange={setSwitchEnabled}
                      ariaLabel="启用模型容量隔离示例开关"
                    />
                  </div>
                  <div className="flex items-center justify-between gap-3 rounded-md border border-border-subtle px-3 py-2.5">
                    <div>
                      <div className="text-xs font-medium text-ink">supports_cancel</div>
                      <div className="text-2xs text-ink-muted">
                        {switchCancel ? 'true（支持上游取消）' : 'false（断开后后台续读）'}
                      </div>
                    </div>
                    <Switch
                      checked={switchCancel}
                      onCheckedChange={setSwitchCancel}
                      ariaLabel="supports_cancel 示例开关"
                    />
                  </div>
                  <div className="flex items-center justify-between gap-3 rounded-md border border-border-subtle px-3 py-2.5 opacity-60">
                    <span className="text-xs text-ink-secondary">禁用态 Switch</span>
                    <Switch checked disabled onCheckedChange={() => undefined} ariaLabel="禁用态开关" />
                  </div>
                </div>
              </CardBody>
            </Card>
          </div>

          <Card>
            <CardHeader>
              <CardTitle>Input / InputGroup（含内置 UnlimitedToggle）</CardTitle>
              <Badge size="sm" mono>
                input.tsx
              </Badge>
            </CardHeader>
            <CardBody className="space-y-4">
              <div className="grid grid-cols-1 gap-4 md:grid-cols-3">
                <div className="space-y-1.5">
                  <label className="text-xs font-medium text-ink">基础 Input（mono）</label>
                  <Input mono defaultValue="claude-sonnet-4" placeholder="输入模型编码" />
                  <p className="text-2xs text-ink-muted">默认 32px 高、border-border、focus 时 accent 描边</p>
                </div>
                <div className="space-y-1.5">
                  <label className="text-xs font-medium text-ink">错误态 Input（invalid）</label>
                  <Input mono invalid defaultValue="ftp://invalid" aria-label="错误态 URL 示例" />
                  <p className="text-2xs font-medium text-danger-text">映射 aria-invalid 与 danger 边框</p>
                </div>
                <div className="space-y-1.5">
                  <label className="text-xs font-medium text-ink">禁用态 Input</label>
                  <Input defaultValue="gw-local-1（只读实例字段）" disabled />
                  <p className="text-2xs text-ink-muted">disabled:bg-subtle + text-ink-muted</p>
                </div>
              </div>

              <div className="grid grid-cols-1 gap-4 border-t border-border-subtle pt-4 md:grid-cols-3">
                <div className="space-y-1.5">
                  <label className="text-xs font-medium text-ink">InputGroup（不带不限开关）</label>
                  <InputGroup value={rpmValue} onChange={setRpmValue} unit="RPM" min={1} />
                  <p className="text-2xs text-ink-muted">
                    当前值 <code className="sb-tabular-mono text-ink">{String(rpmValue)}</code> · 用于并发 / 单机
                    QPS 等禁止 null 的字段
                  </p>
                </div>
                <div className="space-y-1.5">
                  <label className="text-xs font-medium text-ink">
                    InputGroup + UnlimitedToggle（点击右侧「不限」）
                  </label>
                  <InputGroup
                    value={tpmValue}
                    onChange={setTpmValue}
                    unit="TPM"
                    min={1000}
                    allowUnlimited
                  />
                  <p className="text-2xs text-ink-muted">
                    组内右端按钮 <code className="sb-tabular-mono text-ink">aria-pressed</code> 即
                    UnlimitedToggle；开启时输入框禁用并显示「不限」，关闭恢复前值。
                  </p>
                </div>
                <div className="space-y-1.5">
                  <label className="text-xs font-medium text-ink">InputGroup 越界错误态</label>
                  <InputGroup value={0} onChange={() => undefined} unit="条" min={1} invalid />
                  <p className="text-2xs text-ink-muted">非法数值触发 invalid 红框，阻止提交并给出提示</p>
                </div>
              </div>
            </CardBody>
          </Card>
        </TabsContent>

        <TabsContent value="domain" className="space-y-4 outline-none">
          <Card>
            <CardHeader>
              <div className="flex items-center gap-2">
                <Layers className="h-4 w-4 text-ink-secondary" aria-hidden="true" />
                <CardTitle>ConcurrencyGauge：正常 / ×0.80 降容 / ×0.50 降容触底</CardTitle>
              </div>
              <Badge size="sm" mono>
                降容仅作用于并发，不缩放 RPM/TPM
              </Badge>
            </CardHeader>
            <CardBody className="grid grid-cols-1 gap-4 lg:grid-cols-3">
              <div className="space-y-3 rounded-lg border border-border-subtle bg-subtle/50 p-4">
                <Badge variant="success" size="sm">
                  状态 1 · 正常无降容
                </Badge>
                <ConcurrencyGauge
                  modelCode="claude-sonnet-4"
                  activeConc={42}
                  availableConc={100}
                  configuredConc={100}
                  backoffFactor="1.00"
                  queuedCount={0}
                />
                <p className="text-2xs text-ink-muted">
                  factor ≥ 1：绿色「正常 100%」Badge，可用并发等于配置并发 100。
                </p>
              </div>

              <div className="space-y-3 rounded-lg border border-warning-border bg-warning-soft/30 p-4">
                <Badge variant="warning" size="sm">
                  状态 2 · ×0.80 降容中
                </Badge>
                <ConcurrencyGauge
                  modelCode="gpt-5.2-pro"
                  activeConc={58}
                  availableConc={80}
                  configuredConc={100}
                  backoffFactor="0.80"
                  backoffRecoverHint="60s 无上游 429 后每分钟 +0.10 回升"
                  queuedCount={12}
                />
                <p className="text-2xs text-ink-muted">
                  0.5 &lt; factor &lt; 1：琥珀「降容中」Badge，右侧 20% 区域渲染{' '}
                  <code className="sb-tabular-mono">--sb-hatch-warning</code> 斜纹冻结容量。
                </p>
              </div>

              <div className="space-y-3 rounded-lg border border-danger-border bg-danger-soft/30 p-4">
                <Badge variant="danger" size="sm">
                  状态 3 · ×0.50 降容触底
                </Badge>
                <ConcurrencyGauge
                  modelCode="gemini-3-pro"
                  activeConc={52}
                  availableConc={50}
                  configuredConc={100}
                  backoffFactor="0.50"
                  backoffRecoverHint="已触底 50%，超配在途请求消化中"
                  queuedCount={34}
                />
                <p className="text-2xs text-ink-muted">
                  factor ≤ 0.5：红色「降容触底」Badge，占用超出当前可用并发时占用条转 warning 色。
                </p>
              </div>
            </CardBody>
          </Card>

          <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
            <Card>
              <CardHeader>
                <CardTitle>QuotaMeter（额度专用紫）</CardTitle>
                <Badge variant="quota" size="sm" mono>
                  #100005 · 403
                </Badge>
              </CardHeader>
              <CardBody className="space-y-4">
                <div className="space-y-1.5">
                  <div className="text-xs font-medium text-ink">正常额度消耗（42%）</div>
                  <QuotaMeter used={0.42} limit={1} nextResetTime="2026-12-30 00:00:00" />
                </div>
                <div className="space-y-1.5 border-t border-border-subtle pt-3">
                  <div className="text-xs font-medium text-ink">接近上限预警（89% 且剩余 &gt; $0）</div>
                  <QuotaMeter used={0.89} limit={1} nextResetTime="2026-12-30 00:00:00" />
                </div>
                <div className="space-y-1.5 border-t border-border-subtle pt-3">
                  <div className="text-xs font-medium text-ink">超额耗尽（remaining ≤ $0 → 403 #100005）</div>
                  <QuotaMeter used={1.00245} limit={1} nextResetTime="2026-12-30 00:00:00" />
                </div>
                <div className="space-y-1.5 border-t border-border-subtle pt-3">
                  <div className="text-xs font-medium text-ink">不限额度（limit = null）</div>
                  <QuotaMeter used={12.58234} limit={null} />
                </div>
              </CardBody>
            </Card>

            <Card>
              <CardHeader>
                <CardTitle>HttpCodeBadge：503 与 403 色彩语义对照</CardTitle>
                <Badge size="sm" mono>
                  HttpCodeBadge.tsx
                </Badge>
              </CardHeader>
              <CardBody className="space-y-3.5">
                <div className="flex flex-wrap items-center gap-2.5 rounded-md border border-danger bg-danger-soft/40 p-3">
                  <HttpCodeBadge status={503} />
                  <span className="text-xs font-medium text-ink">
                    503 Fail-Closed：1px solid danger（border-danger 实色红边 + font-bold）
                  </span>
                </div>
                <div className="flex flex-wrap items-center gap-2.5 rounded-md border border-quota-border bg-quota-soft/60 p-3">
                  <HttpCodeBadge status={403} rejectReason="insufficient_quota" />
                  <span className="text-xs font-medium text-quota-text">
                    403 #100005 额度不足：quota 紫（border-quota-border + bg-quota-soft）
                  </span>
                </div>
                <div className="flex flex-wrap items-center gap-2.5 rounded-md border border-border-subtle bg-subtle p-3">
                  <HttpCodeBadge status={403} rejectReason="model_forbidden" />
                  <span className="text-xs font-medium text-danger-text">
                    403 #100004 无模型权限：danger 红（border-danger-border），绝不染紫
                  </span>
                </div>
                <div className="flex flex-wrap items-center gap-2 pt-1">
                  <HttpCodeBadge status={200} />
                  <HttpCodeBadge status={429} rejectReason="service_rate_limit" />
                  <HttpCodeBadge status={429} rejectReason="upstream_429" />
                  <HttpCodeBadge status={504} />
                  <HttpCodeBadge status={499} />
                  <HttpCodeBadge status={500} />
                </div>
                <p className="text-2xs text-ink-muted">
                  注意：503 边框宽度继承基础类 <code className="sb-tabular-mono">border</code> 即 1px，仅边框色升级为实色{' '}
                  <code className="sb-tabular-mono">--sb-danger</code> 并加粗（非 2px）。
                </p>
              </CardBody>
            </Card>
          </div>

          <Card>
            <CardHeader>
              <CardTitle>DispositionBadge 与 ReasonTag</CardTitle>
              <Badge size="sm" mono>
                内部英文枚举 · 落库与指标口径
              </Badge>
            </CardHeader>
            <CardBody className="space-y-3">
              <div className="grid grid-cols-1 gap-2.5 md:grid-cols-2 lg:grid-cols-3">
                {DISPOSITIONS.map((d) => (
                  <div
                    key={d}
                    className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-border-subtle px-3 py-2.5"
                  >
                    <DispositionBadge disposition={d} />
                    <code className="sb-tabular-mono text-2xs text-ink-muted">{d}</code>
                  </div>
                ))}
                <div className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-border-subtle px-3 py-2.5">
                  <span className="text-xs text-ink-secondary">无拒绝原因 / 触发条件</span>
                  <ReasonTag rejectReason={null} />
                </div>
              </div>
              <div className="overflow-x-auto">
                <table className="w-full border-collapse text-left">
                  <thead>
                    <tr className="border-b border-border bg-subtle/70 text-2xs text-ink-secondary">
                      <th scope="col" className="px-3 py-2 font-medium">场景</th>
                      <th scope="col" className="px-3 py-2 font-medium">Disposition</th>
                      <th scope="col" className="px-3 py-2 font-medium">ReasonTag（rejectReason + errorCode / triggerCondition）</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-border-subtle text-xs">
                    <tr>
                      <td className="px-3 py-2.5">额度不足拒绝</td>
                      <td className="px-3 py-2.5">
                        <DispositionBadge disposition="rejected" />
                      </td>
                      <td className="px-3 py-2.5">
                        <ReasonTag rejectReason="insufficient_quota" errorCode="100005" />
                      </td>
                    </tr>
                    <tr>
                      <td className="px-3 py-2.5">单机 QPS 超限</td>
                      <td className="px-3 py-2.5">
                        <DispositionBadge disposition="rejected" />
                      </td>
                      <td className="px-3 py-2.5">
                        <ReasonTag rejectReason="service_rate_limit" errorCode="200001" />
                      </td>
                    </tr>
                    <tr>
                      <td className="px-3 py-2.5">排队触发饥饿保护</td>
                      <td className="px-3 py-2.5">
                        <DispositionBadge disposition="queued_allow" />
                      </td>
                      <td className="px-3 py-2.5">
                        <ReasonTag
                          rejectReason={null}
                          triggerCondition="starvation_reserved"
                        />
                      </td>
                    </tr>
                    <tr>
                      <td className="px-3 py-2.5">上游 429 / 组 TPM 触发</td>
                      <td className="px-3 py-2.5">
                        <DispositionBadge disposition="rejected" />
                      </td>
                      <td className="px-3 py-2.5">
                        <ReasonTag
                          rejectReason={'upstream_429' satisfies RejectReason}
                          errorCode="300001"
                          triggerCondition="group_tpm_full"
                        />
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </CardBody>
          </Card>

          <Card className="overflow-hidden">
            <CardHeader>
              <div className="flex items-center gap-2">
                <Info className="h-4 w-4 text-ink-secondary" aria-hidden="true" />
                <CardTitle>全局 6 位数字错误码字典（ERROR_CODE_DICTIONARY）</CardTitle>
              </div>
              <Badge variant="danger" size="sm" mono>
                对外 JSON 严禁包含 type 字段
              </Badge>
            </CardHeader>
            <CardBody className="space-y-3 border-b border-border-subtle">
              <div className="flex flex-wrap items-center gap-2 text-xs text-ink-secondary">
                <span>对外统一结构：</span>
                <code className="sb-tabular-mono rounded-xs border border-border-subtle bg-subtle px-2 py-1 text-ink">
                  {'{"error":{"code":"<6位数字>","message":"<说明>"}}'}
                </code>
              </div>
              <ul className="space-y-1 text-xs text-ink-secondary">
                <li>
                  · 唯一错误码字段为 <code className="sb-tabular-mono font-semibold text-ink">error.code</code>
                  （6 位数字字符串）；内部英文场景标识（如 <code className="sb-tabular-mono">service_rate_limit</code>）仅用于代码分支、日志与指标，<strong className="text-danger-text">严禁写入 error.code</strong>。
                </li>
                <li>
                  · <code className="sb-tabular-mono font-semibold text-quota-text">100005</code> 额外附带{' '}
                  <code className="sb-tabular-mono">remaining_quota_usd</code> 与{' '}
                  <code className="sb-tabular-mono">reset_time</code>；其余错误一律不含扩展字段。
                </li>
                <li>
                  · <code className="sb-tabular-mono font-semibold text-danger-text">500001</code> 固定脱敏载荷：
                  <code className="sb-tabular-mono ml-1 text-2xs text-ink">
                    {'{"error":{"code":"500001","message":"Service temporarily unavailable, please try again later."}}'}
                  </code>
                </li>
              </ul>
            </CardBody>
            <div className="overflow-x-auto">
              <table className="w-full border-collapse text-left">
                <thead>
                  <tr className="border-b border-border bg-subtle/70 text-2xs font-medium text-ink-secondary">
                    <th scope="col" className="px-4 py-2.5">error.code</th>
                    <th scope="col" className="px-4 py-2.5">HTTP</th>
                    <th scope="col" className="px-4 py-2.5">语义标签</th>
                    <th scope="col" className="px-4 py-2.5">对外默认 message</th>
                    <th scope="col" className="px-4 py-2.5 text-right">字典色板</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-border-subtle text-xs">
                  {ERROR_CODE_DICTIONARY.map((entry) => (
                    <tr
                      key={entry.code}
                      className={cn(
                        'transition-colors hover:bg-hover/40',
                        entry.tone === 'quota' && 'bg-quota-soft/30',
                      )}
                    >
                      <td className="px-4 py-2.5">
                        <span className="sb-tabular-mono font-semibold text-ink">#{entry.code}</span>
                      </td>
                      <td className="px-4 py-2.5">
                        <HttpCodeBadge
                          status={entry.httpStatus}
                          rejectReason={
                            entry.code === '100005'
                              ? 'insufficient_quota'
                              : entry.code === '300001'
                                ? 'upstream_429'
                                : undefined
                          }
                        />
                      </td>
                      <td className="px-4 py-2.5 font-medium text-ink">{entry.label}</td>
                      <td className="sb-tabular-mono px-4 py-2.5 text-2xs text-ink-secondary">
                        {entry.defaultMessage}
                      </td>
                      <td className="px-4 py-2.5 text-right">
                        <Badge variant={entry.tone} size="sm" mono>
                          {entry.tone}
                        </Badge>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Card>
        </TabsContent>
      </Tabs>
    </div>
  );
}
