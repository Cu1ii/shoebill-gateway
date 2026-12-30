import { DISPOSITION_META, REJECT_REASON_LABEL, TRIGGER_CONDITION_LABEL } from '@/api/errorCodes';
import type { Disposition, RejectReason, TriggerCondition } from '@/api/types';
import { Badge, StatusDot } from '@/components/ui/badge';

export function DispositionBadge({ disposition }: { disposition: Disposition }) {
  const meta = DISPOSITION_META[disposition];
  return (
    <Badge variant={meta.tone}>
      <StatusDot tone={meta.tone} />
      <span>{meta.label}</span>
    </Badge>
  );
}

export function ReasonTag({
  rejectReason,
  errorCode,
  triggerCondition,
}: {
  rejectReason: RejectReason;
  errorCode?: string | null;
  triggerCondition?: TriggerCondition;
}) {
  if (!rejectReason && !triggerCondition) {
    return <span className="sb-tabular-mono text-xs text-ink-muted">—</span>;
  }

  return (
    <div className="flex flex-wrap items-center gap-1.5">
      {rejectReason && (
        <Badge
          variant={
            rejectReason === 'insufficient_quota'
              ? 'quota'
              : rejectReason === 'upstream_429' || rejectReason === 'exec_timeout'
                ? 'warning'
                : 'danger'
          }
          size="sm"
          mono
          title={REJECT_REASON_LABEL[rejectReason]}
        >
          <span>{REJECT_REASON_LABEL[rejectReason]}</span>
          {errorCode && <span className="opacity-80">#{errorCode}</span>}
        </Badge>
      )}
      {triggerCondition && (
        <Badge
          variant={triggerCondition === 'starvation_reserved' ? 'accent' : 'queued'}
          size="sm"
          mono
        >
          {TRIGGER_CONDITION_LABEL[triggerCondition]}
        </Badge>
      )}
    </div>
  );
}
