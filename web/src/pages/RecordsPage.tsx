import * as React from 'react';
import { ChevronLeft, ChevronRight, Copy, Info, RefreshCw, RotateCcw, Search, X } from 'lucide-react';
import { GatewayClientError, gatewayApi } from '@/api/client';
import {
  DISPOSITION_META,
  ERROR_CODE_DICTIONARY,
  REJECT_REASON_LABEL,
  TRIGGER_CONDITION_LABEL,
} from '@/api/errorCodes';
import type {
  Disposition,
  ModelConfig,
  RejectReason,
  UsageRecord,
  UsageRecordsPage,
  UserGroup,
} from '@/api/types';
import { cn } from '@/lib/cn';
import { formatUsd, formatUsdExact } from '@/lib/format';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardHeader, CardTitle } from '@/components/ui/card';
import { Dialog, DrawerContent } from '@/components/ui/dialog';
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

function formatNumber(n: number): string {
  return n.toLocaleString('en-US');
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
    void Promise.all([gatewayApi.getModels(), gatewayApi.getGroups()])
      .then(([mList, gList]) => {
        setModels(mList);
        setGroups(gList);
      })
      .catch((err: unknown) => {
        if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
        pushToast({
          tone: 'danger',
          title: '加载筛选项失败',
          detail: err instanceof Error ? err.message : '请求失败',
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
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      pushToast({
        tone: 'danger',
        title: '查询使用记录失败',
        detail: err instanceof Error ? err.message : '请求失败',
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

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-[20px] font-semibold tracking-tight text-ink">使用记录</h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            单次请求最终收敛落库记录（不含提示词与回答正文）
          </p>
        </div>
        <div className="flex items-center gap-2">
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
          <Button
            variant="secondary"
            onClick={() => void loadRecords()}
            disabled={loading}
          >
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
            className="min-w-[168px]"
            value={modelFilter}
            onValueChange={setModelFilter}
            options={[
              { value: 'all', label: '全部模型' },
              ...models.map((m) => ({ value: String(m.id), label: m.modelCode })),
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
                <th className="whitespace-nowrap px-3 py-2.5">用户组 / 模型</th>
                <th className="whitespace-nowrap px-3 py-2.5">推理强度</th>
                <th className="whitespace-nowrap px-3 py-2.5">处置结果</th>
                <th className="whitespace-nowrap px-3 py-2.5">原因 / 触发条件</th>
                <th className="whitespace-nowrap px-3 py-2.5 text-right">HTTP</th>
                <th className="whitespace-nowrap px-3 py-2.5 text-right">排队 / 执行耗时</th>
                <th className="whitespace-nowrap px-3 py-2.5 text-right">Token 入 / 出</th>
                <th className="whitespace-nowrap px-3 py-2.5 text-right">本次花费 (USD)</th>
                <th className="whitespace-nowrap px-3.5 py-2.5">上游停止</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border-subtle text-xs">
              {pageItems.map((row) => {
                const isActive = selected?.id === row.id;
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
                      <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-muted">
                        {row.keyPrefix || '—'}
                      </div>
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      <div className="text-ink">{row.groupName || '—'}</div>
                      <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-secondary">
                        {row.modelCode || '—'}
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
                  <td colSpan={11} className="px-4 py-12 text-center text-sm text-ink-muted">
                    暂无符合当前筛选条件的使用记录
                  </td>
                </tr>
              )}
              {loading && pageItems.length === 0 && (
                <tr>
                  <td colSpan={11} className="px-4 py-12 text-center text-sm text-ink-muted">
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
    </div>
  );
}
