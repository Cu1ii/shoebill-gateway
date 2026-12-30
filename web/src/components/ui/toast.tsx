import * as React from 'react';
import { AlertCircle, CheckCircle2, Info, X } from 'lucide-react';
import { cn } from '@/lib/cn';

type ToastTone = 'success' | 'danger' | 'info' | 'warning';

interface ToastItem {
  id: number;
  tone: ToastTone;
  title: string;
  detail?: string;
}

interface ToastContextValue {
  pushToast: (toast: Omit<ToastItem, 'id'>) => void;
}

const ToastContext = React.createContext<ToastContextValue | null>(null);

export function ToastProvider({ children }: { children: React.ReactNode }) {
  const [items, setItems] = React.useState<ToastItem[]>([]);
  const seqRef = React.useRef(1);

  const pushToast = React.useCallback((toast: Omit<ToastItem, 'id'>) => {
    const id = seqRef.current++;
    setItems((prev) => [...prev.slice(-3), { ...toast, id }]);
    window.setTimeout(() => {
      setItems((prev) => prev.filter((item) => item.id !== id));
    }, 3800);
  }, []);

  return (
    <ToastContext.Provider value={{ pushToast }}>
      {children}
      <div
        aria-live="polite"
        className="fixed bottom-4 right-4 z-[var(--sb-z-toast)] flex w-[340px] max-w-[calc(100vw-24px)] flex-col gap-2"
      >
        {items.map((item) => {
          const toneStyle: Record<ToastTone, string> = {
            success: 'border-success-border bg-elevated text-ink',
            danger: 'border-danger-border bg-elevated text-ink',
            warning: 'border-warning-border bg-elevated text-ink',
            info: 'border-queued-border bg-elevated text-ink',
          };
          const Icon =
            item.tone === 'success' ? CheckCircle2 : item.tone === 'info' ? Info : AlertCircle;
          const iconColor =
            item.tone === 'success'
              ? 'text-success'
              : item.tone === 'danger'
                ? 'text-danger'
                : item.tone === 'warning'
                  ? 'text-warning'
                  : 'text-queued';
          return (
            <div
              key={item.id}
              className={cn(
                'flex items-start gap-2.5 rounded-md border p-3 shadow-popover',
                toneStyle[item.tone],
              )}
            >
              <Icon className={cn('mt-0.5 h-4 w-4 shrink-0', iconColor)} aria-hidden="true" />
              <div className="min-w-0 flex-1">
                <div className="text-xs font-semibold text-ink">{item.title}</div>
                {item.detail && <div className="mt-0.5 text-xs text-ink-secondary">{item.detail}</div>}
              </div>
              <button
                type="button"
                aria-label="关闭通知"
                onClick={() => setItems((prev) => prev.filter((t) => t.id !== item.id))}
                className="cursor-pointer rounded p-0.5 text-ink-muted hover:bg-hover hover:text-ink"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            </div>
          );
        })}
      </div>
    </ToastContext.Provider>
  );
}

export function useToast() {
  const ctx = React.useContext(ToastContext);
  if (!ctx) {
    throw new Error('useToast must be used inside ToastProvider');
  }
  return ctx;
}
