import * as React from 'react';
import {
  AlertTriangle,
  ChevronLeft,
  ChevronRight,
  Copy,
  Info,
  RefreshCw,
  RotateCcw,
  Search,
  X,
} from 'lucide-react';
import { GatewayClientError, gatewayApi } from '@/api/client';
import {
  DISPOSITION_META,
  ERROR_CODE_DICTIONARY,
  REJECT_REASON_LABEL,
  TRIGGER_CONDITION_LABEL,
} from '@/api/errorCodes';
import type {
  AttemptSettlementItem,
  ConsumptionAnalyticsResponse,
  Disposition,
  ModelConfig,
  Provider,
  RejectReason,
  UsageRecord,
  UsageRecordsPage,
  UserGroup,
} from '@/api/types';
import { cn } from '@/lib/cn';
import { formatPricePerMillion, formatUsd, formatUsdExact } from '@/lib/format';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DrawerContent, ModalContent } from '@/components/ui/dialog';
import { Input } from '@/components/ui/input';
import { Select } from '@/components/ui/select';
import { useToast } from '@/components/ui/toast';
import { Tooltip } from '@/components/ui/tooltip';
import { DispositionBadge, ReasonTag } from '@/components/domain/DispositionBadge';
import { HttpCodeBadge } from '@/components/domain/HttpCodeBadge';

const PAGE_SIZE = 20;

const DISPOSITION_OPTIONS: Disposition[] = [
  'direct_allow',
  'queued_allow',
  'rejected',
  'exec_timeout',
  'caller_cancelled',
];

const REJECT_REASON_OPTIONS = Object.keys(REJECT_REASON_LABEL) as Array<
  Exclude<RejectReason, null>
>;

type QuickWindowKey = '24h' | '7d' | '30d';
type TimeWindowKey = QuickWindowKey | 'custom';

const QUICK_WINDOW_HOURS: Record<QuickWindowKey, number> = {
  '24h': 24,
  '7d': 7 * 24,
  '30d': 30 * 24,
};

const DATETIME_RE = /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/;

function pad2(n: number): string {
  return String(n).padStart(2, '0');
}

function formatDateTime(d: Date): string {
  return (
    `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())} ` +
    `${pad2(d.getHours())}:${pad2(d.getMinutes())}:${pad2(d.getSeconds())}`
  );
}

function computeQuickRange(hours: number): { startTime: string; endTime: string } {
  const end = new Date();
  const start = new Date(end.getTime() - hours * 3600_000);
  return { startTime: formatDateTime(start), endTime: formatDateTime(end) };
}

function toDatetimeLocalInput(value: string): string {
  return value.trim().replace(' ', 'T').slice(0, 16);
}

function fromDatetimeLocalInput(value: string): string | null {
  const trimmed = value.trim().replace('T', ' ');
  if (!trimmed) return null;
  const candidate = trimmed.length === 16 ? `${trimmed}:00` : trimmed;
  if (!DATETIME_RE.test(candidate)) return null;
  const ms = new Date(candidate.replace(' ', 'T')).getTime();
  return Number.isFinite(ms) ? candidate : null;
}

function shouldSilenceError(err: unknown): boolean {
  return err instanceof GatewayClientError && (err.status === 401 || err.code === '500001');
}

function formatErrorInfo(err: unknown): { code: string; message: string } {
  if (err instanceof GatewayClientError) {
    const dictLabel = ERROR_CODE_DICTIONARY.find((item) => item.code === err.code)?.label;
    return {
      code: err.code,
      message: dictLabel ? `${dictLabel}：${err.message}` : err.message,
    };
  }
  return { code: 'unknown', message: err instanceof Error ? err.message : '请求失败，请稍后重试' };
}

function formatNumber(n: number): string {
  return n.toLocaleString('en-US');
}

const SETTLEMENT_META: Record<
  string,
  {
    label: string;
    variant: 'success' | 'warning' | 'danger' | 'neutral' | 'queued';
  }
> = {
  SETTLED: { label: 'SETTLED', variant: 'success' },
  PENDING_RECONCILE: { label: 'PENDING_RECONCILE', variant: 'warning' },
  OVERAGE_RECORDED: { label: 'OVERAGE_RECORDED', variant: 'danger' },
  OVERAGE: { label: 'OVERAGE', variant: 'danger' },
  NO_CHARGE: { label: 'NO_CHARGE', variant: 'neutral' },
  RELEASED: { label: 'RELEASED', variant: 'neutral' },
  PENDING_SETTLE: { label: 'PENDING_SETTLE', variant: 'queued' },
};

function SettlementBadge({ status }: { status: string }) {
  if (!status) return <span className="text-ink-muted">—</span>;
  const meta = SETTLEMENT_META[status] ?? { label: status, variant: 'neutral' as const };
  return (
    <Badge variant={meta.variant} size="sm" mono>
      {meta.label}
    </Badge>
  );
}

function SupplierTypeBadge({ supplierType }: { supplierType: string }) {
  if (!supplierType) return <span className="text-ink-muted">—</span>;
  const variant =
    supplierType === 'PAY_AS_YOU_GO'
      ? 'accent'
      : supplierType === 'SUBSCRIPTION'
        ? 'warning'
        : 'neutral';
  return (
    <Badge variant={variant} size="sm" mono>
      {supplierType}
    </Badge>
  );
}

function DeltaBadge({
  delta,
  inverseTone = false,
}: {
  delta: string;
  inverseTone?: boolean;
}) {
  const numeric = Number.parseFloat(delta);
  let cls = 'text-ink-muted';
  if (Number.isFinite(numeric) && Math.abs(numeric) > 0.0001) {
    const positive = numeric > 0;
    if (inverseTone) {
      cls = positive ? 'text-warning-text' : 'text-success-text';
    } else {
      cls = positive ? 'text-success-text' : 'text-accent';
    }
  }
  return <span className={cn('sb-tabular-mono font-semibold', cls)}>{delta}</span>;
}

function DetailItem({
  label,
  children,
  mono = false,
}: {
  label: string;
  children: React.ReactNode;
  mono?: boolean;
}) {
  return (
    <div className="grid grid-cols-12 items-center gap-2 py-2">
      <span className="col-span-5 text-xs text-ink-secondary">{label}</span>
      <div
        className={cn(
          'col-span-7 break-all text-right text-xs text-ink',
          mono && 'sb-tabular-mono',
        )}
      >
        {children}
      </div>
    </div>
  );
}

export function RecordsPage({
  initialFilter,
}: {
  initialFilter?: { userId?: number; modelId?: number };
}) {
  const { pushToast } = useToast();

  const [models, setModels] = React.useState<ModelConfig[]>([]);
  const [groups, setGroups] = React.useState<UserGroup[]>([]);
  const [providers, setProviders] = React.useState<Provider[]>([]);

  const [keyword, setKeyword] = React.useState('');
  const [search, setSearch] = React.useState('');
  const [modelFilter, setModelFilter] = React.useState(
    initialFilter?.modelId ? String(initialFilter.modelId) : 'all',
  );
  const [groupFilter, setGroupFilter] = React.useState('all');
  const [dispositionFilter, setDispositionFilter] = React.useState('all');
  const [reasonFilter, setReasonFilter] = React.useState('all');
  const [reasoningFilter, setReasoningFilter] = React.useState('all');
  const [userFilter, setUserFilter] = React.useState(
    initialFilter?.userId ? String(initialFilter.userId) : 'all',
  );

  const [page, setPage] = React.useState(1);
  const [data, setData] = React.useState<UsageRecordsPage | null>(null);
  const [loading, setLoading] = React.useState(false);
  const [selected, setSelected] = React.useState<UsageRecord | null>(null);

  // Consumption analytics summary
  const initialRange = React.useMemo(() => computeQuickRange(QUICK_WINDOW_HOURS['24h']), []);
  const [timeWindow, setTimeWindow] = React.useState<TimeWindowKey>('24h');
  const [timeRange, setTimeRange] = React.useState(initialRange);
  const [customStart, setCustomStart] = React.useState(() =>
    toDatetimeLocalInput(initialRange.startTime),
  );
  const [customEnd, setCustomEnd] = React.useState(() =>
    toDatetimeLocalInput(initialRange.endTime),
  );
  const [customRangeError, setCustomRangeError] = React.useState<string | null>(null);
  const [analyticsProviderFilter, setAnalyticsProviderFilter] = React.useState('all');
  const [analytics, setAnalytics] = React.useState<ConsumptionAnalyticsResponse | null>(null);
  const [analyticsLoading, setAnalyticsLoading] = React.useState(false);
  const [analyticsError, setAnalyticsError] = React.useState<string | null>(null);

  // Attempts in detail drawer
  const [attemptsState, setAttemptsState] = React.useState<{
    requestId: string;
    items: AttemptSettlementItem[];
    loading: boolean;
    error: string | null;
  } | null>(null);

  // Pending reconcile queue
  const [pendingItems, setPendingItems] = React.useState<AttemptSettlementItem[]>([]);
  const [pendingLoading, setPendingLoading] = React.useState(false);
  const [pendingError, setPendingError] = React.useState<string | null>(null);
  const [pendingDrawerOpen, setPendingDrawerOpen] = React.useState(false);

  // Manual reconcile modal
  const [reconcileTarget, setReconcileTarget] = React.useState<AttemptSettlementItem | null>(null);
  const [reconcileForm, setReconcileForm] = React.useState({
    inputTokens: '',
    cachedInputTokens: '',
    outputTokens: '',
    note: '',
  });
  const [reconcileSubmitting, setReconcileSubmitting] = React.useState(false);
  const [reconcileFormError, setReconcileFormError] = React.useState<string | null>(null);

  React.useEffect(() => {
    setModelFilter(initialFilter?.modelId ? String(initialFilter.modelId) : 'all');
  }, [initialFilter?.modelId]);

  React.useEffect(() => {
    setUserFilter(initialFilter?.userId ? String(initialFilter.userId) : 'all');
  }, [initialFilter?.userId]);

  React.useEffect(() => {
    const timer = window.setTimeout(() => setSearch(keyword.trim()), 300);
    return () => window.clearTimeout(timer);
  }, [keyword]);

  React.useEffect(() => {
    setPage(1);
  }, [search, modelFilter, groupFilter, dispositionFilter, reasonFilter, reasoningFilter, userFilter]);

  React.useEffect(() => {
    void Promise.all([gatewayApi.getModels(), gatewayApi.getGroups(), gatewayApi.getProviders()])
      .then(([mList, gList, pList]) => {
        setModels(mList);
        setGroups(gList);
        setProviders(pList);
      })
      .catch((err: unknown) => {
        if (shouldSilenceError(err)) return;
        const info = formatErrorInfo(err);
        pushToast({
          tone: 'danger',
          title: `加载筛选项失败 (${info.code})`,
          detail: info.message,
        });
      });
  }, [pushToast]);

  const loadRecords = React.useCallback(async () => {
    setLoading(true);
    try {
      const result = await gatewayApi.getRecords({
        page,
        pageSize: PAGE_SIZE,
        userId: userFilter === 'all' ? undefined : Number(userFilter),
        groupId: groupFilter === 'all' ? undefined : Number(groupFilter),
        modelId: modelFilter === 'all' ? undefined : Number(modelFilter),
        disposition: dispositionFilter === 'all' ? '' : (dispositionFilter as Disposition),
        rejectReason:
          reasonFilter === 'all' ? '' : (reasonFilter as Exclude<RejectReason, null>),
        reasoningEffort: reasoningFilter === 'all' ? undefined : reasoningFilter,
        search: search || undefined,
      });
      setData(result);
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatErrorInfo(err);
      pushToast({
        tone: 'danger',
        title: `查询使用记录失败 (${info.code})`,
        detail: info.message,
      });
    } finally {
      setLoading(false);
    }
  }, [
    page,
    userFilter,
    groupFilter,
    modelFilter,
    dispositionFilter,
    reasonFilter,
    reasoningFilter,
    search,
    pushToast,
  ]);

  React.useEffect(() => {
    void loadRecords();
  }, [loadRecords]);

  const loadAnalytics = React.useCallback(async () => {
    setAnalyticsLoading(true);
    try {
      const result = await gatewayApi.getConsumptionAnalytics({
        startTime: timeRange.startTime,
        endTime: timeRange.endTime,
        groupId: groupFilter === 'all' ? undefined : Number(groupFilter),
        providerId:
          analyticsProviderFilter === 'all' ? undefined : Number(analyticsProviderFilter),
        modelId: modelFilter === 'all' ? undefined : Number(modelFilter),
        disposition: dispositionFilter === 'all' ? '' : (dispositionFilter as Disposition),
      });
      setAnalytics(result);
      setAnalyticsError(null);
    } catch (err) {
      if (shouldSilenceError(err)) {
        setAnalyticsLoading(false);
        return;
      }
      const info = formatErrorInfo(err);
      setAnalyticsError(`(${info.code}) ${info.message}`);
      pushToast({
        tone: 'danger',
        title: `加载消费统计失败 (${info.code})`,
        detail: info.message,
      });
    } finally {
      setAnalyticsLoading(false);
    }
  }, [timeRange, groupFilter, analyticsProviderFilter, modelFilter, dispositionFilter, pushToast]);

  React.useEffect(() => {
    void loadAnalytics();
  }, [loadAnalytics]);

  const loadPending = React.useCallback(async () => {
    setPendingLoading(true);
    try {
      const list = await gatewayApi.getPendingReconcile(50);
      setPendingItems(list);
      setPendingError(null);
    } catch (err) {
      if (shouldSilenceError(err)) {
        setPendingLoading(false);
        return;
      }
      const info = formatErrorInfo(err);
      setPendingError(`(${info.code}) ${info.message}`);
      pushToast({
        tone: 'danger',
        title: `加载待核算队列失败 (${info.code})`,
        detail: info.message,
      });
    } finally {
      setPendingLoading(false);
    }
  }, [pushToast]);

  React.useEffect(() => {
    void loadPending();
  }, [loadPending]);

  const loadAttempts = React.useCallback(
    async (requestId: string) => {
      setAttemptsState((prev) => ({
        requestId,
        items: prev?.requestId === requestId ? prev.items : [],
        loading: true,
        error: null,
      }));
      try {
        const list = await gatewayApi.getRecordAttempts(requestId);
        setAttemptsState((prev) =>
          prev?.requestId === requestId ? { ...prev, items: list, loading: false } : prev,
        );
      } catch (err) {
        if (shouldSilenceError(err)) {
          setAttemptsState((prev) =>
            prev?.requestId === requestId ? { ...prev, loading: false } : prev,
          );
          return;
        }
        const info = formatErrorInfo(err);
        setAttemptsState((prev) =>
          prev?.requestId === requestId
            ? { ...prev, loading: false, error: `(${info.code}) ${info.message}` }
            : prev,
        );
        pushToast({
          tone: 'danger',
          title: `加载上游尝试明细失败 (${info.code})`,
          detail: info.message,
        });
      }
    },
    [pushToast],
  );

  React.useEffect(() => {
    if (!selected) {
      setAttemptsState(null);
      return;
    }
    void loadAttempts(selected.requestId);
  }, [selected, loadAttempts]);

  const handleSelectQuickWindow = (key: QuickWindowKey) => {
    const range = computeQuickRange(QUICK_WINDOW_HOURS[key]);
    setTimeWindow(key);
    setTimeRange(range);
    setCustomStart(toDatetimeLocalInput(range.startTime));
    setCustomEnd(toDatetimeLocalInput(range.endTime));
    setCustomRangeError(null);
  };

  const handleApplyCustomRange = () => {
    const start = fromDatetimeLocalInput(customStart);
    const end = fromDatetimeLocalInput(customEnd);
    if (!start || !end) {
      setCustomRangeError('请选择完整的开始与结束时间（精确到秒）');
      return;
    }
    if (start >= end) {
      setCustomRangeError('开始时间必须早于结束时间');
      return;
    }
    setCustomRangeError(null);
    setTimeRange({ startTime: start, endTime: end });
  };

  const handleRefreshAll = () => {
    void loadRecords();
    void loadAnalytics();
    void loadPending();
  };

  const openReconcileModal = (item: AttemptSettlementItem) => {
    setReconcileTarget(item);
    setReconcileForm({
      inputTokens: String(item.inputTokens),
      cachedInputTokens: String(item.cachedInputTokens),
      outputTokens: String(item.outputTokens),
      note: '',
    });
    setReconcileFormError(null);
  };

  const handleSubmitReconcile = async () => {
    if (!reconcileTarget) return;
    const parseToken = (raw: string): number | null => {
      const t = raw.trim();
      if (!/^\d+$/.test(t)) return null;
      const n = Number(t);
      return Number.isSafeInteger(n) && n >= 0 ? n : null;
    };
    const inputTokens = parseToken(reconcileForm.inputTokens);
    const cachedInputTokens = parseToken(reconcileForm.cachedInputTokens);
    const outputTokens = parseToken(reconcileForm.outputTokens);
    if (inputTokens === null || cachedInputTokens === null || outputTokens === null) {
      setReconcileFormError('inputTokens、cachedInputTokens、outputTokens 均须为 ≥ 0 的整数');
      pushToast({
        tone: 'warning',
        title: '核销 Token 参数不合法',
        detail: 'inputTokens、cachedInputTokens、outputTokens 均须为 ≥ 0 的整数',
      });
      return;
    }

    setReconcileSubmitting(true);
    setReconcileFormError(null);
    try {
      const updated = await gatewayApi.reconcileSettlement(reconcileTarget.settlementKey, {
        inputTokens,
        cachedInputTokens,
        outputTokens,
        note: reconcileForm.note.trim() || undefined,
      });
      pushToast({
        tone: 'success',
        title: '人工核销成功',
        detail: `${updated.settlementKey} · ${updated.settlementStatus} · 用户花费 ${formatUsdExact(updated.userCostUsd)}`,
      });
      setReconcileTarget(null);
      await Promise.all([
        loadPending(),
        selected ? loadAttempts(selected.requestId) : Promise.resolve(),
        loadRecords(),
        loadAnalytics(),
      ]);
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatErrorInfo(err);
      setReconcileFormError(`(${info.code}) ${info.message}`);
      pushToast({
        tone: 'danger',
        title: `人工核销失败 (${info.code})`,
        detail: info.message,
      });
    } finally {
      setReconcileSubmitting(false);
    }
  };

  const handleReset = () => {
    setKeyword('');
    setSearch('');
    setModelFilter('all');
    setGroupFilter('all');
    setDispositionFilter('all');
    setReasonFilter('all');
    setReasoningFilter('all');
    setUserFilter('all');
    setPage(1);
  };

  const total = data?.total ?? 0;
  const totalPages = Math.max(1, Math.ceil(total / PAGE_SIZE));
  const pageItems = data?.items ?? [];
  const rangeStart = total === 0 ? 0 : (page - 1) * PAGE_SIZE + 1;
  const rangeEnd = Math.min(total, page * PAGE_SIZE);
  const pendingCount = pendingItems.length;

  const currentAttempts =
    selected && attemptsState?.requestId === selected.requestId ? attemptsState.items : [];
  const isAttemptsLoading =
    selected !== null &&
    (attemptsState === null ||
      attemptsState.requestId !== selected.requestId ||
      attemptsState.loading);
  const attemptsError =
    selected && attemptsState?.requestId === selected.requestId ? attemptsState.error : null;

  const pageNumbers = React.useMemo(() => {
    const windowSize = 5;
    let start = Math.max(1, page - Math.floor(windowSize / 2));
    const end = Math.min(totalPages, start + windowSize - 1);
    start = Math.max(1, end - windowSize + 1);
    const nums: number[] = [];
    for (let p = start; p <= end; p++) nums.push(p);
    return nums;
  }, [page, totalPages]);

  const selectedErrorMeta = selected?.errorCode
    ? ERROR_CODE_DICTIONARY.find((e) => e.code === selected.errorCode)
    : undefined;

  const copyRequestId = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      pushToast({ tone: 'success', title: 'request_id 已复制', detail: text });
    } catch {
      pushToast({ tone: 'info', title: 'request_id', detail: text });
    }
  };

  const cur = analytics?.current;
  const prev = analytics?.previous;
  const totalTokens = cur ? cur.totalInputTokens + cur.totalOutputTokens : 0;
  const cacheHitRate =
    cur && cur.totalInputTokens > 0
      ? `${((cur.cachedInputTokens / cur.totalInputTokens) * 100).toFixed(1)}%`
      : '0.0%';

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-[20px] font-semibold tracking-tight text-ink">使用记录</h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            单次请求最终收敛落库记录（不含提示词与回答正文）
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Button
            variant="secondary"
            className={cn(
              pendingCount > 0 &&
                'border-warning-border bg-warning-soft text-warning-text hover:border-warning-border hover:bg-warning-soft/80',
            )}
            onClick={() => {
              setPendingDrawerOpen(true);
              void loadPending();
            }}
          >
            <AlertTriangle
              className={cn('h-3.5 w-3.5', pendingCount > 0 ? 'text-warning' : 'text-ink-muted')}
            />
            <span>待核算队列 ({pendingCount})</span>
          </Button>
          {userFilter !== 'all' && (
            <Badge variant="accent" mono className="h-[28px] px-2.5">
              <span>uid: {userFilter}</span>
              <button
                type="button"
                aria-label="清除用户筛选"
                onClick={() => setUserFilter('all')}
                className="cursor-pointer rounded-xs p-0.5 hover:bg-accent-soft"
              >
                <X className="h-3 w-3" />
              </button>
            </Badge>
          )}
          <Button variant="secondary" onClick={handleRefreshAll} disabled={loading}>
            <RefreshCw className={cn('h-3.5 w-3.5', loading && 'animate-spin')} />
            <span>刷新</span>
          </Button>
        </div>
      </div>

      <section className="rounded-lg border border-border bg-surface px-3.5 py-3 shadow-sm">
        <div className="flex flex-wrap items-center gap-2.5">
          <div className="relative min-w-[220px] flex-1">
            <Search
              className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-ink-muted"
              aria-hidden="true"
            />
            <Input
              value={keyword}
              onChange={(e) => setKeyword(e.target.value)}
              placeholder="搜索 request_id / 用户名 / Key 前缀 / 模型 / 推理强度"
              aria-label="关键字搜索"
              className="h-[32px] pl-8 text-xs"
            />
          </div>

          <Select
            ariaLabel="按模型筛选"
            className="min-w-[200px]"
            value={modelFilter}
            onValueChange={setModelFilter}
            options={[
              { value: 'all', label: '全部模型' },
              ...models.map((m) => ({
                value: String(m.id),
                label: `${m.providerName} / ${m.modelCode}`,
              })),
            ]}
          />

          <Select
            ariaLabel="按用户组筛选"
            className="min-w-[150px]"
            value={groupFilter}
            onValueChange={setGroupFilter}
            options={[
              { value: 'all', label: '全部用户组' },
              ...groups.map((g) => ({ value: String(g.id), label: g.name })),
            ]}
          />

          <Select
            ariaLabel="按处置结果筛选"
            className="min-w-[158px]"
            value={dispositionFilter}
            onValueChange={setDispositionFilter}
            options={[
              { value: 'all', label: '全部处置结果' },
              ...DISPOSITION_OPTIONS.map((d) => ({
                value: d,
                label: `${DISPOSITION_META[d].label} (${d})`,
              })),
            ]}
          />

          <Select
            ariaLabel="按拒绝原因筛选"
            className="min-w-[200px]"
            value={reasonFilter}
            onValueChange={setReasonFilter}
            options={[
              { value: 'all', label: '全部拒绝原因' },
              ...REJECT_REASON_OPTIONS.map((r) => ({
                value: r,
                label: `${REJECT_REASON_LABEL[r]} (${r})`,
              })),
            ]}
          />

          <Select
            ariaLabel="按推理强度筛选"
            className="min-w-[146px]"
            value={reasoningFilter}
            onValueChange={setReasoningFilter}
            options={[
              { value: 'all', label: '全部推理强度' },
              { value: 'low', label: 'low' },
              { value: 'medium', label: 'medium' },
              { value: 'high', label: 'high' },
              { value: 'xhigh', label: 'xhigh' },
              { value: '__none__', label: '未指定' },
            ]}
          />

          <Button variant="ghost" onClick={handleReset} title="清空全部筛选条件">
            <RotateCcw className="h-3.5 w-3.5" />
            <span>重置</span>
          </Button>
        </div>
      </section>

      <section className="rounded-lg border border-border bg-surface shadow-sm">
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-border-subtle px-4 py-3">
          <div className="flex flex-wrap items-center gap-2">
            <h2 className="text-[15px] font-semibold text-ink">时间区间消费统计与环比</h2>
            <Badge mono size="sm">
              GET /admin/api/consumption/analytics
            </Badge>
            {analyticsLoading && <span className="text-2xs text-ink-muted">更新中…</span>}
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <div className="flex items-center gap-1 rounded-md border border-border bg-subtle p-0.5">
              {(['24h', '7d', '30d'] as QuickWindowKey[]).map((key) => (
                <Button
                  key={key}
                  size="sm"
                  variant={timeWindow === key ? 'primary' : 'ghost'}
                  className="h-[24px] px-2 text-xs"
                  onClick={() => handleSelectQuickWindow(key)}
                >
                  {key}
                </Button>
              ))}
              <Button
                size="sm"
                variant={timeWindow === 'custom' ? 'primary' : 'ghost'}
                className="h-[24px] px-2 text-xs"
                onClick={() => setTimeWindow('custom')}
              >
                自定义
              </Button>
            </div>
            <Select
              ariaLabel="分析统计按供应商筛选"
              className="min-w-[180px]"
              value={analyticsProviderFilter}
              onValueChange={setAnalyticsProviderFilter}
              options={[
                { value: 'all', label: '全部供应商（分析）' },
                ...providers.map((p) => ({
                  value: String(p.id),
                  label: `${p.name} (${p.providerCode})`,
                })),
              ]}
            />
            <Button
              size="sm"
              variant="secondary"
              onClick={() => void loadAnalytics()}
              title="重新加载当前时间区间的消费统计"
            >
              <RefreshCw className={cn('h-3.5 w-3.5', analyticsLoading && 'animate-spin')} />
            </Button>
          </div>
        </div>

        {timeWindow === 'custom' && (
          <div className="border-b border-border-subtle bg-subtle/50 px-4 py-2.5">
            <div className="flex flex-wrap items-center gap-2 text-xs">
              <span className="text-ink-secondary">开始时间</span>
              <Input
                type="datetime-local"
                step={1}
                aria-label="自定义统计开始时间"
                value={customStart}
                onChange={(e) => setCustomStart(e.target.value)}
                className="sb-tabular-mono w-[210px] text-xs"
              />
              <span className="text-ink-secondary">结束时间</span>
              <Input
                type="datetime-local"
                step={1}
                aria-label="自定义统计结束时间"
                value={customEnd}
                onChange={(e) => setCustomEnd(e.target.value)}
                className="sb-tabular-mono w-[210px] text-xs"
              />
              <Button size="sm" variant="primary" onClick={handleApplyCustomRange}>
                应用时间区间
              </Button>
              {customRangeError && (
                <span className="text-xs font-medium text-danger-text">{customRangeError}</span>
              )}
            </div>
          </div>
        )}

        <div className="space-y-3 px-4 py-3.5">
          <div className="flex flex-wrap items-center justify-between gap-2 text-2xs text-ink-muted">
            <div className="sb-tabular-mono">
              当前区间：{timeRange.startTime} ~ {timeRange.endTime}
            </div>
            {analytics && (
              <div className="sb-tabular-mono">
                环比上一周期：{analytics.previousStartTime} ~ {analytics.previousEndTime}
              </div>
            )}
          </div>

          {analyticsError && (
            <div className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-danger-border bg-danger-soft/70 px-3 py-2 text-xs text-danger-text">
              <span>消费统计加载失败：{analyticsError}</span>
              <Button size="sm" variant="secondary" onClick={() => void loadAnalytics()}>
                重试
              </Button>
            </div>
          )}

          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 xl:grid-cols-4">
            <div className="rounded-md border border-border bg-subtle/60 p-3">
              <div className="flex items-center justify-between text-2xs text-ink-secondary">
                <span>请求数（去重）</span>
                <span className="sb-tabular-mono">requestCount</span>
              </div>
              <div className="sb-tabular-mono mt-1.5 text-xl font-semibold text-ink">
                {cur ? formatNumber(cur.requestCount) : '—'}
              </div>
              <div className="mt-1.5 flex flex-wrap items-center justify-between gap-1 text-2xs text-ink-secondary">
                <span>
                  环比 {cur && analytics ? <DeltaBadge delta={analytics.requestDeltaPercent} /> : '—'}
                </span>
                {prev && (
                  <span className="sb-tabular-mono text-ink-muted">
                    上期 {formatNumber(prev.requestCount)}
                  </span>
                )}
              </div>
            </div>

            <div className="rounded-md border border-border bg-subtle/60 p-3">
              <div className="flex items-center justify-between text-2xs text-ink-secondary">
                <span>总 Token</span>
                <span>缓存命中率 <strong className="sb-tabular-mono text-accent">{cacheHitRate}</strong></span>
              </div>
              <div className="sb-tabular-mono mt-1.5 text-xl font-semibold text-ink">
                {cur ? formatNumber(totalTokens) : '—'}
              </div>
              <div className="sb-tabular-mono mt-1.5 text-2xs text-ink-secondary">
                {cur
                  ? `输入 ${formatNumber(cur.totalInputTokens)} · 缓存命中 ${formatNumber(cur.cachedInputTokens)} · 输出 ${formatNumber(cur.totalOutputTokens)}`
                  : '输入 — · 缓存命中 — · 输出 —'}
              </div>
            </div>

            <div className="rounded-md border border-border bg-subtle/60 p-3">
              <div className="flex items-center justify-between text-2xs text-ink-secondary">
                <span>API 成本（上游实际）</span>
                <span className="sb-tabular-mono">apiCostUsd</span>
              </div>
              <div
                className="sb-tabular-mono mt-1.5 text-xl font-semibold text-ink"
                title={cur ? formatUsdExact(cur.apiCostUsd) : undefined}
              >
                {cur ? formatUsd(cur.apiCostUsd) : '—'}
              </div>
              <div className="mt-1.5 text-2xs text-ink-muted">
                上游实际成本（按量 + 订阅折算），扣用户余额口径见用户花费
              </div>
            </div>

            <div className="rounded-md border border-border bg-subtle/60 p-3">
              <div className="flex items-center justify-between text-2xs text-ink-secondary">
                <span>用户花费</span>
                <span className="sb-tabular-mono">userCostUsd</span>
              </div>
              <div
                className="sb-tabular-mono mt-1.5 text-xl font-semibold text-ink"
                title={cur ? formatUsdExact(cur.userCostUsd) : undefined}
              >
                {cur ? formatUsd(cur.userCostUsd) : '—'}
              </div>
              <div className="mt-1.5 flex flex-wrap items-center justify-between gap-1 text-2xs text-ink-secondary">
                <span>
                  环比{' '}
                  {cur && analytics ? (
                    <DeltaBadge delta={analytics.costDeltaPercent} inverseTone />
                  ) : (
                    '—'
                  )}
                </span>
                {prev && (
                  <span className="sb-tabular-mono text-ink-muted" title={formatUsdExact(prev.userCostUsd)}>
                    上期 {formatUsd(prev.userCostUsd)}
                  </span>
                )}
              </div>
            </div>
          </div>
        </div>
      </section>

      <Card className="overflow-hidden">
        <CardHeader>
          <div className="flex items-center gap-2">
            <CardTitle>请求收敛明细</CardTitle>
            <Badge mono size="sm">
              GET /admin/api/records
            </Badge>
          </div>
          <span className="text-xs text-ink-muted">点击任意行查看单次调用详情</span>
        </CardHeader>

        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left">
            <thead>
              <tr className="border-b border-border bg-subtle/70 text-2xs font-medium text-ink-secondary">
                <th className="whitespace-nowrap px-3.5 py-2.5">时间 / request_id</th>
                <th className="whitespace-nowrap px-3 py-2.5">用户 / Key</th>
                <th className="whitespace-nowrap px-3 py-2.5">请求模型 / 命中供应商 · 模型</th>
                <th className="whitespace-nowrap px-3 py-2.5">推理强度</th>
                <th className="whitespace-nowrap px-3 py-2.5">处置结果</th>
                <th className="whitespace-nowrap px-3 py-2.5">原因 / 触发条件</th>
                <th className="whitespace-nowrap px-3 py-2.5 text-right">HTTP</th>
                <th className="whitespace-nowrap px-3 py-2.5 text-right">排队 / 执行耗时</th>
                <th className="whitespace-nowrap px-3 py-2.5 text-right">Token 入 / 出</th>
                <th className="whitespace-nowrap px-3 py-2.5 text-right">本次花费 (USD)</th>
                <th className="whitespace-nowrap px-3 py-2.5">尝试 / 切换</th>
                <th className="whitespace-nowrap px-3 py-2.5">结算状态</th>
                <th className="whitespace-nowrap px-3.5 py-2.5">上游停止</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border-subtle text-xs">
              {pageItems.map((row) => {
                const isActive = selected?.id === row.id;
                const modelChanged =
                  Boolean(row.requestedModel) &&
                  Boolean(row.modelCode) &&
                  row.requestedModel !== row.modelCode;
                return (
                  <tr
                    key={row.id}
                    tabIndex={0}
                    onClick={() => setSelected(row)}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter' || e.key === ' ') {
                        e.preventDefault();
                        setSelected(row);
                      }
                    }}
                    className={cn(
                      'cursor-pointer transition-colors hover:bg-hover/60',
                      isActive && 'bg-accent-soft/60 hover:bg-accent-soft/80',
                    )}
                  >
                    <td className="whitespace-nowrap px-3.5 py-2.5">
                      <div className="sb-tabular-mono text-ink" title={row.createTime}>
                        {row.createTime}
                      </div>
                      <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-muted">
                        {row.requestId}
                      </div>
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      <div className="font-medium text-ink">
                        {row.username || (row.userId !== null ? `uid_${row.userId}` : '未知用户')}
                      </div>
                      <div className="text-2xs text-ink-secondary">组：{row.groupName || '—'}</div>
                      <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-muted">
                        {row.keyPrefix || '—'}
                      </div>
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      <div className="flex items-center gap-1.5">
                        <span className="sb-tabular-mono font-medium text-ink" title="requestedModel">
                          {row.requestedModel || row.modelCode || '—'}
                        </span>
                        {modelChanged && (
                          <Badge size="sm" variant="warning" title="请求模型与最终命中模型不一致">
                            已变更
                          </Badge>
                        )}
                      </div>
                      <div
                        className={cn(
                          'sb-tabular-mono mt-0.5 text-2xs',
                          modelChanged ? 'font-medium text-warning-text' : 'text-ink-secondary',
                        )}
                        title={`最终命中 ${row.providerName} · ${row.modelCode}`}
                      >
                        {row.providerName || '—'} · {row.modelCode || '—'}
                      </div>
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      {row.reasoningEffort ? (
                        <Badge size="sm" mono variant="accent">
                          {row.reasoningEffort}
                        </Badge>
                      ) : (
                        <span className="text-ink-muted">—</span>
                      )}
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      <DispositionBadge disposition={row.disposition} />
                    </td>
                    <td className="px-3 py-2.5">
                      <ReasonTag
                        rejectReason={row.rejectReason}
                        errorCode={row.errorCode}
                        triggerCondition={row.triggerCondition}
                      />
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5 text-right">
                      <HttpCodeBadge status={row.httpStatus} rejectReason={row.rejectReason} />
                    </td>
                    <td className="sb-tabular-mono whitespace-nowrap px-3 py-2.5 text-right text-ink">
                      {formatNumber(row.queueWaitMs)}ms / {formatNumber(row.execDurationMs)}ms
                    </td>
                    <td className="sb-tabular-mono whitespace-nowrap px-3 py-2.5 text-right text-ink">
                      <div>
                        {formatNumber(row.promptTokens)} / {formatNumber(row.completionTokens)}
                      </div>
                      {row.cachedPromptTokens > 0 && (
                        <div className="mt-0.5 text-2xs text-accent">
                          缓 {formatNumber(row.cachedPromptTokens)}
                        </div>
                      )}
                    </td>
                    <td className="sb-tabular-mono whitespace-nowrap px-3 py-2.5 text-right font-medium text-ink">
                      <div title={`精确花费 ${formatUsdExact(row.costUsd)}`}>
                        {formatUsd(row.costUsd)}
                      </div>
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      <div className="flex items-center gap-1.5">
                        <span className="sb-tabular-mono text-ink">{row.attemptCount}</span>
                        {row.attemptCount > 1 && (
                          <Badge
                            size="sm"
                            variant="queued"
                            title={`共尝试 ${row.attemptCount} 次（含首试），上游切换 ${row.attemptCount - 1} 次`}
                          >
                            切换 {row.attemptCount - 1} 次
                          </Badge>
                        )}
                      </div>
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      <SettlementBadge status={row.settlementStatus} />
                    </td>
                    <td className="whitespace-nowrap px-3.5 py-2.5">
                      {row.upstreamStopped === null ? (
                        <span className="text-ink-muted">—</span>
                      ) : row.upstreamStopped ? (
                        <span className="font-medium text-success-text">是</span>
                      ) : (
                        <span className="font-medium text-warning-text" title="上游未立即停止，网关后台续读至结束">
                          否 (后台续读)
                        </span>
                      )}
                    </td>
                  </tr>
                );
              })}
              {!loading && pageItems.length === 0 && (
                <tr>
                  <td colSpan={13} className="px-4 py-12 text-center text-sm text-ink-muted">
                    暂无符合当前筛选条件的使用记录
                  </td>
                </tr>
              )}
              {loading && pageItems.length === 0 && (
                <tr>
                  <td colSpan={13} className="px-4 py-12 text-center text-sm text-ink-muted">
                    正在加载记录…
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>

        <div className="flex flex-wrap items-center justify-between gap-3 border-t border-border bg-subtle px-4 py-2.5 text-xs text-ink-secondary">
          <div className="sb-tabular-mono">
            显示第 {rangeStart} - {rangeEnd} 条，共 {formatNumber(total)} 条记录（{PAGE_SIZE} 条/页）
          </div>
          <div className="flex items-center gap-1.5">
            <Button
              size="sm"
              variant="secondary"
              disabled={page <= 1 || loading}
              onClick={() => setPage((p) => Math.max(1, p - 1))}
            >
              <ChevronLeft className="h-3.5 w-3.5" />
              <span>上一页</span>
            </Button>
            {pageNumbers[0] !== undefined && pageNumbers[0] > 1 && (
              <span className="sb-tabular-mono px-1 text-ink-muted">…</span>
            )}
            {pageNumbers.map((p) => (
              <Button
                key={p}
                size="sm"
                variant={p === page ? 'primary' : 'secondary'}
                className="sb-tabular-mono min-w-[28px] px-2"
                onClick={() => setPage(p)}
                disabled={loading}
              >
                {p}
              </Button>
            ))}
            {pageNumbers[pageNumbers.length - 1] !== undefined &&
              pageNumbers[pageNumbers.length - 1] < totalPages && (
                <span className="sb-tabular-mono px-1 text-ink-muted">…</span>
              )}
            <Button
              size="sm"
              variant="secondary"
              disabled={page >= totalPages || loading}
              onClick={() => setPage((p) => Math.min(totalPages, p + 1))}
            >
              <span>下一页</span>
              <ChevronRight className="h-3.5 w-3.5" />
            </Button>
          </div>
        </div>
      </Card>

      <Dialog
        open={selected !== null}
        onOpenChange={(open) => {
          if (!open) setSelected(null);
        }}
      >
        {selected && (
          <DrawerContent
            className="max-w-[920px]"
            title="单次调用详情"
            description={`${selected.requestId} · ${selected.createTime}`}
            footer={
              <Button variant="secondary" onClick={() => setSelected(null)}>
                关闭
              </Button>
            }
          >
            <div className="space-y-4">
              <div className="flex flex-wrap items-center gap-2">
                <DispositionBadge disposition={selected.disposition} />
                <HttpCodeBadge status={selected.httpStatus} rejectReason={selected.rejectReason} />
                <Badge mono size="sm">
                  {selected.modelCode || '—'}
                </Badge>
                <SettlementBadge status={selected.settlementStatus} />
                {selected.attemptCount > 1 && (
                  <Badge size="sm" variant="queued">
                    尝试 {selected.attemptCount} 次
                  </Badge>
                )}
                {selected.errorCode && (
                  <Badge
                    size="sm"
                    mono
                    variant={
                      selectedErrorMeta?.tone === 'quota'
                        ? 'quota'
                        : selectedErrorMeta?.tone === 'warning'
                          ? 'warning'
                          : 'danger'
                    }
                  >
                    #{selected.errorCode}
                  </Badge>
                )}
              </div>

              <div>
                <div className="mb-1.5 text-xs font-semibold text-ink-secondary">完整请求元数据</div>
                <div className="divide-y divide-border-subtle rounded-lg border border-border bg-surface px-3">
                  <div className="grid grid-cols-12 items-center gap-2 py-2">
                    <span className="col-span-4 text-xs text-ink-secondary">request_id</span>
                    <div className="sb-tabular-mono col-span-8 flex items-center justify-end gap-1.5 break-all text-right text-xs font-medium text-ink">
                      <span>{selected.requestId}</span>
                      <Tooltip content="复制 request_id">
                        <button
                          type="button"
                          aria-label="复制 request_id"
                          onClick={() => void copyRequestId(selected.requestId)}
                          className="cursor-pointer rounded-xs p-1 text-ink-muted hover:bg-hover hover:text-ink"
                        >
                          <Copy className="h-3 w-3" />
                        </button>
                      </Tooltip>
                    </div>
                  </div>
                  <DetailItem label="记录 ID" mono>
                    #{selected.id}
                  </DetailItem>
                  <DetailItem label="创建时间" mono>
                    {selected.createTime}
                  </DetailItem>
                  <DetailItem label="结束时间" mono>
                    {selected.finishTime || '—'}
                  </DetailItem>
                  <DetailItem label="requestedModel（请求模型）" mono>
                    {selected.requestedModel || '—'}
                  </DetailItem>
                  <DetailItem label="最终命中 providerName · modelCode" mono>
                    {selected.providerName || '—'} · {selected.modelCode || '—'}
                  </DetailItem>
                  <DetailItem label="attemptCount / settlementStatus">
                    <span className="inline-flex flex-wrap items-center justify-end gap-1.5">
                      <span className="sb-tabular-mono">{selected.attemptCount}</span>
                      <SettlementBadge status={selected.settlementStatus} />
                    </span>
                  </DetailItem>
                  <DetailItem label="reasoning_effort" mono>
                    {selected.reasoningEffort ? (
                      <Badge size="sm" mono variant="accent">
                        {selected.reasoningEffort}
                      </Badge>
                    ) : (
                      '—'
                    )}
                  </DetailItem>
                  <DetailItem label="disposition" mono>
                    {selected.disposition}（{DISPOSITION_META[selected.disposition].label}）
                  </DetailItem>
                  <DetailItem label="reject_reason" mono>
                    {selected.rejectReason
                      ? `${selected.rejectReason}（${REJECT_REASON_LABEL[selected.rejectReason]}）`
                      : '—'}
                  </DetailItem>
                  <DetailItem label="trigger_condition" mono>
                    {selected.triggerCondition
                      ? `${selected.triggerCondition}（${TRIGGER_CONDITION_LABEL[selected.triggerCondition]}）`
                      : '—'}
                  </DetailItem>
                  <DetailItem label="HTTP 状态" mono>
                    {selected.httpStatus}
                  </DetailItem>
                </div>
              </div>

              <div className="grid grid-cols-2 gap-2.5">
                <div className="rounded-md border border-border bg-subtle p-3">
                  <div className="text-2xs text-ink-secondary">prompt_tokens</div>
                  <div className="sb-tabular-mono mt-1.5 text-base font-semibold text-ink">
                    {formatNumber(selected.promptTokens)}
                  </div>
                </div>
                <div className="rounded-md border border-border bg-subtle p-3">
                  <div className="flex items-center justify-between gap-1 text-2xs text-ink-secondary">
                    <span>cached_prompt_tokens</span>
                    <span className="sb-tabular-mono text-accent">
                      {selected.promptTokens > 0
                        ? `${((selected.cachedPromptTokens / selected.promptTokens) * 100).toFixed(1)}%`
                        : '0.0%'}
                    </span>
                  </div>
                  <div className="sb-tabular-mono mt-1.5 text-base font-semibold text-ink">
                    {formatNumber(selected.cachedPromptTokens)}
                  </div>
                </div>
                <div className="rounded-md border border-border bg-subtle p-3">
                  <div className="text-2xs text-ink-secondary">completion_tokens</div>
                  <div className="sb-tabular-mono mt-1.5 text-base font-semibold text-ink">
                    {formatNumber(selected.completionTokens)}
                  </div>
                </div>
                <div className="rounded-md border border-quota-border bg-quota-soft/60 p-3">
                  <div className="text-2xs font-medium text-quota-text">cost_usd</div>
                  <div className="sb-tabular-mono mt-1.5 text-base font-semibold text-quota-text">
                    {formatUsdExact(selected.costUsd)}
                  </div>
                </div>
              </div>

              <div>
                <div className="mb-1.5 flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-2 text-xs font-semibold text-ink-secondary">
                    <span>上游尝试与结算明细 (Attempts)</span>
                    <Badge size="sm" mono>
                      {currentAttempts.length}
                    </Badge>
                  </div>
                  <Button
                    size="sm"
                    variant="secondary"
                    disabled={isAttemptsLoading}
                    onClick={() => void loadAttempts(selected.requestId)}
                  >
                    <RefreshCw
                      className={cn('h-3 w-3', isAttemptsLoading && 'animate-spin')}
                    />
                    <span>刷新尝试</span>
                  </Button>
                </div>
                <div className="overflow-hidden rounded-lg border border-border bg-surface">
                  <div className="overflow-x-auto">
                    <table className="w-full border-collapse text-left text-xs">
                      <thead>
                        <tr className="border-b border-border bg-subtle/70 text-2xs font-medium text-ink-secondary">
                          <th className="whitespace-nowrap px-2.5 py-2">attemptId</th>
                          <th className="whitespace-nowrap px-2.5 py-2">
                            supplierCode / modelCode / accountCode
                          </th>
                          <th className="whitespace-nowrap px-2.5 py-2">supplierType</th>
                          <th className="whitespace-nowrap px-2.5 py-2 text-right">
                            输入 / 缓存 / 输出 Token
                          </th>
                          <th className="whitespace-nowrap px-2.5 py-2 text-right">
                            三档单价快照 &amp; priceMultiplier
                          </th>
                          <th className="whitespace-nowrap px-2.5 py-2 text-right">
                            apiCostUsd / userCostUsd / overageUsd
                          </th>
                          <th className="whitespace-nowrap px-2.5 py-2">结算状态</th>
                          <th className="whitespace-nowrap px-2.5 py-2 text-right">操作</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-border-subtle">
                        {currentAttempts.map((a) => (
                          <tr key={a.id} className="align-top hover:bg-hover/40">
                            <td className="whitespace-nowrap px-2.5 py-2.5">
                              <div className="sb-tabular-mono font-medium text-ink">{a.attemptId}</div>
                              <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-muted">
                                {a.createTime}
                              </div>
                            </td>
                            <td className="whitespace-nowrap px-2.5 py-2.5">
                              <div className="sb-tabular-mono text-ink">{a.supplierCode}</div>
                              <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-secondary">
                                {a.modelCode}
                              </div>
                              <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-muted">
                                {a.accountCode}
                              </div>
                            </td>
                            <td className="whitespace-nowrap px-2.5 py-2.5">
                              <SupplierTypeBadge supplierType={a.supplierType} />
                            </td>
                            <td className="sb-tabular-mono whitespace-nowrap px-2.5 py-2.5 text-right text-ink">
                              <div>{formatNumber(a.inputTokens)}</div>
                              <div className="mt-0.5 text-2xs text-accent">
                                缓存 {formatNumber(a.cachedInputTokens)}
                              </div>
                              <div className="mt-0.5 text-2xs text-ink-secondary">
                                输出 {formatNumber(a.outputTokens)}
                              </div>
                            </td>
                            <td className="sb-tabular-mono whitespace-nowrap px-2.5 py-2.5 text-right text-ink-secondary">
                              <div>
                                入 {formatPricePerMillion(a.inputPricePerMillion)} · 缓{' '}
                                {formatPricePerMillion(a.cachedInputPricePerMillion)}
                              </div>
                              <div className="mt-0.5 text-2xs">
                                出 {formatPricePerMillion(a.outputPricePerMillion)} · 倍率{' '}
                                <span className="font-medium text-ink">×{a.priceMultiplier}</span>
                              </div>
                            </td>
                            <td className="sb-tabular-mono whitespace-nowrap px-2.5 py-2.5 text-right">
                              <div
                                className="text-ink"
                                title={`apiCostUsd ${formatUsdExact(a.apiCostUsd)}`}
                              >
                                API {formatUsd(a.apiCostUsd)}
                              </div>
                              <div
                                className="mt-0.5 text-ink"
                                title={`userCostUsd ${formatUsdExact(a.userCostUsd)}`}
                              >
                                用户 {formatUsd(a.userCostUsd)}
                              </div>
                              <div
                                className={cn(
                                  'mt-0.5 text-2xs',
                                  a.overageUsd > 0 ? 'font-medium text-danger-text' : 'text-ink-muted',
                                )}
                                title={`overageUsd ${formatUsdExact(a.overageUsd)}`}
                              >
                                超额 {formatUsd(a.overageUsd)}
                              </div>
                            </td>
                            <td className="whitespace-nowrap px-2.5 py-2.5">
                              <div className="flex flex-col items-start gap-1">
                                <SettlementBadge status={a.settlementStatus} />
                                {a.zeroOutputWaived && (
                                  <Badge size="sm" variant="neutral">
                                    0输出免单
                                  </Badge>
                                )}
                                {!a.feeKnown && a.settlementStatus === 'PENDING_RECONCILE' && (
                                  <span className="text-2xs text-warning-text">费用待确认</span>
                                )}
                              </div>
                            </td>
                            <td className="whitespace-nowrap px-2.5 py-2.5 text-right">
                              {a.settlementStatus === 'PENDING_RECONCILE' ? (
                                <Button
                                  size="sm"
                                  variant="secondary"
                                  className="border-warning-border text-warning-text hover:bg-warning-soft"
                                  onClick={() => openReconcileModal(a)}
                                >
                                  人工核销
                                </Button>
                              ) : (
                                <span className="text-ink-muted">—</span>
                              )}
                            </td>
                          </tr>
                        ))}
                        {isAttemptsLoading && currentAttempts.length === 0 && (
                          <tr>
                            <td colSpan={8} className="px-4 py-8 text-center text-xs text-ink-muted">
                              正在加载上游尝试与结算明细…
                            </td>
                          </tr>
                        )}
                        {!isAttemptsLoading && attemptsError && (
                          <tr>
                            <td colSpan={8} className="px-4 py-6 text-center text-xs text-danger-text">
                              <div className="space-y-2">
                                <p>尝试明细加载失败：{attemptsError}</p>
                                <Button
                                  size="sm"
                                  variant="secondary"
                                  onClick={() => void loadAttempts(selected.requestId)}
                                >
                                  重试
                                </Button>
                              </div>
                            </td>
                          </tr>
                        )}
                        {!isAttemptsLoading && !attemptsError && currentAttempts.length === 0 && (
                          <tr>
                            <td colSpan={8} className="px-4 py-8 text-center text-xs text-ink-muted">
                              该请求暂无上游尝试与结算明细（可能在入口阶段直接收敛）
                            </td>
                          </tr>
                        )}
                      </tbody>
                    </table>
                  </div>
                  {currentAttempts.some((a) => a.reconcileNote) && (
                    <div className="space-y-1 border-t border-border-subtle bg-subtle/50 px-3 py-2 text-2xs text-ink-muted">
                      {currentAttempts
                        .filter((a) => a.reconcileNote)
                        .map((a) => (
                          <div key={`note-${a.id}`}>
                            <span className="sb-tabular-mono text-ink-secondary">{a.attemptId}</span>：{' '}
                            {a.reconcileNote}
                          </div>
                        ))}
                    </div>
                  )}
                </div>
              </div>

              <div>
                <div className="mb-1.5 flex items-center justify-between text-xs font-semibold text-ink-secondary">
                  <span>耗时拆解</span>
                  <span className="sb-tabular-mono font-normal text-ink-muted">
                    总计 {formatNumber(selected.queueWaitMs + selected.execDurationMs)} ms
                  </span>
                </div>
                <div className="space-y-2.5 rounded-lg border border-border bg-surface p-3">
                  <div className="flex h-2 w-full overflow-hidden rounded-pill bg-subtle">
                    {(selected.queueWaitMs + selected.execDurationMs) > 0 && (
                      <>
                        <div
                          className="h-full bg-queued"
                          style={{
                            width: `${
                              (selected.queueWaitMs /
                                (selected.queueWaitMs + selected.execDurationMs)) *
                              100
                            }%`,
                          }}
                        />
                        <div
                          className="h-full bg-accent"
                          style={{
                            width: `${
                              (selected.execDurationMs /
                                (selected.queueWaitMs + selected.execDurationMs)) *
                              100
                            }%`,
                          }}
                        />
                      </>
                    )}
                  </div>
                  <div className="divide-y divide-border-subtle">
                    <DetailItem label="排队耗时 queue_wait_ms" mono>
                      <span className="inline-flex items-center gap-1.5">
                        <span className="h-2 w-2 rounded-xs bg-queued" />
                        {formatNumber(selected.queueWaitMs)} ms
                      </span>
                    </DetailItem>
                    <DetailItem label="执行耗时 exec_duration_ms" mono>
                      <span className="inline-flex items-center gap-1.5">
                        <span className="h-2 w-2 rounded-xs bg-accent" />
                        {formatNumber(selected.execDurationMs)} ms
                      </span>
                    </DetailItem>
                  </div>
                </div>
              </div>

              <div>
                <div className="mb-1.5 text-xs font-semibold text-ink-secondary">
                  错误码（6 位数字字符串 · 不含 type 字段）
                </div>
                {selected.errorCode ? (
                  <div
                    className={cn(
                      'space-y-1.5 rounded-lg border p-3 text-xs leading-relaxed',
                      selectedErrorMeta?.tone === 'quota'
                        ? 'border-quota-border bg-quota-soft text-quota-text'
                        : selectedErrorMeta?.tone === 'warning'
                          ? 'border-warning-border bg-warning-soft text-warning-text'
                          : 'border-danger-border bg-danger-soft text-danger-text',
                    )}
                  >
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="sb-tabular-mono font-semibold">code: "{selected.errorCode}"</span>
                      {selectedErrorMeta && (
                        <Badge size="sm" mono>
                          HTTP {selectedErrorMeta.httpStatus} · {selectedErrorMeta.label}
                        </Badge>
                      )}
                    </div>
                    <p className="opacity-90">
                      {selectedErrorMeta?.defaultMessage ??
                        '请求未成功收敛；内部原因码见上方 reject_reason，不对外暴露底层异常细节。'}
                    </p>
                    {selected.errorCode === '100005' && (
                      <p className="text-2xs opacity-90">
                        100005 响应额外附带 remaining_quota_usd 与 reset_time（窗口重置时间）；不计入触发限流指标。
                      </p>
                    )}
                  </div>
                ) : (
                  <div className="rounded-lg border border-border bg-surface px-3 py-2.5 text-xs text-ink-muted">
                    无错误码（error.code = null）。对外错误响应统一为{' '}
                    <span className="sb-tabular-mono">
                      {'{"error":{"code":"<6位数字>","message":"..."}}'}
                    </span>
                    ，不包含 type 字段。
                  </div>
                )}
              </div>

              <div className="rounded-lg border border-border bg-subtle/60 p-3.5 text-xs leading-relaxed">
                <div className="mb-2 flex flex-wrap items-center gap-2">
                  <span className="font-semibold text-ink">取消与上游停止状态</span>
                  <Badge size="sm" mono variant="outline">
                    supports_cancel: {selected.supportsCancel === null ? '未知' : String(selected.supportsCancel)}
                  </Badge>
                  <Badge size="sm" mono variant="outline">
                    upstream_stopped: {selected.upstreamStopped === null ? '—' : String(selected.upstreamStopped)}
                  </Badge>
                </div>
                <div className="flex items-start gap-2 text-ink-secondary">
                  <Info className="mt-0.5 h-3.5 w-3.5 shrink-0 text-accent" aria-hidden="true" />
                  <p>
                    {selected.supportsCancel === false && selected.upstreamStopped === false
                      ? '该模型供应商不支持取消上游连接（supports_cancel=false）。网关返回超时或断开后，在后台 Detach 续读上游流（受硬上限约束）直至结束后释放并发并一次性落库，因此 upstream_stopped=false。'
                      : selected.upstreamStopped === true
                        ? '供应商支持取消（supports_cancel=true），请求终止后网关已中断上游生成，上游连接已释放。'
                        : selected.disposition === 'rejected' || selected.disposition === 'direct_allow'
                          ? '请求在入口或直连阶段收敛，未发生需要后台续读的上游取消过程，upstream_stopped 记为 —。'
                          : '系统按模型 supports_cancel 能力尽力停止上游生成；本记录不存储任何提示词或回答正文。'}
                  </p>
                </div>
              </div>

              <div className="rounded-lg border border-border bg-subtle/50 p-3 text-xs">
                <div className="mb-2 text-2xs font-semibold uppercase tracking-wider text-ink-muted">
                  关联实体
                </div>
                <div className="grid grid-cols-2 gap-x-3 gap-y-1.5">
                  <div className="text-ink-secondary">
                    用户:{' '}
                    <span className="font-medium text-ink">
                      {selected.username || '—'}
                    </span>{' '}
                    <span className="sb-tabular-mono text-ink-muted">
                      {selected.userId !== null ? `(uid_${selected.userId})` : ''}
                    </span>
                  </div>
                  <div className="text-ink-secondary">
                    Key: <span className="sb-tabular-mono text-ink">{selected.keyPrefix || '—'}</span>
                  </div>
                  <div className="text-ink-secondary">
                    用户组: <span className="font-medium text-ink">{selected.groupName || '—'}</span>
                  </div>
                  <div className="text-ink-secondary">
                    供应商: <span className="font-medium text-ink">{selected.providerName || '—'}</span>
                  </div>
                </div>
              </div>

              <p className="text-2xs text-ink-muted">
                隐私与口径说明：本详情仅展示请求元数据、Token 用量、耗时与脱敏错误码，不包含提示词（prompt）与模型回答正文。
              </p>
            </div>
          </DrawerContent>
        )}
      </Dialog>

      <Dialog
        open={pendingDrawerOpen}
        onOpenChange={(open) => {
          setPendingDrawerOpen(open);
        }}
      >
        <DrawerContent
          className="max-w-[880px]"
          title={`待核算队列 (${pendingCount})`}
          description="以下上游尝试结算状态为 PENDING_RECONCILE，人工核对 Token 后提交核销"
          footer={
            <Button variant="secondary" onClick={() => setPendingDrawerOpen(false)}>
              关闭
            </Button>
          }
        >
          <div className="space-y-3">
            <div className="flex items-center justify-between gap-2">
              <span className="text-xs text-ink-muted">
                数据来源：GET /admin/api/consumption/pending-reconcile?limit=50
              </span>
              <Button
                size="sm"
                variant="secondary"
                loading={pendingLoading}
                onClick={() => void loadPending()}
              >
                {!pendingLoading && <RefreshCw className="h-3 w-3" />}
                <span>刷新队列</span>
              </Button>
            </div>

            {pendingError && (
              <div className="rounded-md border border-danger-border bg-danger-soft/70 px-3 py-2 text-xs text-danger-text">
                待核算队列加载失败：{pendingError}
              </div>
            )}

            <div className="overflow-hidden rounded-lg border border-border bg-surface">
              <div className="overflow-x-auto">
                <table className="w-full border-collapse text-left text-xs">
                  <thead>
                    <tr className="border-b border-border bg-subtle/70 text-2xs font-medium text-ink-secondary">
                      <th className="whitespace-nowrap px-3 py-2.5">时间 / request_id</th>
                      <th className="whitespace-nowrap px-3 py-2.5">
                        supplierCode / modelCode / accountCode
                      </th>
                      <th className="whitespace-nowrap px-3 py-2.5 text-right">输入 / 缓存 / 输出</th>
                      <th className="whitespace-nowrap px-3 py-2.5 text-right">apiCost / userCost</th>
                      <th className="whitespace-nowrap px-3 py-2.5">备注 / 状态</th>
                      <th className="whitespace-nowrap px-3 py-2.5 text-right">操作</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-border-subtle">
                    {pendingItems.map((item) => (
                      <tr key={item.settlementKey} className="align-top hover:bg-hover/40">
                        <td className="whitespace-nowrap px-3 py-2.5">
                          <div className="sb-tabular-mono text-ink">{item.createTime}</div>
                          <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-muted">
                            {item.requestId}
                          </div>
                          <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-muted">
                            {item.attemptId}
                          </div>
                        </td>
                        <td className="whitespace-nowrap px-3 py-2.5">
                          <div className="sb-tabular-mono font-medium text-ink">{item.supplierCode}</div>
                          <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-secondary">
                            {item.modelCode}
                          </div>
                          <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-muted">
                            {item.accountCode}
                          </div>
                        </td>
                        <td className="sb-tabular-mono whitespace-nowrap px-3 py-2.5 text-right text-ink">
                          {formatNumber(item.inputTokens)} / {formatNumber(item.cachedInputTokens)} /{' '}
                          {formatNumber(item.outputTokens)}
                        </td>
                        <td className="sb-tabular-mono whitespace-nowrap px-3 py-2.5 text-right">
                          <div className="text-ink">{formatUsdExact(item.apiCostUsd)}</div>
                          <div className="mt-0.5 text-ink-secondary">
                            {formatUsdExact(item.userCostUsd)}
                          </div>
                        </td>
                        <td className="max-w-[220px] px-3 py-2.5">
                          <div className="flex flex-wrap items-center gap-1.5">
                            <SettlementBadge status={item.settlementStatus} />
                            <SupplierTypeBadge supplierType={item.supplierType} />
                          </div>
                          {item.reconcileNote && (
                            <p className="mt-1 text-2xs leading-relaxed text-ink-secondary">
                              {item.reconcileNote}
                            </p>
                          )}
                        </td>
                        <td className="whitespace-nowrap px-3 py-2.5 text-right">
                          <Button
                            size="sm"
                            variant="secondary"
                            className="border-warning-border text-warning-text hover:bg-warning-soft"
                            onClick={() => openReconcileModal(item)}
                          >
                            人工核销
                          </Button>
                        </td>
                      </tr>
                    ))}
                    {!pendingLoading && pendingItems.length === 0 && !pendingError && (
                      <tr>
                        <td colSpan={6} className="px-4 py-10 text-center text-sm text-ink-muted">
                          当前没有待人工核算的记录
                        </td>
                      </tr>
                    )}
                    {pendingLoading && pendingItems.length === 0 && (
                      <tr>
                        <td colSpan={6} className="px-4 py-10 text-center text-sm text-ink-muted">
                          正在加载待核算队列…
                        </td>
                      </tr>
                    )}
                  </tbody>
                </table>
              </div>
            </div>
          </div>
        </DrawerContent>
      </Dialog>

      <Dialog
        open={reconcileTarget !== null}
        onOpenChange={(open) => {
          if (!open && !reconcileSubmitting) setReconcileTarget(null);
        }}
      >
        {reconcileTarget && (
          <ModalContent
            title="人工核销结算记录"
            description={`settlementKey: ${reconcileTarget.settlementKey}`}
          >
            <div className="space-y-3.5">
              <div className="rounded-md border border-border bg-subtle/60 px-3 py-2.5 text-xs text-ink-secondary">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <span>
                    供应商 / 模型 / 账号：
                    <strong className="sb-tabular-mono text-ink">
                      {reconcileTarget.supplierCode} / {reconcileTarget.modelCode} /{' '}
                      {reconcileTarget.accountCode}
                    </strong>
                  </span>
                  <SettlementBadge status={reconcileTarget.settlementStatus} />
                </div>
                <div className="sb-tabular-mono mt-1 text-2xs text-ink-muted">
                  requestId: {reconcileTarget.requestId} · attemptId: {reconcileTarget.attemptId}
                </div>
              </div>

              <div className="space-y-3">
                <div>
                  <label
                    htmlFor="reconcile-input-tokens"
                    className="mb-1 block text-xs font-medium text-ink-secondary"
                  >
                    inputTokens（输入 Token，默认回填原值）
                  </label>
                  <Input
                    id="reconcile-input-tokens"
                    type="number"
                    min={0}
                    step={1}
                    mono
                    value={reconcileForm.inputTokens}
                    onChange={(e) =>
                      setReconcileForm((prev) => ({ ...prev, inputTokens: e.target.value }))
                    }
                    className="text-right"
                  />
                </div>
                <div>
                  <label
                    htmlFor="reconcile-cached-input-tokens"
                    className="mb-1 block text-xs font-medium text-ink-secondary"
                  >
                    cachedInputTokens（缓存命中 Token）
                  </label>
                  <Input
                    id="reconcile-cached-input-tokens"
                    type="number"
                    min={0}
                    step={1}
                    mono
                    value={reconcileForm.cachedInputTokens}
                    onChange={(e) =>
                      setReconcileForm((prev) => ({ ...prev, cachedInputTokens: e.target.value }))
                    }
                    className="text-right"
                  />
                </div>
                <div>
                  <label
                    htmlFor="reconcile-output-tokens"
                    className="mb-1 block text-xs font-medium text-ink-secondary"
                  >
                    outputTokens（输出 Token）
                  </label>
                  <Input
                    id="reconcile-output-tokens"
                    type="number"
                    min={0}
                    step={1}
                    mono
                    value={reconcileForm.outputTokens}
                    onChange={(e) =>
                      setReconcileForm((prev) => ({ ...prev, outputTokens: e.target.value }))
                    }
                    className="text-right"
                  />
                </div>
                <div>
                  <label
                    htmlFor="reconcile-note"
                    className="mb-1 block text-xs font-medium text-ink-secondary"
                  >
                    note（核销备注，可选）
                  </label>
                  <Input
                    id="reconcile-note"
                    placeholder={reconcileTarget.reconcileNote || '填写核对依据或说明'}
                    value={reconcileForm.note}
                    onChange={(e) =>
                      setReconcileForm((prev) => ({ ...prev, note: e.target.value }))
                    }
                  />
                </div>
              </div>

              <p className="text-2xs text-ink-muted">
                单价快照：输入 {formatPricePerMillion(reconcileTarget.inputPricePerMillion)} / 缓存{' '}
                {formatPricePerMillion(reconcileTarget.cachedInputPricePerMillion)} / 输出{' '}
                {formatPricePerMillion(reconcileTarget.outputPricePerMillion)}（每百万 Token），倍率 ×
                {reconcileTarget.priceMultiplier}
              </p>

              {reconcileFormError && (
                <div className="rounded-md border border-danger-border bg-danger-soft px-3 py-2 text-xs text-danger-text">
                  {reconcileFormError}
                </div>
              )}

              <div className="flex items-center justify-end gap-2 pt-2">
                <Button
                  variant="secondary"
                  disabled={reconcileSubmitting}
                  onClick={() => setReconcileTarget(null)}
                >
                  取消
                </Button>
                <Button
                  variant="primary"
                  loading={reconcileSubmitting}
                  onClick={() => void handleSubmitReconcile()}
                >
                  提交核销
                </Button>
              </div>
            </div>
          </ModalContent>
        )}
      </Dialog>
    </div>
  );
}
