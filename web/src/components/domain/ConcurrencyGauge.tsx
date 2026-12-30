import { cn } from '@/lib/cn';
import { Badge } from '@/components/ui/badge';

export function ConcurrencyGauge({
  modelCode,
  activeConc,
  availableConc,
  configuredConc,
  backoffFactor,
  backoffRecoverHint,
  queuedCount,
  className,
}: {
  modelCode: string;
  activeConc: number;
  availableConc: number;
  configuredConc: number;
  backoffFactor: string;
  backoffRecoverHint?: string;
  queuedCount: number;
  className?: string;
}) {
  const factorNum = Number(backoffFactor);
  const isBackedOff = factorNum < 0.9999;
  const isFloor = factorNum <= 0.5001;
  const activePct = configuredConc > 0 ? Math.min(100, (activeConc / configuredConc) * 100) : 0;
  const availPct = configuredConc > 0 ? Math.min(100, (availableConc / configuredConc) * 100) : 100;
  const remainingAvailPct = Math.max(0, availPct - activePct);
  const frozenPct = Math.max(0, 100 - availPct);

  return (
    <div className={cn('space-y-2', className)}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex min-w-0 flex-wrap items-center gap-1.5">
          <span className="sb-tabular-mono shrink-0 text-sm font-semibold text-ink">
            {modelCode}
          </span>
          {isBackedOff ? (
            <Badge variant={isFloor ? 'danger' : 'warning'} size="sm" mono>
              ×{backoffFactor} {isFloor ? '降容触底' : '降容中'}
            </Badge>
          ) : queuedCount > 0 ? (
            <Badge variant="queued" size="sm" mono>
              排队中 · {queuedCount}
            </Badge>
          ) : (
            <Badge variant="success" size="sm" mono>
              正常 100%
            </Badge>
          )}
          {isBackedOff && backoffRecoverHint && (
            <span className="text-2xs text-warning-text">{backoffRecoverHint}</span>
          )}
        </div>
        <span className="sb-tabular-mono shrink-0 text-xs font-semibold text-ink">
          {activeConc} / {availableConc}
          {isBackedOff && (
            <span className="ml-1 font-normal text-ink-muted">(配置 {configuredConc})</span>
          )}
        </span>
      </div>

      <div className="relative flex h-2.5 w-full overflow-hidden rounded-xs bg-subtle">
        <div
          className={cn(
            'h-full transition-[width] duration-180',
            activeConc >= availableConc ? 'bg-warning' : 'bg-accent',
          )}
          style={{ width: `${activePct}%` }}
        />
        {remainingAvailPct > 0 && (
          <div className="h-full bg-transparent" style={{ width: `${remainingAvailPct}%` }} />
        )}
        {isBackedOff && frozenPct > 0 && (
          <>
            <div className="h-full w-[2px] shrink-0 bg-warning-text" />
            <div
              className="bg-hatch-warning h-full border-l border-warning-border"
              style={{ width: `${frozenPct}%` }}
              title={`上游 429 自动降容冻结容量 (${configuredConc - availableConc} 并发)`}
            />
          </>
        )}
      </div>
    </div>
  );
}
