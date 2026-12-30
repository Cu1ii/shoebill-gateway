import { cn } from '@/lib/cn';
import type { RejectReason } from '@/api/types';

export function HttpCodeBadge({
  status,
  rejectReason,
  className,
}: {
  status: number;
  rejectReason?: RejectReason;
  className?: string;
}) {
  let tone = 'bg-subtle text-ink-secondary border-border';

  if (status >= 200 && status < 300) {
    tone = 'bg-success-soft text-success-text border-success-border';
  } else if (status === 403 && rejectReason === 'insufficient_quota') {
    tone = 'bg-quota-soft text-quota-text border-quota-border';
  } else if (status === 503) {
    tone = 'bg-danger-soft text-danger-text border-danger font-bold';
  } else if (status === 504 || rejectReason === 'upstream_429') {
    tone = 'bg-warning-soft text-warning-text border-warning-border';
  } else if (status === 499) {
    tone = 'bg-neutral-soft text-neutral-text border-neutral-border';
  } else if (status >= 400) {
    tone = 'bg-danger-soft text-danger-text border-danger-border';
  }

  return (
    <span
      className={cn(
        'sb-tabular-mono inline-flex h-[20px] items-center rounded-xs border px-1.5 text-2xs font-medium',
        tone,
        className,
      )}
    >
      {status}
    </span>
  );
}
