import * as React from 'react';
import { ExternalLink, Layers, Pause, Play, RefreshCw, Settings } from 'lucide-react';
import { GatewayClientError, gatewayApi } from '@/api/client';
import type {
  AccountQuotaDashboardResponse,
  AccountQuotaWindow,
  AccountQuotaWindowSummary,
  ModelConfig,
  Provider,
} from '@/api/types';
import { cn } from '@/lib/cn';
import { formatPricePerMillion, formatUsd, formatUsdExact } from '@/lib/format';
import { Badge, StatusDot } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardBody, CardHeader, CardTitle } from '@/components/ui/card';
import { Select } from '@/components/ui/select';
import { useToast } from '@/components/ui/toast';

type TrendChartMode = 'cost' | 'tokens';

function formatTokensCompact(n: number): string {
  if (!Number.isFinite(n) || n <= 0) return '0';
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(2)}M`;
  if (n >= 10_000) return `${(n / 1_000).toFixed(1)}K`;
  return n.toLocaleString('en-US');
}

function WindowSummaryCard({
  title,
  windowKey,
  active,
  summary,
  onSelect,
}: {
  title: string;
  windowKey: AccountQuotaWindow;
  active: boolean;
  summary?: AccountQuotaWindowSummary;
  onSelect: (w: AccountQuotaWindow) => void;
}) {
  return (
    <Card
      className={cn(
        'flex flex-col justify-between p-4 transition-colors',
        active && 'border-accent-border bg-accent-soft/20',
      )}
    >
      <div className="flex items-center justify-between gap-2">
        <button
          type="button"
          onClick={() => onSelect(windowKey)}
          className="flex cursor-pointer items-center gap-2 text-left"
        >
          <span className="text-xs font-semibold text-ink">{title}</span>
          <Badge variant={active ? 'accent' : 'outline'} size="sm" mono>
            {windowKey}
          </Badge>
        </button>
        <span className="sb-tabular-mono text-2xs text-ink-muted">
          {summary ? `${summary.requestCount.toLocaleString('en-US')} req` : '—'}
        </span>
      </div>

      <div className="mt-3 flex flex-wrap items-baseline justify-between gap-2">
        <div
          className="sb-tabular-mono text-2xl font-bold tracking-tight text-ink"
          title={summary ? formatUsdExact(summary.costUsd) : undefined}
        >
          {summary ? formatUsd(summary.costUsd) : '—'}
        </div>
        <div className="sb-tabular-mono text-xs font-medium text-ink-secondary">
          {summary ? `${formatTokensCompact(summary.totalTokens)} tok` : '—'}
        </div>
      </div>

      <div className="sb-tabular-mono mt-3 grid grid-cols-3 gap-2 border-t border-border-subtle pt-2.5 text-2xs">
        <div>
          <div className="text-ink-muted">In (未命中)</div>
          <div className="mt-0.5 font-medium text-ink">
            {summary ? formatTokensCompact(summary.uncachedInputTokens) : '—'}
          </div>
        </div>
        <div>
          <div className="text-ink-muted">Cache 命中</div>
          <div className="mt-0.5 font-medium text-success-text">
            {summary
              ? `${formatTokensCompact(summary.cachedInputTokens)} (${summary.cacheHitRate})`
              : '—'}
          </div>
        </div>
        <div>
          <div className="text-ink-muted">Output</div>
          <div className="mt-0.5 font-medium text-ink">
            {summary ? formatTokensCompact(summary.outputTokens) : '—'}
          </div>
        </div>
      </div>
    </Card>
  );
}

export function AccountQuotaPage({
  theme,
  onNavigateRecords,
  onNavigateSettings,
}: {
  theme: 'light' | 'dark';
  onNavigateRecords: (filter: { modelId?: number }) => void;
  onNavigateSettings: () => void;
}) {
  const { pushToast } = useToast();
  const [providersMeta, setProvidersMeta] = React.useState<Provider[]>([]);
  const [modelsMeta, setModelsMeta] = React.useState<ModelConfig[]>([]);
  const [selectedProviderId, setSelectedProviderId] = React.useState<string>('all');
  const [selectedKeyId, setSelectedKeyId] = React.useState<string>('all');
  const [selectedModelId, setSelectedModelId] = React.useState<string>('all');
  const [timeWindow, setTimeWindow] = React.useState<AccountQuotaWindow>('5h');
  const [trendMode, setTrendMode] = React.useState<TrendChartMode>('cost');
  const [preferBuiltInTrend, setPreferBuiltInTrend] = React.useState(false);

  const [paused, setPaused] = React.useState(false);
  const [countdown, setCountdown] = React.useState(15);
  const [refreshing, setRefreshing] = React.useState(false);
  const [loading, setLoading] = React.useState(true);
  const [data, setData] = React.useState<AccountQuotaDashboardResponse | null>(null);

  const loadMeta = React.useCallback(async () => {
    try {
      const [pList, mList] = await Promise.all([gatewayApi.getProviders(), gatewayApi.getModels()]);
      setProvidersMeta(pList);
      setModelsMeta(mList);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      pushToast({
        tone: 'danger',
        title: '加载供应商与模型元数据失败',
        detail: err instanceof Error ? err.message : '请求异常',
      });
    }
  }, [pushToast]);

  const loadQuota = React.useCallback(async () => {
    setRefreshing(true);
    try {
      const resp = await gatewayApi.getAccountQuotaDashboard({
        providerId: selectedProviderId === 'all' ? undefined : Number(selectedProviderId),
        providerKeyId: selectedKeyId === 'all' ? undefined : Number(selectedKeyId),
        modelId: selectedModelId === 'all' ? undefined : Number(selectedModelId),
        window: timeWindow,
      });
      setData(resp);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      pushToast({
        tone: 'danger',
        title: '加载账号额度数据失败',
        detail: err instanceof Error ? err.message : '请求异常',
      });
    } finally {
      setLoading(false);
      setRefreshing(false);
    }
  }, [selectedProviderId, selectedKeyId, selectedModelId, timeWindow, pushToast]);

  React.useEffect(() => {
    void loadMeta();
  }, [loadMeta]);

  React.useEffect(() => {
    void loadQuota();
    setCountdown(15);
  }, [loadQuota]);

  React.useEffect(() => {
    if (paused) return;
    const timer = window.setInterval(() => {
      setCountdown((prev) => {
        if (prev <= 1) {
          void loadQuota();
          return 15;
        }
        return prev - 1;
      });
    }, 1000);
    return () => window.clearInterval(timer);
  }, [paused, loadQuota]);

  const availableKeys = React.useMemo(() => {
    const pid = selectedProviderId === 'all' ? null : Number(selectedProviderId);
    return providersMeta
      .filter((p) => pid === null || p.id === pid)
      .flatMap((p) =>
        p.keys.map((k) => ({
          value: String(k.id),
          label: `${p.name} · ${k.name ? `${k.name} (${k.keyMask})` : k.keyMask}`,
        })),
      );
  }, [providersMeta, selectedProviderId]);

  const availableModels = React.useMemo(() => {
    const pid = selectedProviderId === 'all' ? null : Number(selectedProviderId);
    return modelsMeta
      .filter((m) => pid === null || m.providerId === pid)
      .map((m) => ({
        value: String(m.id),
        label: pid === null ? `${m.providerName} · ${m.modelCode}` : m.modelCode,
      }));
  }, [modelsMeta, selectedProviderId]);

  const handleProviderChange = (nextPid: string) => {
    setSelectedProviderId(nextPid);
    if (nextPid !== 'all') {
      const pidNum = Number(nextPid);
      const validKey = providersMeta
        .find((p) => p.id === pidNum)
        ?.keys.some((k) => String(k.id) === selectedKeyId);
      if (!validKey) setSelectedKeyId('all');

      const validModel = modelsMeta.some(
        (m) => m.providerId === pidNum && String(m.id) === selectedModelId,
      );
      if (!validModel) setSelectedModelId('all');
    }
  };

  const grafanaIframeSrc = React.useMemo(() => {
    const raw = data?.grafanaQuotaEmbedUrl?.trim() ?? '';
    if (!raw) return '';
    try {
      const parsed = new URL(raw);
      parsed.searchParams.set('theme', theme);
      return parsed.toString();
    } catch {
      return raw.includes('?') ? `${raw}&theme=${theme}` : `${raw}?theme=${theme}`;
    }
  }, [data?.grafanaQuotaEmbedUrl, theme]);

  const costYMax = React.useMemo(() => {
    const pts = data?.trend ?? [];
    let rawMax = 0;
    for (const p of pts) {
      rawMax = Math.max(rawMax, p.costUsd);
    }
    if (rawMax <= 0) return 0.1;
    return rawMax * 1.15;
  }, [data?.trend]);

  const tokenYMax = React.useMemo(() => {
    const pts = data?.trend ?? [];
    let rawMax = 0;
    for (const p of pts) {
      rawMax = Math.max(rawMax, p.uncachedInputTokens, p.cachedInputTokens, p.outputTokens);
    }
    return Math.max(100, Math.ceil((rawMax * 1.15) / 100) * 100);
  }, [data?.trend]);

  const buildPolyline = (
    selector: (pt: AccountQuotaDashboardResponse['trend'][number]) => number,
    maxVal: number,
  ) => {
    const pts = data?.trend ?? [];
    if (pts.length === 0 || maxVal <= 0) return '';
    const startX = 52;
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
            <h1 className="text-[20px] font-semibold tracking-tight text-ink">账号额度监控</h1>
            <p className="mt-0.5 text-sm text-ink-secondary">
              按「供应商 + 模型」与上游账号 Key 维度统计 5h / 1w / 1m 花费（USD）与 Token（in / cache / out）消耗
            </p>
          </div>

          <div className="inline-flex h-[32px] items-center gap-2 rounded-lg border border-border bg-surface px-3 text-xs shadow-sm">
            <span className="sb-tabular-mono inline-flex items-center gap-1.5 font-medium text-ink">
              <StatusDot tone={paused ? 'neutral' : 'success'} pulse={!paused} />
              <span>{paused ? '轮询已暂停' : `15s 刷新 · ${countdown}s`}</span>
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
              onClick={() => void loadQuota()}
              disabled={refreshing}
              title="立即刷新"
              aria-label="刷新额度数据"
              className="cursor-pointer rounded p-0.5 text-ink-secondary hover:bg-hover hover:text-ink disabled:opacity-50"
            >
              <RefreshCw className={cn('h-3.5 w-3.5', refreshing && 'animate-spin')} />
            </button>
          </div>
        </div>

        <div className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border bg-surface px-3.5 py-2.5 shadow-sm">
          <div className="flex flex-wrap items-center gap-2.5">
            <div className="flex items-center gap-1.5">
              <span className="text-xs font-medium text-ink-secondary">供应商</span>
              <Select
                size="sm"
                ariaLabel="按供应商筛选"
                value={selectedProviderId}
                onValueChange={handleProviderChange}
                options={[
                  { value: 'all', label: '全部供应商' },
                  ...providersMeta.map((p) => ({ value: String(p.id), label: p.name })),
                ]}
                className="min-w-[160px]"
              />
            </div>

            <div className="flex items-center gap-1.5">
              <span className="text-xs font-medium text-ink-secondary">上游账号 Key</span>
              <Select
                size="sm"
                ariaLabel="按上游账号 Key 筛选"
                value={selectedKeyId}
                onValueChange={setSelectedKeyId}
                options={[{ value: 'all', label: '全部上游 Key' }, ...availableKeys]}
                className="min-w-[190px]"
              />
            </div>

            <div className="flex items-center gap-1.5">
              <span className="text-xs font-medium text-ink-secondary">模型</span>
              <Select
                size="sm"
                ariaLabel="按模型筛选"
                value={selectedModelId}
                onValueChange={setSelectedModelId}
                options={[{ value: 'all', label: '全部模型' }, ...availableModels]}
                className="min-w-[160px]"
              />
            </div>

            <div className="flex items-center gap-1.5">
              <span className="text-xs font-medium text-ink-secondary">趋势窗口</span>
              <div
                role="group"
                aria-label="额度趋势窗口"
                className="inline-flex items-center rounded-md border border-border bg-subtle p-0.5"
              >
                {(['5h', '1w', '1m'] as const).map((w) => (
                  <button
                    key={w}
                    type="button"
                    aria-pressed={timeWindow === w}
                    onClick={() => setTimeWindow(w)}
                    className={cn(
                      'sb-tabular-mono h-[22px] cursor-pointer rounded-xs px-2 text-xs font-medium transition-colors',
                      timeWindow === w
                        ? 'bg-surface text-ink shadow-sm'
                        : 'text-ink-muted hover:text-ink',
                    )}
                  >
                    {w}
                  </button>
                ))}
              </div>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2 text-2xs text-ink-muted">
            <Badge mono size="sm" variant="outline">
              Prometheus: shoebill_account_cost_usd_total · shoebill_tokens_total
            </Badge>
            <span className="sb-tabular-mono">
              更新：{data?.updatedTime ?? '—'}
            </span>
          </div>
        </div>
      </section>

      <section className="grid grid-cols-1 gap-4 md:grid-cols-3">
        <WindowSummaryCard
          title="近 5 小时消耗"
          windowKey="5h"
          active={timeWindow === '5h'}
          summary={data?.summary5h}
          onSelect={setTimeWindow}
        />
        <WindowSummaryCard
          title="近 1 周消耗 (7d)"
          windowKey="1w"
          active={timeWindow === '1w'}
          summary={data?.summary1w}
          onSelect={setTimeWindow}
        />
        <WindowSummaryCard
          title="近 1 个月消耗 (30d)"
          windowKey="1m"
          active={timeWindow === '1m'}
          summary={data?.summary1m}
          onSelect={setTimeWindow}
        />
      </section>

      <Card>
        <CardHeader>
          <div className="flex flex-wrap items-center gap-2">
            <CardTitle>消耗趋势与 Grafana 账号额度大盘</CardTitle>
            <span className="text-xs text-ink-muted">
              · {grafanaIframeSrc && !preferBuiltInTrend ? 'Grafana Kiosk 只读嵌入' : `内置聚合趋势 (${timeWindow})`}
            </span>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            {grafanaIframeSrc && (
              <Button
                size="sm"
                variant="secondary"
                onClick={() => setPreferBuiltInTrend((v) => !v)}
              >
                {preferBuiltInTrend ? '切换到 Grafana 嵌入' : '切换到内置趋势图'}
              </Button>
            )}
            {(!grafanaIframeSrc || preferBuiltInTrend) && (
              <div
                role="group"
                aria-label="趋势指标模式"
                className="inline-flex items-center rounded-md border border-border bg-subtle p-0.5"
              >
                <button
                  type="button"
                  aria-pressed={trendMode === 'cost'}
                  onClick={() => setTrendMode('cost')}
                  className={cn(
                    'h-[22px] cursor-pointer rounded-xs px-2 text-xs font-medium transition-colors',
                    trendMode === 'cost' ? 'bg-surface text-ink shadow-sm' : 'text-ink-muted hover:text-ink',
                  )}
                >
                  USD 花费
                </button>
                <button
                  type="button"
                  aria-pressed={trendMode === 'tokens'}
                  onClick={() => setTrendMode('tokens')}
                  className={cn(
                    'h-[22px] cursor-pointer rounded-xs px-2 text-xs font-medium transition-colors',
                    trendMode === 'tokens' ? 'bg-surface text-ink shadow-sm' : 'text-ink-muted hover:text-ink',
                  )}
                >
                  Token 构成
                </button>
              </div>
            )}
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

        <CardBody className="space-y-3">
          {grafanaIframeSrc && !preferBuiltInTrend ? (
            <iframe
              title="Shoebill Grafana 账号额度大盘"
              src={grafanaIframeSrc}
              className="h-[340px] w-full rounded-md border border-border bg-subtle"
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
                    <line x1="52" x2="708" y1="20" y2="20" />
                    <line x1="52" x2="708" y1="60" y2="60" />
                    <line x1="52" x2="708" y1="100" y2="100" />
                    <line x1="52" x2="708" y1="140" y2="140" />
                    <line x1="52" x2="708" y1="178" y2="178" />
                  </g>
                  <g
                    fill="var(--sb-text-muted)"
                    fontFamily="var(--sb-font-mono)"
                    fontSize="10"
                    textAnchor="end"
                  >
                    {trendMode === 'cost' ? (
                      <>
                        <text x="44" y="23">{formatUsd(costYMax)}</text>
                        <text x="44" y="63">{formatUsd(costYMax * 0.75)}</text>
                        <text x="44" y="103">{formatUsd(costYMax * 0.5)}</text>
                        <text x="44" y="143">{formatUsd(costYMax * 0.25)}</text>
                        <text x="44" y="181">$0</text>
                      </>
                    ) : (
                      <>
                        <text x="44" y="23">{formatTokensCompact(tokenYMax)}</text>
                        <text x="44" y="63">{formatTokensCompact(Math.round(tokenYMax * 0.75))}</text>
                        <text x="44" y="103">{formatTokensCompact(Math.round(tokenYMax * 0.5))}</text>
                        <text x="44" y="143">{formatTokensCompact(Math.round(tokenYMax * 0.25))}</text>
                        <text x="44" y="181">0</text>
                      </>
                    )}
                  </g>
                  <g
                    fill="var(--sb-text-muted)"
                    fontFamily="var(--sb-font-mono)"
                    fontSize="10"
                    textAnchor="middle"
                  >
                    {(data?.trend ?? []).map((pt, i, arr) => {
                      if (arr.length > 10 && i % 2 === 1 && i !== arr.length - 1) return null;
                      const x = 52 + ((708 - 52) * i) / Math.max(1, arr.length - 1);
                      return (
                        <text key={`${pt.label}-${i}`} x={x} y="196">
                          {pt.label}
                        </text>
                      );
                    })}
                  </g>
                  {trendMode === 'cost' ? (
                    <polyline
                      fill="none"
                      stroke="var(--sb-accent)"
                      strokeLinejoin="round"
                      strokeWidth="2.2"
                      points={buildPolyline((p) => p.costUsd, costYMax)}
                    />
                  ) : (
                    <>
                      <polyline
                        fill="none"
                        stroke="var(--sb-queued)"
                        strokeLinejoin="round"
                        strokeWidth="2"
                        points={buildPolyline((p) => p.uncachedInputTokens, tokenYMax)}
                      />
                      <polyline
                        fill="none"
                        stroke="var(--sb-success)"
                        strokeLinejoin="round"
                        strokeWidth="2"
                        points={buildPolyline((p) => p.cachedInputTokens, tokenYMax)}
                      />
                      <polyline
                        fill="none"
                        stroke="var(--sb-warning)"
                        strokeLinejoin="round"
                        strokeWidth="2"
                        points={buildPolyline((p) => p.outputTokens, tokenYMax)}
                      />
                    </>
                  )}
                </svg>
              </div>

              <div className="flex flex-wrap items-center justify-between gap-3 border-t border-border-subtle pt-3 text-xs text-ink-secondary">
                {trendMode === 'cost' ? (
                  <span className="inline-flex items-center gap-1.5">
                    <span className="h-0.5 w-3 rounded-full bg-accent" />
                    <span>周期消耗金额（USD）</span>
                  </span>
                ) : (
                  <div className="flex flex-wrap items-center gap-4">
                    <span className="inline-flex items-center gap-1.5">
                      <span className="h-0.5 w-3 rounded-full bg-queued" />
                      <span>未命中输入 (uncached_input)</span>
                    </span>
                    <span className="inline-flex items-center gap-1.5">
                      <span className="h-0.5 w-3 rounded-full bg-success" />
                      <span>缓存命中 (cached_input)</span>
                    </span>
                    <span className="inline-flex items-center gap-1.5">
                      <span className="h-0.5 w-3 rounded-full bg-warning" />
                      <span>输出 (output)</span>
                    </span>
                  </div>
                )}

                <div className="flex flex-wrap items-center gap-2 text-2xs text-ink-muted">
                  <span>
                    可导入 <code className="sb-tabular-mono text-ink">docs/grafana-shoebill-quota-dashboard.json</code> 并在系统设置配置{' '}
                    <code className="sb-tabular-mono text-ink">grafana_quota_embed_url</code>
                  </span>
                  <Button size="sm" variant="secondary" onClick={onNavigateSettings}>
                    <Settings className="h-3 w-3" />
                    去配置 Grafana
                  </Button>
                </div>
              </div>
            </>
          )}
        </CardBody>
      </Card>

      <Card>
        <CardHeader>
          <div className="flex items-center gap-2">
            <Layers className="h-4 w-4 text-ink-secondary" aria-hidden="true" />
            <CardTitle>供应商 + 模型 5h / 1w / 1m 额度总览</CardTitle>
          </div>
          <Badge size="sm" mono>
            {(data?.providerModels ?? []).length} 个组合
          </Badge>
        </CardHeader>
        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left text-sm">
            <thead>
              <tr className="border-b border-border bg-subtle/60 text-xs font-medium text-ink-secondary">
                <th className="px-4 py-2.5">供应商</th>
                <th className="px-4 py-2.5">模型</th>
                <th className="px-4 py-2.5">单价 ($/1M in / cache / out)</th>
                <th className="px-4 py-2.5 text-right">5h 花费 / Token</th>
                <th className="px-4 py-2.5 text-right">1w 花费 / Token</th>
                <th className="px-4 py-2.5 text-right">1m 花费 / Token</th>
                <th className="px-4 py-2.5 text-right">1m 缓存命中</th>
                <th className="px-4 py-2.5 text-right">操作</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border-subtle">
              {loading && !data ? (
                <tr>
                  <td colSpan={8} className="px-4 py-8 text-center text-sm text-ink-muted">
                    正在加载供应商与模型额度统计…
                  </td>
                </tr>
              ) : (data?.providerModels ?? []).length === 0 ? (
                <tr>
                  <td colSpan={8} className="px-4 py-8 text-center text-sm text-ink-muted">
                    当前筛选条件下暂无模型额度数据。
                  </td>
                </tr>
              ) : (
                (data?.providerModels ?? []).map((row) => (
                  <tr
                    key={`${row.providerId}-${row.modelId}`}
                    className="transition-colors hover:bg-hover/60"
                  >
                    <td className="px-4 py-3 font-medium text-ink">{row.providerName}</td>
                    <td className="px-4 py-3">
                      <div className="sb-tabular-mono font-medium text-ink">{row.modelCode}</div>
                      <div className="sb-tabular-mono text-2xs text-ink-muted">{row.upstreamModel}</div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-xs text-ink-secondary">
                      {formatPricePerMillion(row.inputPricePerMillion)} /{' '}
                      {formatPricePerMillion(row.cachedInputPricePerMillion)} /{' '}
                      {formatPricePerMillion(row.outputPricePerMillion)}
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right">
                      <div className="font-semibold text-ink">{formatUsd(row.w5h.costUsd)}</div>
                      <div className="text-2xs text-ink-muted">
                        {formatTokensCompact(row.w5h.totalTokens)} tok
                      </div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right">
                      <div className="font-semibold text-ink">{formatUsd(row.w1w.costUsd)}</div>
                      <div className="text-2xs text-ink-muted">
                        {formatTokensCompact(row.w1w.totalTokens)} tok
                      </div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right">
                      <div className="font-semibold text-ink">{formatUsd(row.w1m.costUsd)}</div>
                      <div className="text-2xs text-ink-muted">
                        {formatTokensCompact(row.w1m.totalTokens)} tok
                      </div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right text-xs text-success-text">
                      {row.w1m.cacheHitRate}
                    </td>
                    <td className="px-4 py-3 text-right">
                      <button
                        type="button"
                        onClick={() => onNavigateRecords({ modelId: row.modelId })}
                        className="cursor-pointer text-xs font-medium text-accent hover:underline"
                      >
                        查看记录
                      </button>
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle>上游账号 Key（provider_key）消耗拆分</CardTitle>
          <Badge size="sm" mono>
            {(data?.providerKeyModels ?? []).length} 条账号明细
          </Badge>
        </CardHeader>
        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left text-sm">
            <thead>
              <tr className="border-b border-border bg-subtle/60 text-xs font-medium text-ink-secondary">
                <th className="px-4 py-2.5">供应商</th>
                <th className="px-4 py-2.5">上游账号 Key</th>
                <th className="px-4 py-2.5">模型</th>
                <th className="px-4 py-2.5 text-right">5h 花费 / Token</th>
                <th className="px-4 py-2.5 text-right">1w 花费 / Token</th>
                <th className="px-4 py-2.5 text-right">1m 花费 / Token</th>
                <th className="px-4 py-2.5 text-right">5h / 1m 请求数</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border-subtle">
              {loading && !data ? (
                <tr>
                  <td colSpan={7} className="px-4 py-8 text-center text-sm text-ink-muted">
                    正在加载上游账号 Key 明细…
                  </td>
                </tr>
              ) : (data?.providerKeyModels ?? []).length === 0 ? (
                <tr>
                  <td colSpan={7} className="px-4 py-8 text-center text-sm text-ink-muted">
                    当前窗口内暂无带上游账号 Key 的调用记录。
                  </td>
                </tr>
              ) : (
                (data?.providerKeyModels ?? []).map((row) => (
                  <tr
                    key={`${row.providerId}-${row.providerKeyId ?? 'legacy'}-${row.modelId}`}
                    className="transition-colors hover:bg-hover/60"
                  >
                    <td className="px-4 py-3 font-medium text-ink">{row.providerName}</td>
                    <td className="px-4 py-3">
                      <div className="font-medium text-ink">{row.providerKeyName}</div>
                      <div className="sb-tabular-mono text-2xs text-ink-muted">
                        {row.providerKeyMask}
                      </div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-ink">{row.modelCode}</td>
                    <td className="sb-tabular-mono px-4 py-3 text-right">
                      <div className="font-semibold text-ink">{formatUsd(row.w5h.costUsd)}</div>
                      <div className="text-2xs text-ink-muted">
                        {formatTokensCompact(row.w5h.totalTokens)} tok
                      </div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right">
                      <div className="font-semibold text-ink">{formatUsd(row.w1w.costUsd)}</div>
                      <div className="text-2xs text-ink-muted">
                        {formatTokensCompact(row.w1w.totalTokens)} tok
                      </div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right">
                      <div className="font-semibold text-ink">{formatUsd(row.w1m.costUsd)}</div>
                      <div className="text-2xs text-ink-muted">
                        {formatTokensCompact(row.w1m.totalTokens)} tok
                      </div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right text-xs text-ink-secondary">
                      {row.w5h.requestCount.toLocaleString('en-US')} /{' '}
                      {row.w1m.requestCount.toLocaleString('en-US')}
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
      </Card>
    </div>
  );
}
