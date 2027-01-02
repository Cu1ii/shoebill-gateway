import * as React from 'react';
import { AlertTriangle, ExternalLink, Pause, Play, RefreshCw } from 'lucide-react';
import { GatewayClientError, gatewayApi } from '@/api/client';
import { TRIGGER_CONDITION_LABEL } from '@/api/errorCodes';
import type { DashboardLiveResponse, ModelConfig, UserGroup } from '@/api/types';
import { cn } from '@/lib/cn';
import { formatUsd } from '@/lib/format';
import { Badge, StatusDot } from '@/components/ui/badge';
import { Card, CardBody, CardHeader, CardTitle } from '@/components/ui/card';
import { Select } from '@/components/ui/select';
import { useToast } from '@/components/ui/toast';
import { ConcurrencyGauge } from '@/components/domain/ConcurrencyGauge';

type TimeWindow = '5m' | '1h' | '6h' | '24h';

export function DashboardPage({
  theme,
  onNavigateRecords,
  onNavigateSettings,
}: {
  theme: 'light' | 'dark';
  onNavigateRecords: (filter: { userId?: number; modelId?: number }) => void;
  onNavigateSettings: () => void;
}) {
  const { pushToast } = useToast();
  const [modelsMeta, setModelsMeta] = React.useState<ModelConfig[]>([]);
  const [groupsMeta, setGroupsMeta] = React.useState<UserGroup[]>([]);
  const [selectedModelId, setSelectedModelId] = React.useState<string>('all');
  const [selectedGroupId, setSelectedGroupId] = React.useState<string>('all');
  const [timeWindow, setTimeWindow] = React.useState<TimeWindow>('1h');
  const [paused, setPaused] = React.useState(false);
  const [countdown, setCountdown] = React.useState(5);
  const [refreshing, setRefreshing] = React.useState(false);
  const [live, setLive] = React.useState<DashboardLiveResponse | null>(null);

  const loadMeta = React.useCallback(async () => {
    try {
      const [mList, gList] = await Promise.all([gatewayApi.getModels(), gatewayApi.getGroups()]);
      setModelsMeta(mList);
      setGroupsMeta(gList);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      pushToast({
        tone: 'danger',
        title: '加载筛选元数据失败',
        detail: err instanceof Error ? err.message : '请求异常',
      });
    }
  }, [pushToast]);

  const loadLive = React.useCallback(async () => {
    setRefreshing(true);
    try {
      const data = await gatewayApi.getDashboardLive({
        modelId: selectedModelId === 'all' ? undefined : Number(selectedModelId),
        groupId: selectedGroupId === 'all' ? undefined : Number(selectedGroupId),
        window: timeWindow,
      });
      setLive(data);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      pushToast({
        tone: 'danger',
        title: '加载大盘数据失败',
        detail: err instanceof Error ? err.message : '请求异常',
      });
    } finally {
      setRefreshing(false);
    }
  }, [selectedModelId, selectedGroupId, timeWindow, pushToast]);

  React.useEffect(() => {
    void loadMeta();
  }, [loadMeta]);

  React.useEffect(() => {
    void loadLive();
    setCountdown(5);
  }, [loadLive]);

  React.useEffect(() => {
    if (paused) return;
    const timer = window.setInterval(() => {
      setCountdown((prev) => {
        if (prev <= 1) {
          void loadLive();
          return 5;
        }
        return prev - 1;
      });
    }, 1000);
    return () => window.clearInterval(timer);
  }, [paused, loadLive]);

  const modelById = React.useMemo(() => {
    const map = new Map<number, ModelConfig>();
    modelsMeta.forEach((m) => map.set(m.id, m));
    return map;
  }, [modelsMeta]);

  const grafanaIframeSrc = React.useMemo(() => {
    const raw = live?.grafanaEmbedUrl?.trim() ?? '';
    if (!raw) return '';
    try {
      const parsed = new URL(raw);
      parsed.searchParams.set('theme', theme);
      return parsed.toString();
    } catch {
      return raw.includes('?') ? `${raw}&theme=${theme}` : `${raw}?theme=${theme}`;
    }
  }, [live?.grafanaEmbedUrl, theme]);

  const yMax = React.useMemo(() => {
    const pts = live?.trend ?? [];
    let rawMax = 0;
    for (const p of pts) {
      rawMax = Math.max(rawMax, p.directAllow, p.queuedAllow, p.upstream429, p.gateway429, p.quota403);
    }
    return Math.max(10, Math.ceil((rawMax * 1.15) / 10) * 10);
  }, [live?.trend]);

  const buildPolyline = (
    selector: (pt: DashboardLiveResponse['trend'][number]) => number,
    maxVal: number,
  ) => {
    const pts = live?.trend ?? [];
    if (pts.length === 0) return '';
    const startX = 44;
    const endX = 708;
    const topY = 20;
    const bottomY = 178;
    return pts
      .map((pt, i) => {
        const x = startX + ((endX - startX) * i) / Math.max(1, pts.length - 1);
        const ratio = Math.min(1, Math.max(0, selector(pt) / maxVal));
        const y = bottomY - ratio * (bottomY - topY);
        return `${x.toFixed(1)},${y.toFixed(1)}`;
      })
      .join(' ');
  };

  return (
    <div className="space-y-4">
      <section className="space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div>
            <h1 className="text-[20px] font-semibold tracking-tight text-ink">限流大盘</h1>
            <p className="mt-0.5 text-sm text-ink-secondary">
              实时并发占用、排队深度与上游 429 自动降容监控
            </p>
          </div>

          <div className="inline-flex h-[32px] items-center gap-2 rounded-lg border border-border bg-surface px-3 text-xs shadow-sm">
            <span className="sb-tabular-mono inline-flex items-center gap-1.5 font-medium text-ink">
              <StatusDot tone={paused ? 'neutral' : 'success'} pulse={!paused} />
              <span>{paused ? '轮询已暂停' : `5s 实时轮询 · ${countdown}s`}</span>
            </span>
            <span className="h-3.5 w-px bg-border" />
            <button
              type="button"
              onClick={() => setPaused((p) => !p)}
              title={paused ? '恢复轮询' : '暂停轮询'}
              aria-label={paused ? '恢复轮询' : '暂停轮询'}
              className="cursor-pointer rounded p-0.5 text-ink-secondary hover:bg-hover hover:text-ink"
            >
              {paused ? <Play className="h-3.5 w-3.5" /> : <Pause className="h-3.5 w-3.5" />}
            </button>
            <button
              type="button"
              onClick={() => {
                setCountdown(5);
                void loadLive();
              }}
              title="立即刷新"
              aria-label="立即刷新"
              className="cursor-pointer rounded p-0.5 text-ink-secondary hover:bg-hover hover:text-ink"
            >
              <RefreshCw className={cn('h-3.5 w-3.5', refreshing && 'animate-spin')} />
            </button>
          </div>
        </div>

        {live?.dependencyDegraded && (
          <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-danger-border bg-danger-soft px-4 py-2.5 text-xs text-danger-text">
            <div className="flex items-center gap-2">
              <AlertTriangle className="h-4 w-4 shrink-0 text-danger" aria-hidden="true" />
              <span className="font-semibold">Fail-Closed 保护已触发</span>
              <span>部分依赖不可用，入口已按 503 (#500001) 安全拒绝新流量以防打穿配额。</span>
            </div>
            <span className="sb-tabular-mono rounded-xs border border-danger bg-surface px-2 py-0.5 font-bold text-danger-text">
              HTTP 503 · #500001
            </span>
          </div>
        )}

        <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-border bg-surface px-3.5 py-2 shadow-sm">
          <div className="flex flex-wrap items-center gap-3">
            <div className="flex items-center gap-1.5">
              <span className="text-xs text-ink-secondary">模型:</span>
              <Select
                size="sm"
                ariaLabel="按模型筛选"
                value={selectedModelId}
                onValueChange={setSelectedModelId}
                className="min-w-[156px]"
                options={[
                  { value: 'all', label: '全部模型' },
                  ...modelsMeta.map((m) => ({
                    value: String(m.id),
                    label: `${m.providerName} · ${m.modelCode}`,
                  })),
                ]}
              />
            </div>

            <div className="flex items-center gap-1.5">
              <span className="text-xs text-ink-secondary">用户组:</span>
              <Select
                size="sm"
                ariaLabel="按用户组筛选"
                value={selectedGroupId}
                onValueChange={setSelectedGroupId}
                className="min-w-[140px]"
                options={[
                  { value: 'all', label: '全部用户组' },
                  ...groupsMeta.map((g) => ({ value: String(g.id), label: g.name })),
                ]}
              />
            </div>

            <span className="h-4 w-px bg-border" />

            <div
              role="group"
              aria-label="趋势时间窗口"
              className="inline-flex items-center rounded-md border border-border bg-subtle p-0.5"
            >
              {(['5m', '1h', '6h', '24h'] as TimeWindow[]).map((win) => (
                <button
                  key={win}
                  type="button"
                  onClick={() => setTimeWindow(win)}
                  className={cn(
                    'sb-tabular-mono cursor-pointer rounded-xs px-2.5 py-0.5 text-xs font-medium transition-colors',
                    timeWindow === win
                      ? 'bg-surface font-semibold text-accent shadow-sm'
                      : 'text-ink-secondary hover:text-ink',
                  )}
                >
                  {win}
                </button>
              ))}
            </div>
          </div>

          <div className="flex items-center gap-2">
            {live && (
              <span className="sb-tabular-mono text-2xs text-ink-muted">
                更新于 {live.updatedTime}
              </span>
            )}
            <Badge variant="success" mono>
              <StatusDot tone="success" />
              <span>{live?.onlineInstances ?? 0} 实例在线</span>
            </Badge>
          </div>
        </div>
      </section>

      <section className="grid grid-cols-1 gap-3.5 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-6">
        <Card className="flex flex-col justify-between p-4">
          <div className="text-xs font-medium text-ink-secondary">总请求量（{timeWindow}）</div>
          <div className="sb-tabular-mono mt-2 text-2xl font-bold tracking-tight text-ink">
            {live ? live.kpis.totalRequests.toLocaleString('en-US') : '—'}
          </div>
          <div className="sb-tabular-mono mt-2 text-2xs text-ink-muted">
            {live?.kpis.requestsPerSecond ?? '—'} req/s · 较上周期{' '}
            <span className="font-semibold text-success-text">{live?.kpis.deltaPercent ?? ''}</span>
          </div>
        </Card>

        <Card className="flex flex-col justify-between p-4">
          <div className="flex items-center justify-between gap-2">
            <span className="text-xs font-medium text-ink-secondary">PRD 成功率</span>
            <Badge variant="success" size="sm" mono>
              SLO ≥ 99%
            </Badge>
          </div>
          <div className="sb-tabular-mono mt-2 text-2xl font-bold tracking-tight text-ink">
            {live?.kpis.prdSuccessRate ?? '—'}
          </div>
          <div className="mt-2 truncate text-2xs text-ink-muted" title="已剔除额度不足 403 / 取消 / 鉴权错">
            已剔除额度不足 403 / 取消 / 鉴权错
          </div>
        </Card>

        <Card className="flex flex-col justify-between p-4">
          <div className="text-xs font-medium text-ink-secondary">触发限流</div>
          <div className="sb-tabular-mono mt-2 text-2xl font-bold tracking-tight text-ink">
            {live ? live.kpis.rateLimitedTotal.toLocaleString('en-US') : '—'}
          </div>
          <div className="mt-2 space-y-1 text-2xs">
            <div className="sb-tabular-mono leading-relaxed text-ink-secondary">
              <span className="mr-1 font-semibold text-ink">网关侧</span>
              排队放行 {live?.kpis.queuedAllowedCount ?? 0} · 超时 {live?.kpis.queueTimeoutCount ?? 0} ·
              QPS {live?.kpis.serviceQpsRejectCount ?? 0}
            </div>
            <div className="sb-tabular-mono flex items-center gap-1.5">
              <span className="font-semibold text-ink">上游侧</span>
              <Badge variant="warning" size="sm" mono>
                上游429 {live?.kpis.upstream429Count ?? 0}
              </Badge>
            </div>
          </div>
        </Card>

        <Card className="flex flex-col justify-between border-t-[3px] border-t-quota bg-gradient-to-b from-quota-soft/70 to-surface p-4">
          <div className="flex items-center justify-between gap-2">
            <span className="text-xs font-semibold text-quota-text">额度不足 (403)</span>
            <Badge variant="quota" size="sm" mono>
              #100005
            </Badge>
          </div>
          <div className="sb-tabular-mono mt-2 text-2xl font-bold tracking-tight text-quota-text">
            {live ? live.kpis.insufficientQuotaCount.toLocaleString('en-US') : '—'}
          </div>
          <div className="mt-2">
            <Badge variant="quota" size="sm">
              不计限流 · 剔除成功率分母
            </Badge>
          </div>
        </Card>

        <Card className="flex flex-col justify-between p-4">
          <div className="text-xs font-medium text-ink-secondary">执行时长 P99</div>
          <div className="sb-tabular-mono mt-2 text-2xl font-bold tracking-tight text-ink">
            {live?.kpis.execP99Seconds ?? '—'}
          </div>
          <div className="sb-tabular-mono mt-2 flex flex-wrap items-center gap-x-1.5 gap-y-0.5 text-2xs text-ink-muted">
            <span>均值 {live?.kpis.execAvgSeconds ?? '—'}</span>
            <span>·</span>
            <span>P95 {live?.kpis.execP95Seconds ?? '—'}</span>
            <span>·</span>
            <span className="whitespace-nowrap font-medium text-warning-text">
              504超时 {live?.kpis.execTimeoutCount ?? 0}
            </span>
          </div>
        </Card>

        <Card className="flex flex-col justify-between p-4">
          <div className="flex items-center justify-between gap-2">
            <span className="text-xs font-medium text-ink-secondary">周期花费 / 缓存</span>
            <Badge variant="accent" size="sm" mono>
              USD
            </Badge>
          </div>
          <div className="sb-tabular-mono mt-2 text-2xl font-bold tracking-tight text-ink">
            {live ? formatUsd(live.kpis.totalCostUsd) : '—'}
          </div>
          <div
            className="sb-tabular-mono mt-2 truncate text-2xs text-ink-muted"
            title={`缓存命中率 ${live?.kpis.cacheHitRate ?? '—'}（命中 ${(live?.kpis.totalCachedPromptTokens ?? 0).toLocaleString('en-US')} / 输入 ${(live?.kpis.totalPromptTokens ?? 0).toLocaleString('en-US')} tokens）`}
          >
            缓存命中 {live?.kpis.cacheHitRate ?? '—'} · {(live?.kpis.totalCachedPromptTokens ?? 0).toLocaleString('en-US')} tok
          </div>
        </Card>
      </section>

      <section className="grid grid-cols-1 gap-4 lg:grid-cols-12">
        <Card className="flex flex-col lg:col-span-7">
          <CardHeader>
            <div className="flex items-center gap-2">
              <CardTitle>Grafana 趋势监控</CardTitle>
              <span className="text-xs text-ink-muted">
                · {grafanaIframeSrc ? 'Grafana Kiosk 只读嵌入' : '本地 PromQL 序列预览'}
              </span>
            </div>
            <div className="flex items-center gap-2">
              <Badge mono size="sm">
                theme={theme}
              </Badge>
              <Badge variant="outline" size="sm">
                只读嵌入
              </Badge>
              {grafanaIframeSrc && (
                <a
                  href={grafanaIframeSrc}
                  target="_blank"
                  rel="noreferrer"
                  title="在新窗口打开 Grafana"
                  className="rounded p-1 text-ink-secondary hover:bg-hover hover:text-ink"
                >
                  <ExternalLink className="h-3.5 w-3.5" />
                </a>
              )}
            </div>
          </CardHeader>

          <CardBody className="flex flex-1 flex-col justify-between">
            {grafanaIframeSrc ? (
              <iframe
                title="Shoebill Grafana 监控"
                src={grafanaIframeSrc}
                className="h-[260px] w-full rounded-md border border-border bg-subtle"
              />
            ) : (
              <>
                <div className="relative h-[220px] w-full">
                  <svg
                    className="h-full w-full overflow-visible"
                    preserveAspectRatio="none"
                    viewBox="0 0 720 205"
                  >
                    <g stroke="var(--sb-border-subtle)" strokeWidth="1">
                      <line x1="44" x2="708" y1="20" y2="20" />
                      <line x1="44" x2="708" y1="60" y2="60" />
                      <line x1="44" x2="708" y1="100" y2="100" />
                      <line x1="44" x2="708" y1="140" y2="140" />
                      <line x1="44" x2="708" y1="178" y2="178" />
                    </g>
                    <g
                      fill="var(--sb-text-muted)"
                      fontFamily="var(--sb-font-mono)"
                      fontSize="10"
                      textAnchor="end"
                    >
                      <text x="36" y="23">{yMax}</text>
                      <text x="36" y="63">{Math.round(yMax * 0.75)}</text>
                      <text x="36" y="103">{Math.round(yMax * 0.5)}</text>
                      <text x="36" y="143">{Math.round(yMax * 0.25)}</text>
                      <text x="36" y="181">0</text>
                    </g>
                    <g
                      fill="var(--sb-text-muted)"
                      fontFamily="var(--sb-font-mono)"
                      fontSize="10"
                      textAnchor="middle"
                    >
                      {(live?.trend ?? []).map((pt, i, arr) => {
                        const x = 44 + ((708 - 44) * i) / Math.max(1, arr.length - 1);
                        return (
                          <text key={pt.label} x={x} y="196">
                            {pt.label}
                          </text>
                        );
                      })}
                    </g>
                    <polyline
                      fill="none"
                      stroke="var(--sb-success)"
                      strokeLinejoin="round"
                      strokeWidth="2"
                      points={buildPolyline((p) => p.directAllow, yMax)}
                    />
                    <polyline
                      fill="none"
                      stroke="var(--sb-queued)"
                      strokeLinejoin="round"
                      strokeWidth="2"
                      points={buildPolyline((p) => p.queuedAllow, yMax)}
                    />
                    <polyline
                      fill="none"
                      stroke="var(--sb-warning)"
                      strokeLinejoin="round"
                      strokeWidth="1.8"
                      points={buildPolyline((p) => p.upstream429, yMax)}
                    />
                    <polyline
                      fill="none"
                      stroke="var(--sb-danger)"
                      strokeLinejoin="round"
                      strokeWidth="1.6"
                      points={buildPolyline((p) => p.gateway429, yMax)}
                    />
                    <polyline
                      fill="none"
                      stroke="var(--sb-quota)"
                      strokeDasharray="4 3"
                      strokeLinejoin="round"
                      strokeWidth="1.6"
                      points={buildPolyline((p) => p.quota403, yMax)}
                    />
                  </svg>
                </div>

                <div className="mt-2 flex flex-wrap items-center justify-between gap-2 border-t border-border-subtle pt-3 text-xs text-ink-secondary">
                  <div className="flex flex-wrap items-center gap-x-4 gap-y-1.5">
                    <span className="inline-flex items-center gap-1.5">
                      <span className="h-0.5 w-3 rounded-full bg-success" />
                      <span>直连放行</span>
                    </span>
                    <span className="inline-flex items-center gap-1.5">
                      <span className="h-0.5 w-3 rounded-full bg-queued" />
                      <span>排队放行</span>
                    </span>
                    <span className="inline-flex items-center gap-1.5">
                      <span className="h-0.5 w-3 rounded-full bg-danger" />
                      <span>网关 429</span>
                    </span>
                    <span className="inline-flex items-center gap-1.5">
                      <span className="h-0.5 w-3 rounded-full bg-warning" />
                      <span>上游 429</span>
                    </span>
                    <span className="inline-flex items-center gap-1.5 font-medium text-quota-text">
                      <span className="w-3 border-t-2 border-dashed border-quota" />
                      <span>额度不足 403</span>
                    </span>
                  </div>
                  <button
                    type="button"
                    onClick={onNavigateSettings}
                    className="cursor-pointer text-xs font-medium text-accent hover:underline"
                  >
                    配置 Grafana Embed URL →
                  </button>
                </div>
              </>
            )}
          </CardBody>
        </Card>

        <Card className="flex flex-col lg:col-span-5">
          <CardHeader>
            <CardTitle>模型实时并发与降容状态</CardTitle>
            <span className="sb-tabular-mono text-2xs text-ink-muted">
              {live?.models.length ?? 0} 个活跃模型
            </span>
          </CardHeader>
          <CardBody className="flex flex-1 flex-col justify-between gap-3">
            {(live?.models ?? []).map((m) => (
              <div
                key={m.modelId}
                className="space-y-2 rounded-md border border-border-subtle bg-subtle/60 p-3"
              >
                <ConcurrencyGauge
                  modelCode={
                    modelById.get(m.modelId)
                      ? `${modelById.get(m.modelId)?.providerName} · ${m.modelCode}`
                      : m.modelCode
                  }
                  activeConc={m.activeConc}
                  availableConc={m.availableConc}
                  configuredConc={m.configuredConc}
                  backoffFactor={m.backoffFactor}
                  backoffRecoverHint={m.backoffRecoverHint}
                  queuedCount={m.queuedCount}
                />
                <div className="flex flex-wrap items-center gap-1.5 pt-0.5">
                  {modelById.get(m.modelId)?.supplierModelCode && (
                    <span
                      className="sb-tabular-mono rounded-xs border border-border-subtle bg-surface px-2 py-0.5 text-2xs text-ink-muted"
                      title="上游供应商模型编码"
                    >
                      upstream: {modelById.get(m.modelId)?.supplierModelCode}
                    </span>
                  )}
                  {m.groups.map((g) => (
                    <span
                      key={g.groupId}
                      className="sb-tabular-mono rounded-xs border border-border bg-surface px-2 py-0.5 text-2xs text-ink-secondary"
                    >
                      {g.groupName} {g.activeConc}/{g.availableConc}
                    </span>
                  ))}
                </div>
              </div>
            ))}
          </CardBody>
        </Card>
      </section>

      <Card className="overflow-hidden">
        <CardHeader>
          <div className="flex flex-wrap items-center gap-2.5">
            <CardTitle>实时并发与排队明细</CardTitle>
            <Badge mono size="sm">
              GET /admin/api/dashboard/live · 5s 轮询
            </Badge>
          </div>
          <span className="sb-tabular-mono text-xs text-ink-muted">
            显示 {live?.users.length ?? 0} 条活跃记录
          </span>
        </CardHeader>
        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left">
            <thead>
              <tr className="border-b border-border bg-subtle/70 text-2xs font-medium text-ink-secondary">
                <th className="px-4 py-2.5">用户 / UID</th>
                <th className="px-4 py-2.5">用户组</th>
                <th className="px-4 py-2.5">模型</th>
                <th className="px-4 py-2.5">当前并发</th>
                <th className="px-4 py-2.5">排队深度</th>
                <th className="px-4 py-2.5">排队触发状态</th>
                <th className="px-4 py-2.5 text-right">操作</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border-subtle text-sm">
              {(live?.users ?? []).map((row) => {
                const modelMeta = modelById.get(row.modelId);
                const concPct =
                  row.userConcurrencyLimit > 0
                    ? Math.min(100, (row.activeConcurrency / row.userConcurrencyLimit) * 100)
                    : 0;
                const queuePct =
                  row.userQueueLimit > 0
                    ? Math.min(100, (row.queuedCount / row.userQueueLimit) * 100)
                    : 0;
                return (
                  <tr
                    key={`${row.userId}-${row.modelId}`}
                    className="transition-colors hover:bg-hover/40"
                  >
                    <td className="px-4 py-2.5">
                      <div className="flex items-center gap-1.5">
                        <span className="font-medium text-ink">{row.username}</span>
                        <span className="sb-tabular-mono text-2xs text-ink-muted">
                          (uid_{row.userId})
                        </span>
                      </div>
                    </td>
                    <td className="px-4 py-2.5 text-ink-secondary">{row.groupName}</td>
                    <td className="px-4 py-2.5">
                      <div className="sb-tabular-mono text-xs text-ink">{row.modelCode}</div>
                      {modelMeta && (
                        <div
                          className="mt-0.5 flex flex-wrap items-center gap-1.5 text-2xs text-ink-muted"
                          title={modelMeta.supplierModelCode}
                        >
                          <span>{modelMeta.providerName}</span>
                          {modelMeta.supplierModelCode &&
                            modelMeta.supplierModelCode !== row.modelCode && (
                              <span className="sb-tabular-mono">· {modelMeta.supplierModelCode}</span>
                            )}
                        </div>
                      )}
                    </td>
                    <td className="px-4 py-2.5">
                      <div className="flex items-center gap-2.5">
                        <div className="h-1.5 w-16 overflow-hidden rounded-pill bg-subtle">
                          <div
                            className="h-full rounded-pill bg-accent"
                            style={{ width: `${concPct}%` }}
                          />
                        </div>
                        <span className="sb-tabular-mono text-xs text-ink">
                          {row.activeConcurrency} / {row.userConcurrencyLimit}
                        </span>
                      </div>
                    </td>
                    <td className="px-4 py-2.5">
                      <div className="flex items-center gap-2.5">
                        <div className="h-1.5 w-14 overflow-hidden rounded-pill bg-subtle">
                          <div
                            className="h-full rounded-pill bg-queued"
                            style={{ width: `${queuePct}%` }}
                          />
                        </div>
                        <span className="sb-tabular-mono text-xs text-ink-secondary">
                          {row.queuedCount} / {row.userQueueLimit}
                        </span>
                      </div>
                    </td>
                    <td className="px-4 py-2.5">
                      <div className="flex flex-wrap items-center gap-1.5">
                        {row.triggerState === 'direct' ? (
                          <Badge variant="success" size="sm">
                            直连放行
                          </Badge>
                        ) : (
                          <Badge variant="queued" size="sm">
                            {TRIGGER_CONDITION_LABEL[row.triggerState as keyof typeof TRIGGER_CONDITION_LABEL] ?? row.triggerState}
                          </Badge>
                        )}
                        {row.starvationReserved && (
                          <Badge variant="accent" size="sm">
                            10s 饥饿保护预留中
                          </Badge>
                        )}
                      </div>
                    </td>
                    <td className="px-4 py-2.5 text-right">
                      <button
                        type="button"
                        onClick={() =>
                          onNavigateRecords({ userId: row.userId, modelId: row.modelId })
                        }
                        className="cursor-pointer text-xs font-medium text-accent hover:underline"
                      >
                        查看记录
                      </button>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </Card>
    </div>
  );
}
