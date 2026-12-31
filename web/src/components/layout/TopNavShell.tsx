import * as React from 'react';
import { Moon, Sun } from 'lucide-react';
import { cn } from '@/lib/cn';
import { StatusDot } from '@/components/ui/badge';

export type NavViewId =
  | 'dashboard'
  | 'account-quota'
  | 'records'
  | 'groups'
  | 'providers'
  | 'users-keys'
  | 'settings'
  | 'design-system';

const PRIMARY_NAV: Array<{ id: Exclude<NavViewId, 'design-system'>; label: string }> = [
  { id: 'dashboard', label: '限流大盘' },
  { id: 'account-quota', label: '额度监控' },
  { id: 'records', label: '使用记录' },
  { id: 'groups', label: '用户组与容量' },
  { id: 'providers', label: '供应商与模型' },
  { id: 'users-keys', label: '用户 / Key / 额度' },
  { id: 'settings', label: '系统设置' },
];

export function TopNavShell({
  activeView,
  onNavigate,
  theme,
  onThemeChange,
  hasToken,
  onOpenTokenModal,
  children,
}: {
  activeView: NavViewId;
  onNavigate: (view: NavViewId) => void;
  theme: 'light' | 'dark';
  onThemeChange: (next: 'light' | 'dark') => void;
  hasToken: boolean;
  onOpenTokenModal: () => void;
  children: React.ReactNode;
}) {
  return (
    <div className="flex min-h-screen flex-col bg-canvas text-ink">
      <header className="sticky top-0 z-[var(--sb-z-sidebar)] h-[var(--sb-topbar-h)] w-full border-b border-border bg-header backdrop-blur-[10px]">
        <div className="mx-auto flex h-full w-full max-w-[var(--sb-max-w)] items-center justify-between gap-4 px-6">
          <div className="flex h-full min-w-0 items-center gap-6">
            <a
              href="#/dashboard"
              onClick={(e) => {
                e.preventDefault();
                onNavigate('dashboard');
              }}
              className="flex shrink-0 items-center gap-2.5 text-ink hover:opacity-90"
            >
              <svg
                className="h-6 w-6 text-accent"
                fill="none"
                viewBox="0 0 24 24"
                aria-hidden="true"
              >
                <rect width="24" height="24" rx="5" fill="currentColor" fillOpacity="0.1" />
                <path
                  d="M6 7.5L13.5 5.5L18.5 9.5L15.5 14L18 18.5H11.5L9.5 14L5.5 11.5L6 7.5Z"
                  stroke="currentColor"
                  strokeLinejoin="round"
                  strokeWidth="1.75"
                />
                <circle cx="13" cy="9.5" r="1" fill="currentColor" />
              </svg>
              <span className="text-base font-semibold tracking-tight text-ink">
                Shoebill Gateway
              </span>
              <span className="sb-tabular-mono rounded-xs border border-border bg-subtle px-1.5 py-0.5 text-2xs font-medium text-ink-secondary">
                v0.4
              </span>
            </a>

            <nav aria-label="主导航" className="flex h-full items-center gap-0.5 overflow-x-auto">
              {PRIMARY_NAV.map((item) => {
                const active = activeView === item.id;
                return (
                  <button
                    key={item.id}
                    type="button"
                    aria-current={active ? 'page' : undefined}
                    onClick={() => onNavigate(item.id)}
                    className={cn(
                      'relative flex h-full shrink-0 cursor-pointer items-center px-2.5 text-sm transition-colors duration-120',
                      active
                        ? 'font-semibold text-accent'
                        : 'font-medium text-ink-secondary hover:text-ink',
                    )}
                  >
                    <span className="rounded-sm px-1.5 py-1 hover:bg-hover">{item.label}</span>
                    {active && (
                      <span
                        aria-hidden="true"
                        className="absolute inset-x-2.5 bottom-0 h-[2px] rounded-t-xs bg-accent"
                      />
                    )}
                  </button>
                );
              })}
            </nav>
          </div>

          <div className="flex shrink-0 items-center gap-2">
            <button
              type="button"
              onClick={onOpenTokenModal}
              className={cn(
                'inline-flex h-[28px] cursor-pointer items-center gap-1.5 rounded-pill border px-2.5 text-xs font-medium transition-colors',
                hasToken
                  ? 'border-success-border bg-success-soft text-success-text'
                  : 'border-border bg-surface text-ink-secondary hover:bg-subtle hover:text-ink',
              )}
              title="配置管理接口 ADMIN_TOKEN"
            >
              <StatusDot tone={hasToken ? 'success' : 'neutral'} />
              <span>{hasToken ? 'Token 已配置' : '内网免登'}</span>
            </button>

            <div
              role="group"
              aria-label="深浅色主题切换"
              className="inline-flex items-center rounded-md border border-border bg-subtle p-0.5"
            >
              <button
                type="button"
                aria-pressed={theme === 'light'}
                onClick={() => onThemeChange('light')}
                className={cn(
                  'inline-flex h-[24px] cursor-pointer items-center gap-1 rounded-xs px-2 text-xs font-medium transition-colors',
                  theme === 'light'
                    ? 'bg-surface text-ink shadow-sm'
                    : 'text-ink-muted hover:text-ink',
                )}
              >
                <Sun className="h-3.5 w-3.5" aria-hidden="true" />
                <span>浅色</span>
              </button>
              <button
                type="button"
                aria-pressed={theme === 'dark'}
                onClick={() => onThemeChange('dark')}
                className={cn(
                  'inline-flex h-[24px] cursor-pointer items-center gap-1 rounded-xs px-2 text-xs font-medium transition-colors',
                  theme === 'dark'
                    ? 'bg-surface text-ink shadow-sm'
                    : 'text-ink-muted hover:text-ink',
                )}
              >
                <Moon className="h-3.5 w-3.5" aria-hidden="true" />
                <span>深色</span>
              </button>
            </div>

            <span aria-hidden="true" className="h-[18px] w-px bg-border" />

            <button
              type="button"
              aria-pressed={activeView === 'design-system'}
              onClick={() => onNavigate(activeView === 'design-system' ? 'dashboard' : 'design-system')}
              className={cn(
                'inline-flex h-[28px] cursor-pointer items-center rounded-md border px-2.5 text-xs font-medium transition-colors',
                activeView === 'design-system'
                  ? 'border-accent-border bg-accent-soft text-accent'
                  : 'border-border bg-surface text-ink-secondary hover:bg-subtle hover:text-ink',
              )}
            >
              设计规范
            </button>
          </div>
        </div>
      </header>

      <main className="mx-auto w-full max-w-[var(--sb-max-w)] flex-1 px-6 py-5">{children}</main>
    </div>
  );
}
