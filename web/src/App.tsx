import * as React from 'react';
import {
  getStoredAdminToken,
  onAuthRequired,
  onServiceUnavailable,
  setStoredAdminToken,
} from '@/api/client';
import { TooltipProvider } from '@/components/ui/tooltip';
import { ToastProvider, useToast } from '@/components/ui/toast';
import { AdminTokenModal } from '@/components/layout/AdminTokenModal';
import { TopNavShell, type NavViewId } from '@/components/layout/TopNavShell';
import { AccountQuotaPage } from '@/pages/AccountQuotaPage';
import { DashboardPage } from '@/pages/DashboardPage';
import { DesignSystemPage } from '@/pages/DesignSystemPage';
import { GroupsPage } from '@/pages/GroupsPage';
import { ProvidersPage } from '@/pages/ProvidersPage';
import { RecordsPage } from '@/pages/RecordsPage';
import { SettingsPage } from '@/pages/SettingsPage';
import { UsersKeysPage } from '@/pages/UsersKeysPage';

const THEME_STORAGE_KEY = 'sb-theme';

function parseHash(): { view: NavViewId; userId?: number; modelId?: number } {
  const raw = window.location.hash.replace(/^#\/?/, '');
  const [pathPart, queryPart] = raw.split('?');
  const validViews: NavViewId[] = [
    'dashboard',
    'account-quota',
    'records',
    'groups',
    'providers',
    'users-keys',
    'settings',
    'design-system',
  ];
  const view = validViews.includes(pathPart as NavViewId)
    ? (pathPart as NavViewId)
    : 'dashboard';
  const params = new URLSearchParams(queryPart ?? '');
  const userId = params.get('userId') ? Number(params.get('userId')) : undefined;
  const modelId = params.get('modelId') ? Number(params.get('modelId')) : undefined;
  return { view, userId, modelId };
}

function AppShell() {
  const { pushToast } = useToast();
  const [route, setRoute] = React.useState(parseHash);
  const [theme, setTheme] = React.useState<'light' | 'dark'>(() => {
    try {
      return localStorage.getItem(THEME_STORAGE_KEY) === 'dark' ? 'dark' : 'light';
    } catch {
      return 'light';
    }
  });
  const [adminToken, setAdminToken] = React.useState<string>(() => getStoredAdminToken());
  const [tokenModalOpen, setTokenModalOpen] = React.useState(false);
  const [authVersion, setAuthVersion] = React.useState(0);

  React.useEffect(() => {
    document.documentElement.setAttribute('data-theme', theme);
    try {
      localStorage.setItem(THEME_STORAGE_KEY, theme);
    } catch {
      // ignore
    }
  }, [theme]);

  React.useEffect(() => {
    const onHash = () => setRoute(parseHash());
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  }, []);

  React.useEffect(() => {
    const offAuth = onAuthRequired(() => {
      setTokenModalOpen(true);
      pushToast({
        tone: 'warning',
        title: '需要管理员鉴权 (100002)',
        detail: '请输入有效的 ADMIN_TOKEN 后重试。',
      });
    });
    const off503 = onServiceUnavailable((msg) => {
      pushToast({
        tone: 'danger',
        title: '503 服务依赖不可用 (#500001)',
        detail: msg,
      });
    });
    return () => {
      offAuth();
      off503();
    };
  }, [pushToast]);

  const navigate = (view: NavViewId, query?: { userId?: number; modelId?: number }) => {
    const qs = new URLSearchParams();
    if (query?.userId) qs.set('userId', String(query.userId));
    if (query?.modelId) qs.set('modelId', String(query.modelId));
    const nextHash = qs.toString() ? `#/${view}?${qs.toString()}` : `#/${view}`;
    window.location.hash = nextHash;
    window.scrollTo({ top: 0 });
  };

  return (
    <>
      <TopNavShell
        activeView={route.view}
        onNavigate={(v) => navigate(v)}
        theme={theme}
        onThemeChange={setTheme}
        hasToken={adminToken.length > 0}
        onOpenTokenModal={() => setTokenModalOpen(true)}
      >
        {route.view === 'dashboard' && (
          <DashboardPage
            key={`dashboard-${authVersion}`}
            theme={theme}
            onNavigateRecords={(f) => navigate('records', f)}
            onNavigateSettings={() => navigate('settings')}
          />
        )}
        {route.view === 'account-quota' && (
          <AccountQuotaPage
            key={`account-quota-${authVersion}`}
            theme={theme}
            onNavigateRecords={(f) => navigate('records', f)}
            onNavigateSettings={() => navigate('settings')}
          />
        )}
        {route.view === 'records' && (
          <RecordsPage
            key={`records-${authVersion}`}
            initialFilter={{ userId: route.userId, modelId: route.modelId }}
          />
        )}
        {route.view === 'groups' && <GroupsPage key={`groups-${authVersion}`} />}
        {route.view === 'providers' && <ProvidersPage key={`providers-${authVersion}`} />}
        {route.view === 'users-keys' && <UsersKeysPage key={`users-keys-${authVersion}`} />}
        {route.view === 'settings' && (
          <SettingsPage
            key={`settings-${authVersion}`}
            onOpenTokenModal={() => setTokenModalOpen(true)}
          />
        )}
        {route.view === 'design-system' && <DesignSystemPage />}
      </TopNavShell>

      <AdminTokenModal
        open={tokenModalOpen}
        onOpenChange={setTokenModalOpen}
        currentToken={adminToken}
        onSave={(next) => {
          setStoredAdminToken(next);
          setAdminToken(next.trim());
          setAuthVersion((v) => v + 1);
          pushToast({
            tone: 'info',
            title: next.trim() ? 'ADMIN_TOKEN 已更新' : '已清除本地令牌（切换内网免登）',
          });
        }}
      />
    </>
  );
}

export default function App() {
  return (
    <TooltipProvider>
      <ToastProvider>
        <AppShell />
      </ToastProvider>
    </TooltipProvider>
  );
}
