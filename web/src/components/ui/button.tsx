import * as React from 'react';
import { cva, type VariantProps } from 'class-variance-authority';
import { cn } from '@/lib/cn';

const buttonVariants = cva(
  'inline-flex items-center justify-center gap-1.5 rounded-md font-medium whitespace-nowrap select-none transition-colors duration-120 focus-visible:outline-2 focus-visible:outline-accent focus-visible:outline-offset-2 disabled:opacity-50 disabled:pointer-events-none cursor-pointer',
  {
    variants: {
      variant: {
        primary: 'bg-accent text-ink-inverse hover:bg-accent-hover border border-transparent shadow-sm',
        secondary: 'bg-surface text-ink border border-border hover:bg-subtle hover:border-border-strong shadow-sm',
        ghost: 'bg-transparent text-ink-secondary border border-transparent hover:bg-hover hover:text-ink',
        danger: 'bg-danger text-ink-inverse hover:opacity-90 border border-transparent shadow-sm',
        'danger-soft': 'bg-danger-soft text-danger-text border border-danger-border hover:opacity-90',
      },
      size: {
        sm: 'h-[26px] px-2.5 text-xs',
        md: 'h-[32px] px-3 text-sm',
        lg: 'h-[36px] px-4 text-sm',
      },
      iconOnly: {
        true: 'px-0 aspect-square',
        false: '',
      },
    },
    defaultVariants: {
      variant: 'secondary',
      size: 'md',
      iconOnly: false,
    },
  },
);

export interface ButtonProps
  extends React.ButtonHTMLAttributes<HTMLButtonElement>,
    VariantProps<typeof buttonVariants> {
  loading?: boolean;
}

export const Button = React.forwardRef<HTMLButtonElement, ButtonProps>(
  ({ className, variant, size, iconOnly, loading, disabled, type = 'button', children, ...props }, ref) => (
    <button
      ref={ref}
      type={type}
      disabled={disabled || loading}
      aria-busy={loading || undefined}
      className={cn(buttonVariants({ variant, size, iconOnly }), className)}
      {...props}
    >
      {loading && (
        <span
          aria-hidden="true"
          className="h-3.5 w-3.5 animate-spin rounded-full border-2 border-current border-t-transparent"
        />
      )}
      {children}
    </button>
  ),
);
Button.displayName = 'Button';
