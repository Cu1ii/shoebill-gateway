import { cn } from '@/lib/cn';
import { formatUsd, formatUsdExact } from '@/lib/format';

export function QuotaMeter({
  used,
  limit,
  nextResetTime,
  className,
}: {
  used: number;
  limit: number | null;
  nextResetTime?: string;
  className?: string;
}) {
  if (limit == null) {
    return (
      <div className={cn('space-y-1', className)}>
        <div className="flex items-center justify-between gap-2 text-xs">
          <span className="sb-tabular-mono font-medium text-ink" title={formatUsdExact(used)}>
            {formatUsd(used)} <span className="text-ink-muted">/ 不限</span>
          </span>
          <span className="rounded-xs border border-neutral-border bg-neutral-soft px-1.5 py-0.5 text-2xs font-medium text-neutral-text">
            不限额度
          </span>
        </div>
        <div className="h-[6px] w-full overflow-hidden rounded-pill bg-subtle">
          <div className="h-full w-1/4 rounded-pill bg-quota/35" />
        </div>
      </div>
    );
  }

  const pct = limit > 0 ? Math.min(100, Math.round((used / limit) * 1000) / 10) : 100;
  const remaining = Math.max(0, limit - used);
  const overspent = Math.max(0, used - limit);
  const exhausted = remaining <= 0;
  const warning = !exhausted && pct >= 85;

  return (
    <div className={cn('space-y-1', className)}>
      <div className="flex items-center justify-between gap-2 text-xs">
        <span
          className="sb-tabular-mono font-medium text-ink"
          title={`已花费 ${formatUsdExact(used)} / 上限 ${formatUsdExact(limit)}`}
        >
          {formatUsd(used)}{' '}
          <span className="text-ink-muted">/ {formatUsd(limit)}</span>
        </span>
        {exhausted ? (
          <span className="rounded-xs border border-danger-border bg-danger-soft px-1.5 py-0.5 text-2xs font-semibold text-danger-text">
            已用尽 · 403
          </span>
        ) : warning ? (
          <span className="sb-tabular-mono rounded-xs border border-warning-border bg-warning-soft px-1.5 py-0.5 text-2xs font-semibold text-warning-text">
            {pct.toFixed(1)}% · 预警
          </span>
        ) : (
          <span className="sb-tabular-mono text-2xs font-semibold text-ink-secondary">
            {pct.toFixed(1)}%
          </span>
        )}
      </div>
      <div
        role="progressbar"
        aria-label="美元花费额度使用进度"
        aria-valuemin={0}
        aria-valuemax={limit}
        aria-valuenow={Math.min(used, limit)}
        className={cn(
          'h-[6px] w-full overflow-hidden rounded-pill border',
          exhausted
            ? 'border-danger-border bg-danger-soft'
            : warning
              ? 'border-warning-border bg-warning-soft'
              : 'border-quota-border/60 bg-quota-soft',
        )}
      >
        <div
          className={cn(
            'h-full rounded-pill transition-[width] duration-180',
            exhausted ? 'bg-danger' : warning ? 'bg-warning' : 'bg-quota',
          )}
          style={{ width: `${pct}%` }}
        />
      </div>
      <div className="flex items-center justify-between gap-2 text-2xs text-ink-muted">
        {exhausted && overspent > 0 ? (
          <span
            className="sb-tabular-mono font-medium text-quota-text"
            title={`超出上限 ${formatUsdExact(overspent)}`}
          >
            超支 +{formatUsd(overspent)}
          </span>
        ) : (
          <span
            className={cn('sb-tabular-mono', warning && 'text-warning-text')}
            title={formatUsdExact(remaining)}
          >
            剩余 {formatUsd(remaining)}
          </span>
        )}
        {nextResetTime && (
          <time className="sb-tabular-mono" dateTime={nextResetTime}>
            重置 {nextResetTime}
          </time>
        )}
      </div>
    </div>
  );
}
