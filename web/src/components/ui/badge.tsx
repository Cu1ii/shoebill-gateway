import * as React from 'react';
import { cva, type VariantProps } from 'class-variance-authority';
import { cn } from '@/lib/cn';

const badgeVariants = cva(
  'inline-flex items-center gap-1.5 border font-medium whitespace-nowrap leading-none',
  {
    variants: {
      variant: {
        default: 'bg-subtle text-ink-secondary border-border',
        success: 'bg-success-soft text-success-text border-success-border',
        queued: 'bg-queued-soft text-queued-text border-queued-border',
        warning: 'bg-warning-soft text-warning-text border-warning-border',
        danger: 'bg-danger-soft text-danger-text border-danger-border',
        quota: 'bg-quota-soft text-quota-text border-quota-border',
        neutral: 'bg-neutral-soft text-neutral-text border-neutral-border',
        accent: 'bg-accent-soft text-accent border-accent-border',
        outline: 'bg-surface text-ink-secondary border-border-strong',
      },
      size: {
        default: 'h-[22px] px-2 text-xs rounded-pill',
        sm: 'h-[19px] px-1.5 text-2xs rounded-xs',
      },
      mono: {
        true: 'sb-tabular-mono rounded-xs',
        false: '',
      },
    },
    defaultVariants: {
      variant: 'default',
      size: 'default',
      mono: false,
    },
  },
);

export interface BadgeProps
  extends React.HTMLAttributes<HTMLSpanElement>,
    VariantProps<typeof badgeVariants> {}

export function Badge({ className, variant, size, mono, ...props }: BadgeProps) {
  return <span className={cn(badgeVariants({ variant, size, mono }), className)} {...props} />;
}

export function StatusDot({
  tone = 'neutral',
  pulse = false,
  className,
}: {
  tone?: 'success' | 'queued' | 'warning' | 'danger' | 'quota' | 'neutral';
  pulse?: boolean;
  className?: string;
}) {
  const toneClass: Record<string, string> = {
    success: 'bg-success',
    queued: 'bg-queued',
    warning: 'bg-warning',
    danger: 'bg-danger',
    quota: 'bg-quota',
    neutral: 'bg-neutral',
  };
  return (
    <span
      aria-hidden="true"
      className={cn(
        'inline-block h-[7px] w-[7px] shrink-0 rounded-full',
        toneClass[tone],
        pulse && 'animate-pulse',
        className,
      )}
    />
  );
}
