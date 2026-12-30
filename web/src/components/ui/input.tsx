import * as React from 'react';
import { cn } from '@/lib/cn';

export interface InputProps extends React.InputHTMLAttributes<HTMLInputElement> {
  invalid?: boolean;
  mono?: boolean;
}

export const Input = React.forwardRef<HTMLInputElement, InputProps>(
  ({ className, invalid, mono, ...props }, ref) => (
    <input
      ref={ref}
      aria-invalid={invalid || undefined}
      className={cn(
        'h-[32px] w-full rounded-md border bg-surface px-3 text-sm text-ink placeholder:text-ink-muted transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-accent/30 disabled:cursor-not-allowed disabled:bg-subtle disabled:text-ink-muted',
        invalid ? 'border-danger focus-visible:border-danger' : 'border-border focus-visible:border-accent',
        mono && 'sb-tabular-mono',
        className,
      )}
      {...props}
    />
  ),
);
Input.displayName = 'Input';

export interface InputGroupProps {
  id?: string;
  value: number | null;
  onChange: (value: number | null) => void;
  unit?: string;
  allowUnlimited?: boolean;
  defaultNumeric?: number;
  min?: number;
  max?: number;
  step?: number | 'any';
  placeholder?: string;
  invalid?: boolean;
}

export function InputGroup({
  id,
  value,
  onChange,
  unit,
  allowUnlimited = false,
  defaultNumeric,
  min = 1,
  placeholder,
  invalid,
}: InputGroupProps) {
  const isUnlimited = allowUnlimited && value === null;
  const fallbackValue = defaultNumeric ?? min;
  const lastNumericRef = React.useRef<number>(value ?? fallbackValue);
  const [draft, setDraft] = React.useState<string>(value === null ? '' : String(value));

  React.useEffect(() => {
    if (value === null) {
      setDraft('');
      return;
    }
    lastNumericRef.current = value;
    setDraft((prev) => {
      const trimmed = prev.trim();
      if (trimmed === '' || trimmed.endsWith('.') || /^0\.0+$/.test(trimmed)) {
        const parsed = Number(trimmed);
        if (trimmed !== '' && Number.isFinite(parsed) && parsed === value) {
          return prev;
        }
      }
      const parsedPrev = Number(trimmed);
      if (trimmed !== '' && Number.isFinite(parsedPrev) && parsedPrev === value) {
        return prev;
      }
      return String(value);
    });
  }, [value]);

  return (
    <div
      className={cn(
        'flex h-[32px] w-full items-center overflow-hidden rounded-md border bg-surface transition-colors focus-within:border-accent focus-within:ring-2 focus-within:ring-accent/20',
        invalid ? 'border-danger' : 'border-border',
        isUnlimited && 'bg-subtle',
      )}
    >
      <input
        id={id}
        type="text"
        inputMode="decimal"
        disabled={isUnlimited}
        value={isUnlimited ? '' : draft}
        placeholder={isUnlimited ? '不限' : placeholder}
        onChange={(e) => {
          const raw = e.target.value;
          if (raw === '' || raw === '-' || /^-?\d*\.?\d*$/.test(raw)) {
            setDraft(raw);
            if (raw === '' || raw === '-' || raw === '.' || raw.endsWith('.')) {
              return;
            }
            const num = Number(raw);
            if (Number.isFinite(num)) {
              onChange(num);
            }
          }
        }}
        onBlur={() => {
          if (isUnlimited) return;
          const trimmed = draft.trim();
          const parsed = Number(trimmed);
          if (trimmed === '' || !Number.isFinite(parsed)) {
            const restored = value ?? lastNumericRef.current ?? fallbackValue;
            setDraft(String(restored));
            onChange(restored);
            return;
          }
          setDraft(String(parsed));
          if (parsed !== value) {
            onChange(parsed);
          }
        }}
        className="sb-tabular-mono h-full w-full border-0 bg-transparent px-3 text-right text-sm text-ink placeholder:text-ink-muted focus:outline-none disabled:cursor-not-allowed"
      />
      {unit && (
        <span className="sb-tabular-mono flex h-full shrink-0 items-center border-l border-border-subtle bg-subtle px-2.5 text-xs text-ink-secondary">
          {unit}
        </span>
      )}
      {allowUnlimited && (
        <button
          type="button"
          aria-pressed={isUnlimited}
          onClick={() => {
            if (isUnlimited) {
              const restored =
                lastNumericRef.current >= min ? lastNumericRef.current : fallbackValue;
              setDraft(String(restored));
              onChange(restored);
            } else {
              setDraft('');
              onChange(null);
            }
          }}
          className={cn(
            'flex h-full shrink-0 cursor-pointer items-center border-l border-border-subtle px-2.5 text-xs font-medium transition-colors',
            isUnlimited
              ? 'bg-accent-soft text-accent'
              : 'bg-surface text-ink-secondary hover:bg-hover hover:text-ink',
          )}
        >
          不限
        </button>
      )}
    </div>
  );
}
