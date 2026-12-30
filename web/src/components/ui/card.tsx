import * as React from 'react';
import { cn } from '@/lib/cn';

export function Card({
  className,
  subtle,
  ...props
}: React.HTMLAttributes<HTMLDivElement> & { subtle?: boolean }) {
  return (
    <div
      className={cn(
        'rounded-lg border border-border transition-colors',
        subtle ? 'bg-subtle' : 'bg-surface shadow-sm',
        className,
      )}
      {...props}
    />
  );
}

export function CardHeader({ className, ...props }: React.HTMLAttributes<HTMLDivElement>) {
  return (
    <div
      className={cn(
        'flex flex-wrap items-center justify-between gap-2 border-b border-border-subtle px-4 py-3',
        className,
      )}
      {...props}
    />
  );
}

export function CardTitle({ className, ...props }: React.HTMLAttributes<HTMLHeadingElement>) {
  return <h2 className={cn('text-[15px] font-semibold text-ink', className)} {...props} />;
}

export function CardDescription({ className, ...props }: React.HTMLAttributes<HTMLParagraphElement>) {
  return <p className={cn('text-xs text-ink-muted', className)} {...props} />;
}

export function CardBody({
  className,
  flush,
  ...props
}: React.HTMLAttributes<HTMLDivElement> & { flush?: boolean }) {
  return <div className={cn(flush ? 'p-0' : 'p-4', className)} {...props} />;
}

export function CardFooter({ className, ...props }: React.HTMLAttributes<HTMLDivElement>) {
  return (
    <div
      className={cn(
        'flex items-center justify-between gap-3 rounded-b-lg border-t border-border-subtle bg-subtle px-4 py-3',
        className,
      )}
      {...props}
    />
  );
}
