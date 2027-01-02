import * as React from 'react';
import {
  AlertTriangle,
  ExternalLink,
  KeyRound,
  RefreshCw,
  RotateCcw,
  ShieldCheck,
  Trash2,
  Wallet,
} from 'lucide-react';
import { GatewayClientError, gatewayApi } from '@/api/client';
import { ERROR_CODE_DICTIONARY } from '@/api/errorCodes';
import type {
  AccountHealthStatus,
  AuthType,
  BillingMode,
  CredentialStatus,
  EntitlementWindowItem,
  ModelConfig,
  OAuthAuthorizeResponse,
  Provider,
  ProviderKey,
  ResourceStatus,
  SupplierBalanceLedgerItem,
  SupplierBalanceView,
  UpstreamProtocol,
} from '@/api/types';
import { cn } from '@/lib/cn';
import { formatPricePerMillion, formatUsd, hasAtMostDecimals } from '@/lib/format';
import { Badge, StatusDot } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardBody, CardHeader, CardTitle } from '@/components/ui/card';
import { ConfirmDialog, Dialog, DrawerContent, ModalContent } from '@/components/ui/dialog';
import { Input, InputGroup } from '@/components/ui/input';
import { Select } from '@/components/ui/select';
import { Switch } from '@/components/ui/switch';
import { useToast } from '@/components/ui/toast';

const DATE_TIME_REGEX = /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/;

const BILLING_LABELS: Record<BillingMode, { label: string; variant: 'queued' | 'warning' }> = {
  PAY_AS_YOU_GO: { label: '按量', variant: 'queued' },
  SUBSCRIPTION: { label: '订阅', variant: 'warning' },
};

const PROTOCOL_OPTIONS: Array<{ value: UpstreamProtocol; label: string; entry: string; auth: AuthType }> = [
  { value: 'OPENAI_CHAT', label: 'OPENAI_CHAT', entry: 'Chat', auth: 'API_KEY' },
  { value: 'OPENAI_RESPONSES', label: 'OPENAI_RESPONSES', entry: 'Chat', auth: 'API_KEY' },
  { value: 'CODEX_RESPONSES', label: 'CODEX_RESPONSES', entry: 'Chat', auth: 'OAUTH' },
  { value: 'SYSTEM_ONE', label: 'SYSTEM_ONE', entry: 'System One', auth: 'API_KEY' },
];

const HEALTH_META: Record<
  AccountHealthStatus,
  { label: string; variant: 'success' | 'warning' | 'danger' | 'neutral' | 'queued' }
> = {
  AVAILABLE: { label: '可调度', variant: 'success' },
  COOLDOWN: { label: '冷却中', variant: 'warning' },
  UNHEALTHY: { label: '不健康', variant: 'danger' },
  INSUFFICIENT_BALANCE: { label: '余额不足', variant: 'danger' },
  QUOTA_EXHAUSTED: { label: '权益耗尽', variant: 'danger' },
  TOKEN_EXPIRED: { label: '凭证过期', variant: 'danger' },
  DISABLED: { label: '已停用', variant: 'neutral' },
  PROBING: { label: '探测中', variant: 'queued' },
};

const CREDENTIAL_META: Record<
  CredentialStatus,
  { label: string; variant: 'success' | 'warning' | 'danger' }
> = {
  VALID: { label: 'VALID', variant: 'success' },
  REFRESHING_FAILED: { label: 'REFRESHING_FAILED', variant: 'warning' },
  REAUTH_REQUIRED: { label: 'REAUTH_REQUIRED', variant: 'danger' },
};

const LEDGER_META: Record<string, { label: string; variant: 'queued' | 'success' | 'warning' | 'neutral' }> = {
  API_SETTLE: { label: 'API_SETTLE', variant: 'queued' },
  SUBSCRIPTION_USAGE: { label: 'SUBSCRIPTION_USAGE', variant: 'warning' },
  TOPUP: { label: 'TOPUP', variant: 'success' },
  RESET: { label: 'RESET', variant: 'warning' },
};

function requiredAuthForProtocol(protocol: UpstreamProtocol): AuthType {
  return protocol === 'CODEX_RESPONSES' ? 'OAUTH' : 'API_KEY';
}

function entryLabelForProtocol(protocol: UpstreamProtocol): string {
  return protocol === 'SYSTEM_ONE' ? 'System One' : 'Chat';
}

function formatError(err: unknown): { code: string; message: string } {
  if (err instanceof GatewayClientError) {
    const dictLabel = ERROR_CODE_DICTIONARY.find((item) => item.code === err.code)?.label;
    return { code: err.code, message: dictLabel ? `${dictLabel}：${err.message}` : err.message };
  }
  return { code: 'unknown', message: err instanceof Error ? err.message : '请求失败，请稍后重试' };
}

function shouldSilenceError(err: unknown): boolean {
  return err instanceof GatewayClientError && (err.status === 401 || err.code === '500001');
}

interface ProviderFormState {
  name: string;
  baseUrl: string;
  billingMode: BillingMode;
  upstreamProtocol: UpstreamProtocol;
  authType: AuthType;
  priceMultiplier: string;
  balanceScopeCode: string;
  balanceUsd: string;
  supportsCancel: boolean;
  status: ResourceStatus;
}

interface KeyFormState {
  name: string;
  apiKey: string;
  priority: string;
  weight: string;
  maxConcurrency: string;
  balanceScopeCode: string;
  credentialExpiresTime: string;
}

interface ModelFormState {
  modelCode: string;
  upstreamModel: string;
  providerId: string;
  priority: number;
  totalConcurrency: number;
  defaultUserConcurrency: number;
  totalRpm: number | null;
  totalTpm: number | null;
  maxOutputTokens: number;
  maxExecSeconds: number;
  maxWaitSeconds: number;
  inputPricePerMillion: number;
  cachedInputPricePerMillion: number;
  outputPricePerMillion: number;
  status: ResourceStatus;
}

interface EntitlementFormState {
  resourceCode: string;
  windowCode: string;
  unit: string;
  usedValue: string;
  limitValue: string;
  usedPercent: string;
  resetTime: string;
  status: 'ACTIVE' | 'EXHAUSTED';
}

const EMPTY_KEY_FORM: KeyFormState = {
  name: '',
  apiKey: '',
  priority: '100',
  weight: '100',
  maxConcurrency: '',
  balanceScopeCode: '',
  credentialExpiresTime: '',
};

const EMPTY_ENTITLEMENT_FORM: EntitlementFormState = {
  resourceCode: 'codex',
  windowCode: '5h',
  unit: 'PERCENT',
  usedValue: '',
  limitValue: '',
  usedPercent: '',
  resetTime: '',
  status: 'ACTIVE',
};

export function ProvidersPage() {
  const { pushToast } = useToast();

  const [providers, setProviders] = React.useState<Provider[]>([]);
  const [models, setModels] = React.useState<ModelConfig[]>([]);
  const [balanceMap, setBalanceMap] = React.useState<Record<number, SupplierBalanceView>>({});
  const [loading, setLoading] = React.useState(true);
  const [refreshing, setRefreshing] = React.useState(false);

  // Provider create / edit modal
  const [providerModalOpen, setProviderModalOpen] = React.useState(false);
  const [editingProviderId, setEditingProviderId] = React.useState<number | null>(null);
  const [providerForm, setProviderForm] = React.useState<ProviderFormState>({
    name: '',
    baseUrl: '',
    billingMode: 'PAY_AS_YOU_GO',
    upstreamProtocol: 'OPENAI_CHAT',
    authType: 'API_KEY',
    priceMultiplier: '1',
    balanceScopeCode: '',
    balanceUsd: '',
    supportsCancel: true,
    status: 'active',
  });
  const [savingProvider, setSavingProvider] = React.useState(false);

  // Provider delete confirm
  const [deleteProviderTarget, setDeleteProviderTarget] = React.useState<Provider | null>(null);
  const [deletingProvider, setDeletingProvider] = React.useState(false);

  // API Key account modal
  const [keyModalProvider, setKeyModalProvider] = React.useState<Provider | null>(null);
  const [keyForm, setKeyForm] = React.useState<KeyFormState>(EMPTY_KEY_FORM);
  const [savingKey, setSavingKey] = React.useState(false);

  // Account status / delete / manual refresh
  const [togglingKeyId, setTogglingKeyId] = React.useState<number | null>(null);
  const [resettingHealthId, setResettingHealthId] = React.useState<number | null>(null);
  const [refreshingAccountCode, setRefreshingAccountCode] = React.useState<string | null>(null);
  const [deleteKeyTarget, setDeleteKeyTarget] = React.useState<ProviderKey | null>(null);
  const [deletingKey, setDeletingKey] = React.useState(false);

  // OAuth authorize / re-authorize modal
  const [oauthTarget, setOauthTarget] = React.useState<{
    provider: Provider;
    account?: ProviderKey;
  } | null>(null);
  const [oauthAuth, setOauthAuth] = React.useState<OAuthAuthorizeResponse | null>(null);
  const [oauthCallbackInput, setOauthCallbackInput] = React.useState('');
  const [oauthErrorHint, setOauthErrorHint] = React.useState<string | null>(null);
  const [oauthLoadingAuth, setOauthLoadingAuth] = React.useState(false);
  const [oauthExchanging, setOauthExchanging] = React.useState(false);
  const [oauthRemainingSec, setOauthRemainingSec] = React.useState(0);

  // Pay-as-you-go balance & ledger drawer
  const [balanceDrawerProvider, setBalanceDrawerProvider] = React.useState<Provider | null>(null);
  const [balanceSnapshot, setBalanceSnapshot] = React.useState<SupplierBalanceView | null>(null);
  const [balanceLedger, setBalanceLedger] = React.useState<SupplierBalanceLedgerItem[]>([]);
  const [balanceLoading, setBalanceLoading] = React.useState(false);
  const [adjustAction, setAdjustAction] = React.useState<'topup' | 'set'>('topup');
  const [adjustAmount, setAdjustAmount] = React.useState('');
  const [adjustRemark, setAdjustRemark] = React.useState('');
  const [adjustingBalance, setAdjustingBalance] = React.useState(false);

  // Subscription account entitlements drawer
  const [entitlementTarget, setEntitlementTarget] = React.useState<{
    provider: Provider;
    account: ProviderKey;
  } | null>(null);
  const [entitlements, setEntitlements] = React.useState<EntitlementWindowItem[]>([]);
  const [entitlementLoading, setEntitlementLoading] = React.useState(false);
  const [entitlementForm, setEntitlementForm] =
    React.useState<EntitlementFormState>(EMPTY_ENTITLEMENT_FORM);
  const [savingEntitlement, setSavingEntitlement] = React.useState(false);

  // Model capacity drawer
  const [modelDrawerOpen, setModelDrawerOpen] = React.useState(false);
  const [editingModelId, setEditingModelId] = React.useState<number | null>(null);
  const [modelForm, setModelForm] = React.useState<ModelFormState | null>(null);
  const [savingModel, setSavingModel] = React.useState(false);

  const loadBalanceSnapshots = React.useCallback(async (pList: Provider[]) => {
    const paygProviders = pList.filter((p) => p.billingMode === 'PAY_AS_YOU_GO');
    if (paygProviders.length === 0) {
      setBalanceMap({});
      return;
    }
    const results = await Promise.allSettled(
      paygProviders.map(async (p) => [p.id, await gatewayApi.getSupplierBalance(p.id)] as const),
    );
    const next: Record<number, SupplierBalanceView> = {};
    for (const r of results) {
      if (r.status === 'fulfilled') {
        next[r.value[0]] = r.value[1];
      }
    }
    setBalanceMap(next);
  }, []);

  const loadAll = React.useCallback(
    async (silent = false) => {
      if (silent) setRefreshing(true);
      else setLoading(true);
      try {
        const [pList, mList] = await Promise.all([gatewayApi.getProviders(), gatewayApi.getModels()]);
        setProviders(pList);
        setModels(mList);
        void loadBalanceSnapshots(pList);
      } catch (err) {
        if (shouldSilenceError(err)) return;
        const info = formatError(err);
        pushToast({ tone: 'danger', title: `加载配置失败 (${info.code})`, detail: info.message });
      } finally {
        setLoading(false);
        setRefreshing(false);
      }
    },
    [loadBalanceSnapshots, pushToast],
  );

  React.useEffect(() => {
    void loadAll();
  }, [loadAll]);

  // Countdown for OAuth state TTL
  React.useEffect(() => {
    if (!oauthAuth || oauthRemainingSec <= 0) return;
    const timer = window.setInterval(() => {
      setOauthRemainingSec((prev) => (prev > 0 ? prev - 1 : 0));
    }, 1000);
    return () => window.clearInterval(timer);
  }, [oauthAuth, oauthRemainingSec]);

  const openCreateProvider = () => {
    setEditingProviderId(null);
    setProviderForm({
      name: '',
      baseUrl: '',
      billingMode: 'PAY_AS_YOU_GO',
      upstreamProtocol: 'OPENAI_CHAT',
      authType: 'API_KEY',
      priceMultiplier: '1',
      balanceScopeCode: '',
      balanceUsd: '',
      supportsCancel: true,
      status: 'active',
    });
    setProviderModalOpen(true);
  };

  const openEditProvider = (p: Provider) => {
    setEditingProviderId(p.id);
    setProviderForm({
      name: p.name,
      baseUrl: p.baseUrl,
      billingMode: p.billingMode,
      upstreamProtocol: p.upstreamProtocol,
      authType: p.authType,
      priceMultiplier: String(p.priceMultiplier ?? 1),
      balanceScopeCode: p.balanceScopeCode ?? '',
      balanceUsd: '',
      supportsCancel: p.supportsCancel,
      status: p.status,
    });
    setProviderModalOpen(true);
  };

  const handleSaveProvider = async () => {
    const trimmedName = providerForm.name.trim();
    const trimmedUrl = providerForm.baseUrl.trim();
    if (!trimmedName || !/^https?:\/\//.test(trimmedUrl) || trimmedUrl.length > 255) {
      pushToast({
        tone: 'warning',
        title: '参数校验失败',
        detail: '请填写供应商名称，Base URL 需以 http:// 或 https:// 开头且不超过 255 字符',
      });
      return;
    }
    const multiplier = Number(providerForm.priceMultiplier);
    if (!Number.isFinite(multiplier) || multiplier <= 0 || !hasAtMostDecimals(multiplier, 6)) {
      pushToast({
        tone: 'warning',
        title: '参数校验失败',
        detail: '价格倍率须为大于 0 的数字（最多 6 位小数）',
      });
      return;
    }
    const requiredAuth = requiredAuthForProtocol(providerForm.upstreamProtocol);
    if (providerForm.authType !== requiredAuth) {
      pushToast({
        tone: 'warning',
        title: '协议与鉴权不兼容',
        detail: `协议 ${providerForm.upstreamProtocol} 仅支持 ${requiredAuth} 鉴权`,
      });
      return;
    }
    let initialBalance: number | null | undefined;
    if (editingProviderId === null && providerForm.billingMode === 'PAY_AS_YOU_GO') {
      const trimmedBal = providerForm.balanceUsd.trim();
      if (trimmedBal !== '') {
        const parsedBal = Number(trimmedBal);
        if (!Number.isFinite(parsedBal) || parsedBal < 0 || !hasAtMostDecimals(parsedBal, 6)) {
          pushToast({
            tone: 'warning',
            title: '参数校验失败',
            detail: '初始余额须为 ≥ 0 的数字（留空表示不限）',
          });
          return;
        }
        initialBalance = parsedBal;
      } else {
        initialBalance = null;
      }
    }

    setSavingProvider(true);
    try {
      if (editingProviderId === null) {
        await gatewayApi.createProvider({
          name: trimmedName,
          baseUrl: trimmedUrl,
          supportsCancel: providerForm.supportsCancel,
          billingMode: providerForm.billingMode,
          authType: providerForm.authType,
          upstreamProtocol: providerForm.upstreamProtocol,
          priceMultiplier: multiplier,
          balanceScopeCode: providerForm.balanceScopeCode.trim() || undefined,
          ...(providerForm.billingMode === 'PAY_AS_YOU_GO' ? { balanceUsd: initialBalance } : {}),
        });
        pushToast({ tone: 'success', title: `供应商「${trimmedName}」已创建` });
      } else {
        await gatewayApi.updateProvider(editingProviderId, {
          name: trimmedName,
          baseUrl: trimmedUrl,
          supportsCancel: providerForm.supportsCancel,
          status: providerForm.status,
          billingMode: providerForm.billingMode,
          authType: providerForm.authType,
          upstreamProtocol: providerForm.upstreamProtocol,
          priceMultiplier: multiplier,
          balanceScopeCode: providerForm.balanceScopeCode.trim() || undefined,
        });
        pushToast({ tone: 'success', title: `供应商「${trimmedName}」已更新` });
      }
      setProviderModalOpen(false);
      await loadAll(true);
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `保存供应商失败 (${info.code})`, detail: info.message });
    } finally {
      setSavingProvider(false);
    }
  };

  const handleDeleteProvider = async () => {
    if (!deleteProviderTarget) return;
    setDeletingProvider(true);
    try {
      await gatewayApi.deleteProvider(deleteProviderTarget.id);
      pushToast({ tone: 'success', title: `供应商「${deleteProviderTarget.name}」已删除` });
      setDeleteProviderTarget(null);
      await loadAll(true);
    } catch (err) {
      setDeleteProviderTarget(null);
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      if (err instanceof GatewayClientError && err.code === '400005') {
        pushToast({
          tone: 'warning',
          title: '受保护资源禁止删除 (400005)',
          detail: `${err.message}。请先停用或调整关联模型后再删除供应商。`,
        });
      } else {
        pushToast({ tone: 'danger', title: `删除供应商失败 (${info.code})`, detail: info.message });
      }
    } finally {
      setDeletingProvider(false);
    }
  };

  const openAddKeyModal = (provider: Provider) => {
    setKeyModalProvider(provider);
    setKeyForm({
      ...EMPTY_KEY_FORM,
      balanceScopeCode: provider.balanceScopeCode ?? provider.providerCode,
    });
  };

  const handleAddProviderKey = async () => {
    if (!keyModalProvider) return;
    const trimmedKey = keyForm.apiKey.trim();
    if (trimmedKey.length < 8 || trimmedKey.length > 1024) {
      pushToast({ tone: 'warning', title: 'API Key 长度须在 8 ~ 1024 位之间' });
      return;
    }
    const trimmedName = keyForm.name.trim();
    if (trimmedName.length > 64) {
      pushToast({ tone: 'warning', title: '账号名称长度须 ≤ 64 字符' });
      return;
    }
    const priority = keyForm.priority.trim() ? Number(keyForm.priority) : 100;
    const weight = keyForm.weight.trim() ? Number(keyForm.weight) : 100;
    if (!Number.isInteger(priority) || !Number.isInteger(weight) || weight < 1) {
      pushToast({ tone: 'warning', title: '优先级须为整数，权重须为 ≥ 1 的整数' });
      return;
    }
    const maxConcRaw = keyForm.maxConcurrency.trim();
    const maxConcurrency = maxConcRaw === '' ? null : Number(maxConcRaw);
    if (maxConcurrency !== null && (!Number.isInteger(maxConcurrency) || maxConcurrency < 1)) {
      pushToast({ tone: 'warning', title: '单账号并发上限须为 ≥ 1 的整数或留空' });
      return;
    }
    const expiresRaw = keyForm.credentialExpiresTime.trim();
    if (expiresRaw && !DATE_TIME_REGEX.test(expiresRaw)) {
      pushToast({ tone: 'warning', title: '过期时间格式须为 yyyy-MM-dd HH:mm:ss' });
      return;
    }

    setSavingKey(true);
    try {
      await gatewayApi.addProviderKey(keyModalProvider.id, {
        apiKey: trimmedKey,
        name: trimmedName || undefined,
        authType: keyModalProvider.authType,
        priority,
        weight,
        maxConcurrency,
        balanceScopeCode: keyForm.balanceScopeCode.trim() || undefined,
        credentialExpiresTime: expiresRaw || undefined,
      });
      pushToast({
        tone: 'success',
        title: 'API Key 账号已加入资源池',
        detail: `${trimmedName ? `${trimmedName} · ` : ''}掩码 ****${trimmedKey.slice(-4)}`,
      });
      setKeyModalProvider(null);
      setKeyForm(EMPTY_KEY_FORM);
      await loadAll(true);
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `添加账号失败 (${info.code})`, detail: info.message });
    } finally {
      setSavingKey(false);
    }
  };

  const handleToggleKey = async (key: ProviderKey) => {
    const next: ResourceStatus = key.status === 'active' ? 'disabled' : 'active';
    setTogglingKeyId(key.id);
    try {
      await gatewayApi.updateAccountStatus(key.id, { status: next });
      pushToast({
        tone: 'success',
        title: `账号 ${key.name || key.accountCode || key.keyMask} 已${next === 'active' ? '启用' : '停用'}`,
      });
      await loadAll(true);
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `切换账号状态失败 (${info.code})`, detail: info.message });
    } finally {
      setTogglingKeyId(null);
    }
  };

  const handleResetHealth = async (key: ProviderKey) => {
    setResettingHealthId(key.id);
    try {
      await gatewayApi.updateAccountStatus(key.id, { healthStatus: 'AVAILABLE' });
      pushToast({
        tone: 'success',
        title: `账号 ${key.name || key.accountCode} 已重置为 AVAILABLE`,
      });
      await loadAll(true);
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `重置健康状态失败 (${info.code})`, detail: info.message });
    } finally {
      setResettingHealthId(null);
    }
  };

  const handleManualRefreshCredential = async (account: ProviderKey) => {
    if (!account.accountCode) return;
    setRefreshingAccountCode(account.accountCode);
    try {
      const resp = await gatewayApi.refreshAccountCredential(account.accountCode);
      pushToast({
        tone: 'info',
        title: '刷新任务已提交，稍后自动生效',
        detail: `taskId=${resp.taskId} · expectedVersion=${resp.expectedVersion}`,
      });
      window.setTimeout(() => {
        void loadAll(true);
      }, 3000);
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `提交刷新任务失败 (${info.code})`, detail: info.message });
    } finally {
      setRefreshingAccountCode(null);
    }
  };

  const handleDeleteProviderKey = async () => {
    if (!deleteKeyTarget) return;
    setDeletingKey(true);
    try {
      await gatewayApi.deleteProviderKey(deleteKeyTarget.id);
      pushToast({ tone: 'success', title: `账号 ${deleteKeyTarget.keyMask} 已移除` });
      setDeleteKeyTarget(null);
      await loadAll(true);
    } catch (err) {
      setDeleteKeyTarget(null);
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `移除账号失败 (${info.code})`, detail: info.message });
    } finally {
      setDeletingKey(false);
    }
  };

  // OAuth Modal handlers
  const openOAuthModal = (provider: Provider, account?: ProviderKey) => {
    setOauthTarget({ provider, account });
    setOauthAuth(null);
    setOauthCallbackInput('');
    setOauthErrorHint(null);
    setOauthRemainingSec(0);
  };

  const handleGenerateOAuthUrl = async () => {
    if (!oauthTarget) return;
    setOauthLoadingAuth(true);
    setOauthErrorHint(null);
    try {
      const resp = await gatewayApi.authorizeOAuth(
        oauthTarget.provider.providerCode,
        oauthTarget.account?.accountCode,
      );
      setOauthAuth(resp);
      setOauthRemainingSec(resp.expiresInSeconds);
      setOauthCallbackInput('');
      pushToast({ tone: 'success', title: 'OAuth 授权链接已生成', detail: 'state 10 分钟内有效，仅限使用一次' });
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      setOauthErrorHint(`生成授权链接失败 (${info.code})：${info.message}`);
      pushToast({ tone: 'danger', title: `生成授权链接失败 (${info.code})`, detail: info.message });
    } finally {
      setOauthLoadingAuth(false);
    }
  };

  const handleExchangeOAuth = async () => {
    if (!oauthTarget) return;
    const raw = oauthCallbackInput.trim();
    if (!raw) {
      pushToast({ tone: 'warning', title: '请粘贴完整回调 URL 或授权码 code' });
      return;
    }
    setOauthExchanging(true);
    setOauthErrorHint(null);
    try {
      const resp = await gatewayApi.exchangeOAuth(oauthTarget.provider.providerCode, {
        state: oauthAuth?.state,
        code: raw,
      });
      pushToast({
        tone: 'success',
        title: resp.reauthorized ? 'OAuth 重新授权成功' : 'OAuth 账号接入成功',
        detail: `${resp.accountCode} · ${resp.externalIdentity} · ${resp.credentialStatus}`,
      });
      setOauthTarget(null);
      setOauthAuth(null);
      setOauthCallbackInput('');
      await loadAll(true);
    } catch (err) {
      // state 为一次性消费，任何 exchange 失败后清空旧 state，引导重新获取授权链接
      setOauthAuth(null);
      setOauthRemainingSec(0);
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      setOauthErrorHint(`兑换失败 (${info.code})：${info.message}。原 state 已消费，请重新点击「生成授权链接」。`);
      pushToast({ tone: 'danger', title: `OAuth 兑换失败 (${info.code})`, detail: info.message });
    } finally {
      setOauthExchanging(false);
    }
  };

  // Balance & Ledger Drawer handlers
  const loadBalanceDrawerData = React.useCallback(
    async (provider: Provider) => {
      setBalanceLoading(true);
      try {
        const [view, ledger] = await Promise.all([
          gatewayApi.getSupplierBalance(provider.id),
          gatewayApi.getSupplierLedger(provider.id, 50),
        ]);
        setBalanceSnapshot(view);
        setBalanceLedger(ledger);
        setBalanceMap((prev) => ({ ...prev, [provider.id]: view }));
      } catch (err) {
        if (shouldSilenceError(err)) return;
        const info = formatError(err);
        pushToast({ tone: 'danger', title: `加载余额账本失败 (${info.code})`, detail: info.message });
      } finally {
        setBalanceLoading(false);
      }
    },
    [pushToast],
  );

  const openBalanceDrawer = (provider: Provider) => {
    setBalanceDrawerProvider(provider);
    setBalanceSnapshot(balanceMap[provider.id] ?? null);
    setBalanceLedger([]);
    setAdjustAction('topup');
    setAdjustAmount('');
    setAdjustRemark('');
    void loadBalanceDrawerData(provider);
  };

  const handleAdjustBalance = async () => {
    if (!balanceDrawerProvider) return;
    const raw = adjustAmount.trim();
    if (adjustAction === 'topup') {
      const amt = Number(raw);
      if (!raw || !Number.isFinite(amt) || amt <= 0 || !hasAtMostDecimals(amt, 6)) {
        pushToast({ tone: 'warning', title: '充值金额须为大于 0 的数字（最多 6 位小数）' });
        return;
      }
      setAdjustingBalance(true);
      try {
        await gatewayApi.adjustSupplierBalance(balanceDrawerProvider.id, {
          action: 'topup',
          amountUsd: amt,
          remark: adjustRemark.trim() || undefined,
        });
        pushToast({ tone: 'success', title: `已充值 ${formatUsd(amt)}` });
        setAdjustAmount('');
        setAdjustRemark('');
        await loadBalanceDrawerData(balanceDrawerProvider);
        await loadAll(true);
      } catch (err) {
        if (shouldSilenceError(err)) return;
        const info = formatError(err);
        pushToast({ tone: 'danger', title: `余额调整失败 (${info.code})`, detail: info.message });
      } finally {
        setAdjustingBalance(false);
      }
      return;
    }

    // action === 'set'
    let amt: number | null = null;
    if (raw !== '') {
      const parsed = Number(raw);
      if (!Number.isFinite(parsed) || parsed < 0 || !hasAtMostDecimals(parsed, 6)) {
        pushToast({ tone: 'warning', title: '重设金额须为 ≥ 0 的数字或留空表示不限' });
        return;
      }
      amt = parsed;
    }
    setAdjustingBalance(true);
    try {
      await gatewayApi.adjustSupplierBalance(balanceDrawerProvider.id, {
        action: 'set',
        amountUsd: amt,
        remark: adjustRemark.trim() || undefined,
      });
      pushToast({
        tone: 'success',
        title: amt === null ? '已重设为不限余额' : `已重设余额为 ${formatUsd(amt)}`,
      });
      setAdjustAmount('');
      setAdjustRemark('');
      await loadBalanceDrawerData(balanceDrawerProvider);
      await loadAll(true);
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `余额调整失败 (${info.code})`, detail: info.message });
    } finally {
      setAdjustingBalance(false);
    }
  };

  // Entitlements Drawer handlers
  const loadEntitlements = React.useCallback(
    async (accountId: number) => {
      setEntitlementLoading(true);
      try {
        const list = await gatewayApi.getAccountEntitlements(accountId);
        setEntitlements(list);
      } catch (err) {
        if (shouldSilenceError(err)) return;
        const info = formatError(err);
        pushToast({ tone: 'danger', title: `加载权益窗口失败 (${info.code})`, detail: info.message });
      } finally {
        setEntitlementLoading(false);
      }
    },
    [pushToast],
  );

  const openEntitlementDrawer = (provider: Provider, account: ProviderKey) => {
    setEntitlementTarget({ provider, account });
    setEntitlements([]);
    setEntitlementForm({
      ...EMPTY_ENTITLEMENT_FORM,
      resourceCode: provider.upstreamProtocol === 'CODEX_RESPONSES' ? 'codex' : 'subscription',
    });
    void loadEntitlements(account.id);
  };

  const handleSaveEntitlement = async () => {
    if (!entitlementTarget) return;
    if (!entitlementForm.resourceCode.trim() || !entitlementForm.windowCode.trim()) {
      pushToast({ tone: 'warning', title: 'resourceCode 与 windowCode 不能为空' });
      return;
    }
    const resetRaw = entitlementForm.resetTime.trim();
    if (resetRaw && !DATE_TIME_REGEX.test(resetRaw)) {
      pushToast({ tone: 'warning', title: '重置时间格式须为 yyyy-MM-dd HH:mm:ss' });
      return;
    }
    setSavingEntitlement(true);
    try {
      const updated = await gatewayApi.upsertAccountEntitlement(entitlementTarget.account.id, {
        resourceCode: entitlementForm.resourceCode.trim(),
        windowCode: entitlementForm.windowCode.trim(),
        unit: entitlementForm.unit.trim() || 'PERCENT',
        usedValue: entitlementForm.usedValue.trim() ? Number(entitlementForm.usedValue) : undefined,
        limitValue: entitlementForm.limitValue.trim() ? Number(entitlementForm.limitValue) : undefined,
        usedPercent: entitlementForm.usedPercent.trim() ? Number(entitlementForm.usedPercent) : undefined,
        resetTime: resetRaw || null,
        status: entitlementForm.status,
      });
      setEntitlements(updated);
      pushToast({ tone: 'success', title: '权益窗口已保存' });
      await loadAll(true);
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `保存权益窗口失败 (${info.code})`, detail: info.message });
    } finally {
      setSavingEntitlement(false);
    }
  };

  // Model Drawer handlers
  const openCreateModel = () => {
    const firstProvider = providers[0];
    setEditingModelId(null);
    setModelForm({
      modelCode: '',
      upstreamModel: '',
      providerId: firstProvider ? String(firstProvider.id) : '',
      priority: 100,
      totalConcurrency: 50,
      defaultUserConcurrency: 20,
      totalRpm: null,
      totalTpm: null,
      maxOutputTokens: 8192,
      maxExecSeconds: 600,
      maxWaitSeconds: 60,
      inputPricePerMillion: 0,
      cachedInputPricePerMillion: 0,
      outputPricePerMillion: 0,
      status: 'active',
    });
    setModelDrawerOpen(true);
  };

  const openEditModel = (m: ModelConfig) => {
    setEditingModelId(m.id);
    setModelForm({
      modelCode: m.modelCode,
      upstreamModel: m.upstreamModel,
      providerId: String(m.providerId),
      priority: m.priority ?? 100,
      totalConcurrency: m.totalConcurrency,
      defaultUserConcurrency: m.defaultUserConcurrency,
      totalRpm: m.totalRpm,
      totalTpm: m.totalTpm,
      maxOutputTokens: m.maxOutputTokens,
      maxExecSeconds: m.maxExecSeconds,
      maxWaitSeconds: m.maxWaitSeconds,
      inputPricePerMillion: m.inputPricePerMillion ?? 0,
      cachedInputPricePerMillion: m.cachedInputPricePerMillion ?? m.inputPricePerMillion ?? 0,
      outputPricePerMillion: m.outputPricePerMillion ?? 0,
      status: m.status,
    });
    setModelDrawerOpen(true);
  };

  const handleSaveModel = async () => {
    if (!modelForm) return;
    if (!modelForm.modelCode.trim() || !modelForm.upstreamModel.trim()) {
      pushToast({ tone: 'warning', title: '参数校验失败', detail: 'modelCode 与 upstreamModel 不能为空' });
      return;
    }
    if (!modelForm.providerId || Number(modelForm.providerId) <= 0) {
      pushToast({ tone: 'warning', title: '参数校验失败', detail: '请选择所属供应商' });
      return;
    }
    if (
      !Number.isInteger(modelForm.totalConcurrency) || modelForm.totalConcurrency < 1 ||
      !Number.isInteger(modelForm.defaultUserConcurrency) || modelForm.defaultUserConcurrency < 1 ||
      !Number.isInteger(modelForm.maxOutputTokens) || modelForm.maxOutputTokens < 1 ||
      !Number.isInteger(modelForm.maxExecSeconds) || modelForm.maxExecSeconds < 1 ||
      !Number.isInteger(modelForm.priority)
    ) {
      pushToast({ tone: 'warning', title: '参数校验失败', detail: '优先级、并发、Token 与执行超时须为合法整数' });
      return;
    }
    if (!Number.isInteger(modelForm.maxWaitSeconds) || modelForm.maxWaitSeconds < 1 || modelForm.maxWaitSeconds > 600) {
      pushToast({ tone: 'warning', title: '参数校验失败', detail: '最长排队等待秒数须为 1 ~ 600 之间的整数' });
      return;
    }
    if (
      (modelForm.totalRpm !== null && (!Number.isInteger(modelForm.totalRpm) || modelForm.totalRpm < 1)) ||
      (modelForm.totalTpm !== null && (!Number.isInteger(modelForm.totalTpm) || modelForm.totalTpm < 1))
    ) {
      pushToast({ tone: 'warning', title: '参数校验失败', detail: 'RPM / TPM 若设置上限则须为 ≥ 1 的整数或设为不限' });
      return;
    }
    const priceEntries: Array<[string, number]> = [
      ['输入单价', modelForm.inputPricePerMillion],
      ['缓存命中单价', modelForm.cachedInputPricePerMillion],
      ['输出单价', modelForm.outputPricePerMillion],
    ];
    for (const [label, val] of priceEntries) {
      if (!Number.isFinite(val) || val < 0 || val > 1_000_000 || !hasAtMostDecimals(val, 6)) {
        pushToast({
          tone: 'warning',
          title: '参数校验失败',
          detail: `${label}须在 0 ~ 1,000,000 USD/1M 之间（最多 6 位小数）`,
        });
        return;
      }
    }

    setSavingModel(true);
    try {
      await gatewayApi.upsertModel(editingModelId, {
        modelCode: modelForm.modelCode.trim(),
        upstreamModel: modelForm.upstreamModel.trim(),
        providerId: Number(modelForm.providerId),
        priority: modelForm.priority,
        totalConcurrency: modelForm.totalConcurrency,
        totalRpm: modelForm.totalRpm,
        totalTpm: modelForm.totalTpm,
        defaultUserConcurrency: modelForm.defaultUserConcurrency,
        maxOutputTokens: modelForm.maxOutputTokens,
        maxExecSeconds: modelForm.maxExecSeconds,
        maxWaitSeconds: modelForm.maxWaitSeconds,
        inputPricePerMillion: modelForm.inputPricePerMillion,
        cachedInputPricePerMillion: modelForm.cachedInputPricePerMillion,
        outputPricePerMillion: modelForm.outputPricePerMillion,
        status: modelForm.status,
      });
      pushToast({
        tone: 'success',
        title:
          editingModelId === null
            ? `供应商模型「${modelForm.modelCode.trim()}」已创建`
            : `供应商模型「${modelForm.modelCode.trim()}」配置已更新`,
      });
      setModelDrawerOpen(false);
      await loadAll(true);
    } catch (err) {
      if (shouldSilenceError(err)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `保存模型失败 (${info.code})`, detail: info.message });
    } finally {
      setSavingModel(false);
    }
  };

  const formatMmSs = (sec: number) => {
    const m = Math.floor(sec / 60);
    const s = sec % 60;
    return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  };

  return (
    <div className="space-y-4">
      <section className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-[20px] font-semibold tracking-tight text-ink">供应商与模型</h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            消费模式、鉴权方式与上游协议三维解耦；按量管理实时余额与账本，订阅隔离本地消费与厂商权益窗口
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Button
            variant="secondary"
            onClick={() => void loadAll(true)}
            loading={refreshing}
            aria-label="刷新供应商与模型"
          >
            {!refreshing && <RefreshCw className="h-3.5 w-3.5" />}
            刷新
          </Button>
          <Button variant="secondary" onClick={openCreateProvider}>
            + 新建供应商
          </Button>
          <Button variant="primary" onClick={openCreateModel}>
            + 新建模型
          </Button>
        </div>
      </section>

      <section className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        {loading
          ? [0, 1].map((idx) => (
              <Card key={idx} className="h-[300px] animate-pulse bg-subtle/60" />
            ))
          : providers.map((provider) => {
              const mountedModels = models.filter((m) => m.providerId === provider.id);
              const billingMeta = BILLING_LABELS[provider.billingMode] ?? BILLING_LABELS.PAY_AS_YOU_GO;
              const liveBalance = balanceMap[provider.id];
              const subLocalTotal = provider.keys.reduce(
                (acc, item) => acc + (Number.isFinite(item.localSpentUsd) ? item.localSpentUsd : 0),
                0,
              );
              const isOAuth = provider.authType === 'OAUTH';
              const isPayg = provider.billingMode === 'PAY_AS_YOU_GO';

              return (
                <Card key={provider.id} className="flex flex-col justify-between">
                  <CardBody className="space-y-3.5">
                    <div className="flex items-start justify-between gap-3">
                      <div className="min-w-0 space-y-1.5">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <h2 className="text-[15px] font-semibold text-ink">{provider.name}</h2>
                          <Badge mono size="sm">
                            {provider.providerCode}
                          </Badge>
                        </div>
                        <div className="flex flex-wrap items-center gap-1.5">
                          <Badge variant={billingMeta.variant} size="sm">
                            {billingMeta.label} {provider.billingMode}
                          </Badge>
                          <Badge variant="neutral" mono size="sm">
                            {provider.authType}
                          </Badge>
                          <Badge variant="accent" mono size="sm">
                            {provider.upstreamProtocol}
                          </Badge>
                          <Badge size="sm">
                            入口 {entryLabelForProtocol(provider.upstreamProtocol)}
                          </Badge>
                        </div>
                        <p className="sb-tabular-mono truncate text-xs text-ink-secondary" title={provider.baseUrl}>
                          {provider.baseUrl}
                        </p>
                      </div>
                      {provider.status === 'active' ? (
                        <Badge variant="success">
                          <StatusDot tone="success" />
                          启用
                        </Badge>
                      ) : (
                        <Badge variant="neutral">
                          <StatusDot tone="neutral" />
                          已停用
                        </Badge>
                      )}
                    </div>

                    <div className="flex flex-wrap items-center gap-2 text-2xs text-ink-secondary">
                      {provider.supportsCancel ? (
                        <Badge variant="success" size="sm">支持取消</Badge>
                      ) : (
                        <Badge variant="warning" size="sm">不支持取消 · 后台续读</Badge>
                      )}
                      <span className="sb-tabular-mono">
                        倍率 <strong className="text-ink">{Number(provider.priceMultiplier ?? 1).toFixed(2)}x</strong>
                      </span>
                      <span className="sb-tabular-mono text-ink-muted">
                        balanceScope: {provider.balanceScopeCode || provider.providerCode}
                      </span>
                    </div>

                    {/* Pay-as-you-go Balance vs Subscription Notice */}
                    {isPayg ? (
                      <div
                        className={cn(
                          'flex flex-wrap items-center justify-between gap-2 rounded-md border px-3 py-2 text-xs',
                          (liveBalance?.paused ?? provider.balancePaused)
                            ? 'border-danger-border bg-danger-soft/70 text-danger-text'
                            : 'border-border-subtle bg-subtle/60 text-ink-secondary',
                        )}
                      >
                        <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
                          <span className="inline-flex items-center gap-1 font-medium text-ink">
                            <Wallet className="h-3.5 w-3.5" />
                            实时余额
                          </span>
                          <span className="sb-tabular-mono">
                            可用{' '}
                            <strong className={cn((liveBalance?.paused ?? provider.balancePaused) ? 'text-danger-text' : 'text-success-text')}>
                              {liveBalance
                                ? liveBalance.availableUsd === null
                                  ? '不限'
                                  : formatUsd(liveBalance.availableUsd)
                                : provider.balanceUsd === null
                                  ? '不限'
                                  : formatUsd(provider.balanceUsd)}
                            </strong>
                          </span>
                          {liveBalance && (
                            <>
                              <span className="sb-tabular-mono">
                                已结算 {liveBalance.balanceUsd === null ? '不限' : formatUsd(liveBalance.balanceUsd)}
                              </span>
                              <span className="sb-tabular-mono">
                                预留 {formatUsd(liveBalance.reservedUsd)}
                              </span>
                            </>
                          )}
                          {(liveBalance?.overageUsd ?? provider.overageUsd ?? 0) > 0 && (
                            <Badge variant="danger" size="sm">
                              超额 {formatUsd(liveBalance?.overageUsd ?? provider.overageUsd)}
                            </Badge>
                          )}
                          {(liveBalance?.paused ?? provider.balancePaused) && (
                            <Badge variant="danger" size="sm">超额暂停</Badge>
                          )}
                        </div>
                        <Button size="sm" variant="secondary" onClick={() => openBalanceDrawer(provider)}>
                          余额与账本
                        </Button>
                      </div>
                    ) : (
                      <div className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-warning-border bg-warning-soft/50 px-3 py-2 text-xs text-warning-text">
                        <span>
                          订阅模式 · 不扣供应商余额（账号权益独立维护）
                        </span>
                        <span className="sb-tabular-mono font-medium">
                          本地累计折算 {formatUsd(subLocalTotal)}
                        </span>
                      </div>
                    )}

                    {/* Upstream Account Pool */}
                    <div className="space-y-2 rounded-md border border-border-subtle bg-subtle/50 p-3">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span className="text-xs font-medium text-ink-secondary">
                          上游账号池（优先级 + 负载 + 亲和调度）
                        </span>
                        <div className="flex items-center gap-2">
                          <span className="sb-tabular-mono text-2xs text-ink-muted">
                            {provider.keys.filter((k) => k.status === 'active' && k.healthStatus === 'AVAILABLE').length}/
                            {provider.keys.length} 可调度
                          </span>
                          {isOAuth ? (
                            <Button
                              size="sm"
                              variant="primary"
                              onClick={() => openOAuthModal(provider)}
                            >
                              <ShieldCheck className="h-3.5 w-3.5" />
                              + OAuth 授权接入
                            </Button>
                          ) : (
                            <Button
                              size="sm"
                              variant="secondary"
                              onClick={() => openAddKeyModal(provider)}
                            >
                              <KeyRound className="h-3.5 w-3.5" />
                              + 添加 API Key 账号
                            </Button>
                          )}
                        </div>
                      </div>

                      {provider.keys.length === 0 ? (
                        <div className="py-2 text-xs text-ink-muted">
                          {isOAuth
                            ? '暂无 OAuth 账号，点击「+ OAuth 授权接入」完成在线授权'
                            : '暂无 API Key 账号，点击「+ 添加 API Key 账号」配置'}
                        </div>
                      ) : (
                        <div className="space-y-2">
                          {provider.keys.map((k) => {
                            const healthMeta = HEALTH_META[k.healthStatus] ?? {
                              label: k.healthStatus,
                              variant: 'neutral' as const,
                            };
                            const credMeta = CREDENTIAL_META[k.credentialStatus] ?? {
                              label: k.credentialStatus,
                              variant: 'danger' as const,
                            };
                            const needsReauth = k.credentialStatus === 'REAUTH_REQUIRED';
                            return (
                              <div
                                key={k.id}
                                className={cn(
                                  'space-y-1.5 rounded-md border bg-surface px-2.5 py-2',
                                  needsReauth ? 'border-danger-border' : 'border-border-subtle',
                                )}
                              >
                                <div className="flex flex-wrap items-center justify-between gap-2">
                                  <div className="flex min-w-0 flex-wrap items-center gap-1.5">
                                    <Switch
                                      checked={k.status === 'active'}
                                      disabled={togglingKeyId === k.id}
                                      onCheckedChange={() => void handleToggleKey(k)}
                                      ariaLabel={`切换账号 ${k.name || k.accountCode} 启用状态`}
                                    />
                                    <span className="truncate text-xs font-medium text-ink">
                                      {k.name || k.accountCode}
                                    </span>
                                    {k.accountCode && (
                                      <span className="sb-tabular-mono text-2xs text-ink-muted">
                                        {k.accountCode}
                                      </span>
                                    )}
                                    <span className="sb-tabular-mono text-2xs text-ink-secondary">
                                      {k.keyMask}
                                    </span>
                                  </div>
                                  <div className="flex flex-wrap items-center gap-1">
                                    <Badge variant={credMeta.variant} mono size="sm">
                                      {credMeta.label}
                                    </Badge>
                                    <Badge variant={healthMeta.variant} size="sm">
                                      {healthMeta.label}
                                    </Badge>
                                  </div>
                                </div>

                                <div className="flex flex-wrap items-center justify-between gap-2 text-2xs text-ink-muted">
                                  <div className="flex flex-wrap items-center gap-x-3 gap-y-0.5">
                                    {k.externalIdentity && (
                                      <span className="sb-tabular-mono text-ink-secondary">
                                        身份: {k.externalIdentity}
                                      </span>
                                    )}
                                    <span className="sb-tabular-mono">
                                      p={k.priority ?? 100} / w={k.weight ?? 100}
                                      {k.maxConcurrency ? ` / cap=${k.maxConcurrency}` : ''}
                                    </span>
                                    {k.expiresTime && (
                                      <span className="sb-tabular-mono">过期 {k.expiresTime}</span>
                                    )}
                                    {!isPayg && (
                                      <span className="sb-tabular-mono text-warning-text">
                                        本地累计 {formatUsd(k.localSpentUsd ?? 0)}
                                      </span>
                                    )}
                                  </div>

                                  <div className="flex flex-wrap items-center gap-1">
                                    {k.status === 'active' && k.healthStatus !== 'AVAILABLE' && (
                                      <Button
                                        size="sm"
                                        variant="ghost"
                                        disabled={resettingHealthId === k.id}
                                        onClick={() => void handleResetHealth(k)}
                                      >
                                        <RotateCcw className="h-3 w-3" />
                                        重置可用
                                      </Button>
                                    )}
                                    {!isPayg && (
                                      <Button
                                        size="sm"
                                        variant="ghost"
                                        onClick={() => openEntitlementDrawer(provider, k)}
                                      >
                                        权益窗口
                                      </Button>
                                    )}
                                    {k.authType === 'OAUTH' && (
                                      <>
                                        <Button
                                          size="sm"
                                          variant="ghost"
                                          disabled={refreshingAccountCode === k.accountCode}
                                          onClick={() => void handleManualRefreshCredential(k)}
                                        >
                                          <RefreshCw className={cn('h-3 w-3', refreshingAccountCode === k.accountCode && 'animate-spin')} />
                                          刷新凭证
                                        </Button>
                                        <Button
                                          size="sm"
                                          variant={needsReauth ? 'danger' : 'secondary'}
                                          onClick={() => openOAuthModal(provider, k)}
                                        >
                                          重新授权
                                        </Button>
                                      </>
                                    )}
                                    <Button
                                      size="sm"
                                      variant="ghost"
                                      className="text-danger-text hover:bg-danger-soft"
                                      onClick={() => setDeleteKeyTarget(k)}
                                    >
                                      <Trash2 className="h-3 w-3" />
                                      移除
                                    </Button>
                                  </div>
                                </div>
                              </div>
                            );
                          })}
                        </div>
                      )}
                    </div>
                  </CardBody>

                  <div className="flex flex-wrap items-center justify-between gap-3 rounded-b-lg border-t border-border-subtle bg-subtle px-4 py-3">
                    <div className="flex flex-wrap items-center gap-1.5 text-xs text-ink-secondary">
                      <span>挂载模型:</span>
                      {mountedModels.length === 0 ? (
                        <span className="text-ink-muted">—</span>
                      ) : (
                        mountedModels.map((m) => (
                          <Badge key={m.id} variant="accent" size="sm" mono>
                            {m.modelCode}
                          </Badge>
                        ))
                      )}
                    </div>
                    <div className="flex items-center gap-2">
                      <Button size="sm" variant="secondary" onClick={() => openEditProvider(provider)}>
                        编辑
                      </Button>
                      <Button
                        size="sm"
                        variant="danger-soft"
                        onClick={() => setDeleteProviderTarget(provider)}
                      >
                        删除
                      </Button>
                    </div>
                  </div>
                </Card>
              );
            })}
        {!loading && providers.length === 0 && (
          <Card className="lg:col-span-2">
            <CardBody className="py-10 text-center text-sm text-ink-muted">
              尚未配置供应商，点击右上角「+ 新建供应商」开始配置。
            </CardBody>
          </Card>
        )}
      </section>

      <Card className="overflow-hidden">
        <CardHeader>
          <div>
            <div className="flex flex-wrap items-center gap-2.5">
              <CardTitle>供应商模型与总容量表</CardTitle>
              <Badge mono size="sm">
                共 {models.length} 个供应商模型
              </Badge>
            </div>
            <p className="mt-0.5 text-xs text-ink-muted">
              同供应商内 modelCode 唯一；支持精确指定 <code className="sb-tabular-mono">providerCode/modelCode</code> 或仅传{' '}
              <code className="sb-tabular-mono">modelCode</code> 跨供应商按优先级自动调度（无物理删除，停用即可）
            </p>
          </div>
          <Badge variant="accent" mono size="sm">
            GET /admin/api/models
          </Badge>
        </CardHeader>
        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left">
            <thead>
              <tr className="border-b border-border bg-subtle/70 text-2xs font-medium text-ink-secondary">
                <th className="px-4 py-2.5">供应商模型编码 / upstreamModel</th>
                <th className="px-4 py-2.5">供应商 · 协议/入口</th>
                <th className="px-4 py-2.5 text-right">优先级</th>
                <th className="px-4 py-2.5 text-right">总并发</th>
                <th className="px-4 py-2.5 text-right">总 RPM</th>
                <th className="px-4 py-2.5 text-right">总 TPM</th>
                <th className="px-4 py-2.5 text-right">默认单用户并发</th>
                <th className="px-4 py-2.5 text-right">倍率 &amp; 单价 ($/1M)</th>
                <th className="px-4 py-2.5 text-right">执行/等待超时</th>
                <th className="px-4 py-2.5 text-center">状态</th>
                <th className="px-4 py-2.5 text-right">操作</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border-subtle text-sm">
              {models.map((m) => {
                const ownerProvider = providers.find((p) => p.id === m.providerId);
                const providerDisabled = ownerProvider?.status === 'disabled';
                return (
                  <tr key={m.id} className="transition-colors hover:bg-hover/40">
                    <td className="px-4 py-3">
                      <div className="sb-tabular-mono text-xs font-semibold text-ink">
                        {m.supplierModelCode || `${m.supplierCode || ''}/${m.modelCode}`}
                      </div>
                      <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-muted">
                        {m.modelCode} → {m.upstreamModel}
                      </div>
                    </td>
                    <td className="px-4 py-3 text-xs text-ink">
                      <div>{m.providerName}</div>
                      <div className="mt-0.5 flex items-center gap-1">
                        <Badge mono size="sm">{m.upstreamProtocol}</Badge>
                        <Badge size="sm">{entryLabelForProtocol(m.upstreamProtocol)}</Badge>
                      </div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right text-xs font-semibold text-ink">
                      {m.priority ?? 100}
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right text-xs font-semibold text-ink">
                      {m.totalConcurrency.toLocaleString('en-US')}
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right text-xs text-ink">
                      {m.totalRpm === null ? (
                        <Badge size="sm">不限</Badge>
                      ) : (
                        m.totalRpm.toLocaleString('en-US')
                      )}
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right text-xs text-ink">
                      {m.totalTpm === null ? (
                        <Badge size="sm">不限</Badge>
                      ) : (
                        m.totalTpm.toLocaleString('en-US')
                      )}
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right text-xs text-ink">
                      {m.defaultUserConcurrency}
                    </td>
                    <td className="sb-tabular-mono whitespace-nowrap px-4 py-3 text-right text-2xs text-ink">
                      <div title="倍率与未命中缓存输入 / 缓存命中输入 / 输出单价（美元 / 1M Tokens）">
                        <div>
                          入 {formatPricePerMillion(m.inputPricePerMillion)} · 出 {formatPricePerMillion(m.outputPricePerMillion)}
                        </div>
                        <div className="mt-0.5 text-accent">
                          缓 {formatPricePerMillion(m.cachedInputPricePerMillion)} · 倍率 {Number(m.priceMultiplier ?? 1).toFixed(2)}x
                        </div>
                      </div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3 text-right text-xs text-ink-secondary">
                      {m.maxExecSeconds}s / {m.maxWaitSeconds}s
                    </td>
                    <td className="px-4 py-3 text-center">
                      <div className="inline-flex flex-col items-center gap-1">
                        {m.status === 'active' ? (
                          <Badge variant="success" size="sm">启用</Badge>
                        ) : (
                          <Badge variant="neutral" size="sm">停用</Badge>
                        )}
                        {providerDisabled && (
                          <Badge variant="warning" size="sm">供应商已停用</Badge>
                        )}
                      </div>
                    </td>
                    <td className="px-4 py-3 text-right">
                      <button
                        type="button"
                        onClick={() => openEditModel(m)}
                        className="cursor-pointer text-xs font-medium text-accent hover:underline"
                      >
                        编辑
                      </button>
                    </td>
                  </tr>
                );
              })}
              {!loading && models.length === 0 && (
                <tr>
                  <td colSpan={11} className="px-4 py-10 text-center text-sm text-ink-muted">
                    暂无供应商模型，点击右上角「+ 新建模型」创建。
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </Card>

      {/* Provider Create / Edit Modal */}
      <Dialog open={providerModalOpen} onOpenChange={setProviderModalOpen}>
        <ModalContent
          title={editingProviderId === null ? '新建供应商' : '编辑供应商'}
          description="消费模式、鉴权方式与上游协议独立配置；保存后协议×鉴权组合将由服务端强校验"
        >
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void handleSaveProvider();
            }}
            className="space-y-3.5"
          >
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink" htmlFor="provider-name">
                供应商名称
              </label>
              <Input
                id="provider-name"
                value={providerForm.name}
                placeholder="例如 OpenAI API / ChatGPT Pro 订阅"
                onChange={(e) => setProviderForm((f) => ({ ...f, name: e.target.value }))}
              />
            </div>

            <div className="grid grid-cols-2 gap-3">
              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-ink">消费模式 (billingMode)</label>
                <Select
                  ariaLabel="消费模式"
                  value={providerForm.billingMode}
                  onValueChange={(v) =>
                    setProviderForm((f) => ({ ...f, billingMode: v as BillingMode }))
                  }
                  options={[
                    { value: 'PAY_AS_YOU_GO', label: '按量 PAY_AS_YOU_GO' },
                    { value: 'SUBSCRIPTION', label: '订阅 SUBSCRIPTION' },
                  ]}
                  className="w-full"
                />
              </div>
              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-ink">上游协议 (upstreamProtocol)</label>
                <Select
                  ariaLabel="上游协议"
                  value={providerForm.upstreamProtocol}
                  onValueChange={(v) => {
                    const protocol = v as UpstreamProtocol;
                    setProviderForm((f) => ({
                      ...f,
                      upstreamProtocol: protocol,
                      authType: requiredAuthForProtocol(protocol),
                    }));
                  }}
                  options={PROTOCOL_OPTIONS.map((p) => ({
                    value: p.value,
                    label: `${p.label} (${p.entry})`,
                  }))}
                  className="w-full"
                />
              </div>
            </div>

            <div className="flex items-center justify-between gap-2 rounded-md border border-border-subtle bg-subtle/60 px-3 py-2 text-xs">
              <span className="text-ink-secondary">鉴权方式 (authType，随协议自动联动锁定)</span>
              <Badge variant="accent" mono size="sm">
                {providerForm.authType}
              </Badge>
            </div>
            <p className="text-2xs text-ink-muted">
              硬约束：<code className="sb-tabular-mono">CODEX_RESPONSES</code> 仅支持 <code className="sb-tabular-mono">OAUTH</code>；其余三种协议仅支持 <code className="sb-tabular-mono">API_KEY</code>。
            </p>

            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink" htmlFor="provider-base-url">
                Base URL
              </label>
              <Input
                id="provider-base-url"
                mono
                value={providerForm.baseUrl}
                placeholder="https://api.example.com"
                onChange={(e) => setProviderForm((f) => ({ ...f, baseUrl: e.target.value }))}
              />
            </div>

            <div className="grid grid-cols-2 gap-3">
              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-ink" htmlFor="provider-multiplier">
                  价格倍率 (priceMultiplier)
                </label>
                <Input
                  id="provider-multiplier"
                  mono
                  value={providerForm.priceMultiplier}
                  placeholder="1.00"
                  onChange={(e) => setProviderForm((f) => ({ ...f, priceMultiplier: e.target.value }))}
                />
              </div>
              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-ink" htmlFor="provider-scope">
                  余额主体编码（可选）
                </label>
                <Input
                  id="provider-scope"
                  mono
                  value={providerForm.balanceScopeCode}
                  placeholder="留空默认=providerCode"
                  onChange={(e) => setProviderForm((f) => ({ ...f, balanceScopeCode: e.target.value }))}
                />
              </div>
            </div>

            {editingProviderId === null && providerForm.billingMode === 'PAY_AS_YOU_GO' && (
              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-ink" htmlFor="provider-init-balance">
                  初始余额 USD（留空表示不限）
                </label>
                <Input
                  id="provider-init-balance"
                  mono
                  value={providerForm.balanceUsd}
                  placeholder="例如 200.00"
                  onChange={(e) => setProviderForm((f) => ({ ...f, balanceUsd: e.target.value }))}
                />
              </div>
            )}

            <div className="flex items-center justify-between gap-3 rounded-md border border-border-subtle bg-subtle/60 px-3 py-2.5">
              <div>
                <div className="text-xs font-medium text-ink">支持上游取消（supportsCancel）</div>
                <div className="mt-0.5 text-2xs text-ink-muted">
                  开启后客户端取消会立即终止上游请求；关闭则后台续读直至完成
                </div>
              </div>
              <Switch
                checked={providerForm.supportsCancel}
                onCheckedChange={(v) => setProviderForm((f) => ({ ...f, supportsCancel: v }))}
                ariaLabel="支持上游取消"
              />
            </div>

            {editingProviderId !== null && (
              <div className="flex items-center justify-between gap-3 rounded-md border border-border-subtle bg-subtle/60 px-3 py-2.5">
                <div className="text-xs font-medium text-ink">供应商状态</div>
                <Select
                  size="sm"
                  ariaLabel="供应商状态"
                  value={providerForm.status}
                  onValueChange={(v) =>
                    setProviderForm((f) => ({ ...f, status: v as ResourceStatus }))
                  }
                  options={[
                    { value: 'active', label: '启用' },
                    { value: 'disabled', label: '停用' },
                  ]}
                  className="min-w-[110px]"
                />
              </div>
            )}

            <div className="flex justify-end gap-2 pt-2">
              <Button variant="secondary" onClick={() => setProviderModalOpen(false)}>
                取消
              </Button>
              <Button type="submit" variant="primary" loading={savingProvider}>
                保存
              </Button>
            </div>
          </form>
        </ModalContent>
      </Dialog>

      {/* Add API Key Account Modal */}
      <Dialog
        open={keyModalProvider !== null}
        onOpenChange={(open) => {
          if (!open) {
            setKeyModalProvider(null);
            setKeyForm(EMPTY_KEY_FORM);
          }
        }}
      >
        <ModalContent
          title="添加 API Key 账号"
          description={
            keyModalProvider
              ? `目标供应商：${keyModalProvider.name}（密钥加密落库，列表仅展示 ****xxxx 掩码）`
              : undefined
          }
        >
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void handleAddProviderKey();
            }}
            className="space-y-3.5"
          >
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink" htmlFor="upstream-api-key-name">
                账号名称（可选）
              </label>
              <Input
                id="upstream-api-key-name"
                value={keyForm.name}
                placeholder="例如 openai-prod-acct-1"
                onChange={(e) => setKeyForm((f) => ({ ...f, name: e.target.value }))}
              />
            </div>
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink" htmlFor="upstream-api-key">
                上游 API Key 明文
              </label>
              <Input
                id="upstream-api-key"
                mono
                type="password"
                autoComplete="off"
                value={keyForm.apiKey}
                placeholder="sk-..."
                onChange={(e) => setKeyForm((f) => ({ ...f, apiKey: e.target.value }))}
              />
            </div>
            <div className="grid grid-cols-3 gap-2.5">
              <div className="space-y-1">
                <label className="block text-2xs font-medium text-ink-secondary" htmlFor="acct-priority">
                  优先级
                </label>
                <Input
                  id="acct-priority"
                  mono
                  value={keyForm.priority}
                  onChange={(e) => setKeyForm((f) => ({ ...f, priority: e.target.value }))}
                />
              </div>
              <div className="space-y-1">
                <label className="block text-2xs font-medium text-ink-secondary" htmlFor="acct-weight">
                  权重
                </label>
                <Input
                  id="acct-weight"
                  mono
                  value={keyForm.weight}
                  onChange={(e) => setKeyForm((f) => ({ ...f, weight: e.target.value }))}
                />
              </div>
              <div className="space-y-1">
                <label className="block text-2xs font-medium text-ink-secondary" htmlFor="acct-max-conc">
                  并发上限
                </label>
                <Input
                  id="acct-max-conc"
                  mono
                  placeholder="不限"
                  value={keyForm.maxConcurrency}
                  onChange={(e) => setKeyForm((f) => ({ ...f, maxConcurrency: e.target.value }))}
                />
              </div>
            </div>
            <div className="grid grid-cols-2 gap-2.5">
              <div className="space-y-1">
                <label className="block text-2xs font-medium text-ink-secondary" htmlFor="acct-scope">
                  余额主体编码（可选）
                </label>
                <Input
                  id="acct-scope"
                  mono
                  value={keyForm.balanceScopeCode}
                  onChange={(e) => setKeyForm((f) => ({ ...f, balanceScopeCode: e.target.value }))}
                />
              </div>
              <div className="space-y-1">
                <label className="block text-2xs font-medium text-ink-secondary" htmlFor="acct-expires">
                  凭证过期时间（可选）
                </label>
                <Input
                  id="acct-expires"
                  mono
                  placeholder="yyyy-MM-dd HH:mm:ss"
                  value={keyForm.credentialExpiresTime}
                  onChange={(e) => setKeyForm((f) => ({ ...f, credentialExpiresTime: e.target.value }))}
                />
              </div>
            </div>
            <div className="flex justify-end gap-2 pt-2">
              <Button variant="secondary" onClick={() => setKeyModalProvider(null)}>
                取消
              </Button>
              <Button type="submit" variant="primary" loading={savingKey}>
                确认添加
              </Button>
            </div>
          </form>
        </ModalContent>
      </Dialog>

      {/* OAuth Online Authorize / Re-authorize Modal */}
      <Dialog
        open={oauthTarget !== null}
        onOpenChange={(open) => {
          if (!open) {
            setOauthTarget(null);
            setOauthAuth(null);
            setOauthCallbackInput('');
            setOauthErrorHint(null);
          }
        }}
      >
        {oauthTarget && (
          <ModalContent
            title={oauthTarget.account ? `OAuth 重新授权 · ${oauthTarget.account.accountCode}` : 'OAuth 在线授权接入'}
            description={`供应商：${oauthTarget.provider.name}（${oauthTarget.provider.providerCode} · ${oauthTarget.provider.upstreamProtocol}）`}
          >
            <div className="space-y-4 text-xs">
              {oauthTarget.account && (
                <div className="flex items-start gap-2 rounded-md border border-warning-border bg-warning-soft px-3 py-2 text-warning-text">
                  <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
                  <span>
                    重新授权不会改变账号绑定与历史用量；若登录其他厂商账号将被拒绝（错误码 <code className="sb-tabular-mono">#400009</code>）。如需更换账号请新建授权。
                  </span>
                </div>
              )}

              <div className="space-y-2 rounded-md border border-border-subtle bg-subtle/50 p-3">
                <div className="flex items-center justify-between gap-2">
                  <span className="font-medium text-ink">步骤 1 · 生成授权链接</span>
                  {oauthAuth && (
                    <Badge variant={oauthRemainingSec > 0 ? 'queued' : 'danger'} mono size="sm">
                      {oauthRemainingSec > 0 ? `有效期 ${formatMmSs(oauthRemainingSec)} · 一次性` : 'state 已过期'}
                    </Badge>
                  )}
                </div>
                <div className="flex flex-wrap items-center gap-2">
                  <Button
                    size="sm"
                    variant="secondary"
                    loading={oauthLoadingAuth}
                    onClick={() => void handleGenerateOAuthUrl()}
                  >
                    {oauthAuth ? '重新获取授权链接' : '生成授权链接'}
                  </Button>
                  {oauthAuth && (
                    <Button
                      size="sm"
                      variant="primary"
                      onClick={() => window.open(oauthAuth.authUrl, '_blank', 'noopener,noreferrer')}
                    >
                      <ExternalLink className="h-3.5 w-3.5" />
                      打开授权页
                    </Button>
                  )}
                </div>
                {oauthAuth && (
                  <div className="space-y-1">
                    <div className="sb-tabular-mono break-all rounded border border-border-subtle bg-surface p-2 text-2xs text-ink-secondary">
                      {oauthAuth.authUrl}
                    </div>
                    <div className="sb-tabular-mono text-2xs text-ink-muted">
                      state: {oauthAuth.state}
                    </div>
                  </div>
                )}
              </div>

              <div className="space-y-2 rounded-md border border-border-subtle bg-subtle/50 p-3">
                <label className="block font-medium text-ink" htmlFor="oauth-callback-input">
                  步骤 2 · 粘贴完整回调 URL 或授权码
                </label>
                <textarea
                  id="oauth-callback-input"
                  rows={3}
                  value={oauthCallbackInput}
                  onChange={(e) => setOauthCallbackInput(e.target.value)}
                  placeholder="粘贴浏览器地址栏完整回调 URL（http://localhost:1455/auth/callback?code=...&state=...）或授权码"
                  className="sb-tabular-mono w-full rounded-md border border-border bg-surface p-2 text-xs text-ink placeholder:text-ink-muted focus:border-accent focus:outline-none"
                />
                <p className="text-2xs text-ink-muted">
                  后端自动从 URL 中提取 code 与 state；兑换请求无论成败都会消耗本次 state。
                </p>
              </div>

              {oauthErrorHint && (
                <div className="rounded-md border border-danger-border bg-danger-soft px-3 py-2 text-xs text-danger-text">
                  {oauthErrorHint}
                </div>
              )}

              <div className="flex justify-end gap-2 pt-1">
                <Button variant="secondary" onClick={() => setOauthTarget(null)}>
                  取消
                </Button>
                <Button
                  variant="primary"
                  loading={oauthExchanging}
                  disabled={!oauthCallbackInput.trim()}
                  onClick={() => void handleExchangeOAuth()}
                >
                  提交授权兑换
                </Button>
              </div>
            </div>
          </ModalContent>
        )}
      </Dialog>

      {/* Pay-as-you-go Balance & Ledger Drawer */}
      <Dialog
        open={balanceDrawerProvider !== null}
        onOpenChange={(open) => {
          if (!open) setBalanceDrawerProvider(null);
        }}
      >
        {balanceDrawerProvider && (
          <DrawerContent
            title={`余额与账本 · ${balanceDrawerProvider.name}`}
            description={`${balanceDrawerProvider.providerCode} · balanceScope: ${balanceDrawerProvider.balanceScopeCode || balanceDrawerProvider.providerCode}`}
          >
            <div className="space-y-4 text-xs">
              <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
                <div className="rounded-md border border-border-subtle bg-subtle/50 p-2.5">
                  <div className="text-2xs text-ink-muted">可用余额</div>
                  <div className="sb-tabular-mono mt-1 text-sm font-semibold text-success-text">
                    {balanceSnapshot
                      ? balanceSnapshot.availableUsd === null
                        ? '不限'
                        : formatUsd(balanceSnapshot.availableUsd)
                      : '—'}
                  </div>
                </div>
                <div className="rounded-md border border-border-subtle bg-subtle/50 p-2.5">
                  <div className="text-2xs text-ink-muted">已结算余额</div>
                  <div className="sb-tabular-mono mt-1 text-sm font-semibold text-ink">
                    {balanceSnapshot
                      ? balanceSnapshot.balanceUsd === null
                        ? '不限'
                        : formatUsd(balanceSnapshot.balanceUsd)
                      : '—'}
                  </div>
                </div>
                <div className="rounded-md border border-border-subtle bg-subtle/50 p-2.5">
                  <div className="text-2xs text-ink-muted">未释放预留</div>
                  <div className="sb-tabular-mono mt-1 text-sm font-semibold text-queued-text">
                    {balanceSnapshot ? formatUsd(balanceSnapshot.reservedUsd) : '—'}
                  </div>
                </div>
                <div className="rounded-md border border-border-subtle bg-subtle/50 p-2.5">
                  <div className="text-2xs text-ink-muted">超额金额</div>
                  <div className={cn('sb-tabular-mono mt-1 text-sm font-semibold', (balanceSnapshot?.overageUsd ?? 0) > 0 ? 'text-danger-text' : 'text-ink')}>
                    {balanceSnapshot ? formatUsd(balanceSnapshot.overageUsd) : '—'}
                  </div>
                </div>
              </div>

              {balanceSnapshot?.paused && (
                <div className="rounded-md border border-danger-border bg-danger-soft px-3 py-2 text-danger-text">
                  该余额主体处于超额暂停状态，充值大于 0 后将自动恢复新请求预留。
                </div>
              )}

              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  void handleAdjustBalance();
                }}
                className="space-y-3 rounded-md border border-border-subtle bg-subtle/40 p-3"
              >
                <div className="flex items-center gap-2">
                  <Button
                    type="button"
                    size="sm"
                    variant={adjustAction === 'topup' ? 'primary' : 'secondary'}
                    onClick={() => setAdjustAction('topup')}
                  >
                    充值 topup
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant={adjustAction === 'set' ? 'primary' : 'secondary'}
                    onClick={() => setAdjustAction('set')}
                  >
                    重设 set
                  </Button>
                </div>
                <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                  <Input
                    mono
                    placeholder={adjustAction === 'topup' ? '充值金额 USD (>0)' : '重设金额 USD（留空不限）'}
                    value={adjustAmount}
                    onChange={(e) => setAdjustAmount(e.target.value)}
                  />
                  <Input
                    placeholder="备注（可选）"
                    value={adjustRemark}
                    onChange={(e) => setAdjustRemark(e.target.value)}
                  />
                </div>
                <div className="flex justify-end">
                  <Button type="submit" size="sm" variant="primary" loading={adjustingBalance}>
                    提交变更
                  </Button>
                </div>
              </form>

              <div className="space-y-2">
                <div className="flex items-center justify-between">
                  <span className="font-medium text-ink">最近账本流水（50 条）</span>
                  <Button
                    size="sm"
                    variant="ghost"
                    loading={balanceLoading}
                    onClick={() => void loadBalanceDrawerData(balanceDrawerProvider)}
                  >
                    刷新
                  </Button>
                </div>
                <div className="overflow-x-auto rounded-md border border-border-subtle">
                  <table className="w-full border-collapse text-left text-2xs">
                    <thead>
                      <tr className="border-b border-border-subtle bg-subtle/70 text-ink-secondary">
                        <th className="px-2.5 py-2">时间</th>
                        <th className="px-2.5 py-2">类型</th>
                        <th className="px-2.5 py-2 text-right">变动</th>
                        <th className="px-2.5 py-2 text-right">变更后</th>
                        <th className="px-2.5 py-2">备注</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-border-subtle">
                      {balanceLedger.map((row) => {
                        const meta = LEDGER_META[row.ledgerType] ?? {
                          label: row.ledgerType,
                          variant: 'neutral' as const,
                        };
                        return (
                          <tr key={row.id}>
                            <td className="sb-tabular-mono whitespace-nowrap px-2.5 py-2 text-ink-muted">
                              {row.createTime}
                            </td>
                            <td className="px-2.5 py-2">
                              <Badge variant={meta.variant} mono size="sm">
                                {meta.label}
                              </Badge>
                            </td>
                            <td
                              className={cn(
                                'sb-tabular-mono whitespace-nowrap px-2.5 py-2 text-right font-medium',
                                row.deltaUsd > 0 ? 'text-success-text' : row.deltaUsd < 0 ? 'text-danger-text' : 'text-ink-muted',
                              )}
                            >
                              {row.deltaUsd > 0 ? '+' : ''}
                              {row.deltaUsd.toFixed(4)}
                            </td>
                            <td className="sb-tabular-mono whitespace-nowrap px-2.5 py-2 text-right text-ink">
                              {row.balanceAfterUsd === null ? '不限' : formatUsd(row.balanceAfterUsd)}
                            </td>
                            <td className="max-w-[140px] truncate px-2.5 py-2 text-ink-secondary" title={row.remark || row.requestId || ''}>
                              {row.remark || row.requestId || '—'}
                            </td>
                          </tr>
                        );
                      })}
                      {!balanceLoading && balanceLedger.length === 0 && (
                        <tr>
                          <td colSpan={5} className="px-3 py-6 text-center text-ink-muted">
                            暂无账本记录
                          </td>
                        </tr>
                      )}
                    </tbody>
                  </table>
                </div>
              </div>
            </div>
          </DrawerContent>
        )}
      </Dialog>

      {/* Subscription Account Entitlements Drawer */}
      <Dialog
        open={entitlementTarget !== null}
        onOpenChange={(open) => {
          if (!open) setEntitlementTarget(null);
        }}
      >
        {entitlementTarget && (
          <DrawerContent
            title={`订阅权益窗口 · ${entitlementTarget.account.name || entitlementTarget.account.accountCode}`}
            description={`${entitlementTarget.provider.name} · ${entitlementTarget.account.accountCode}`}
          >
            <div className="space-y-4 text-xs">
              <div className="rounded-md border border-warning-border bg-warning-soft/60 px-3 py-2 text-warning-text">
                厂商真实权益窗口与网关本地折算累计消费（
                <strong className="sb-tabular-mono">{formatUsd(entitlementTarget.account.localSpentUsd ?? 0)}</strong>
                ）独立核算，互不抵扣。
              </div>

              <div className="space-y-2">
                <div className="flex items-center justify-between">
                  <span className="font-medium text-ink">当前权益窗口</span>
                  <Button
                    size="sm"
                    variant="ghost"
                    loading={entitlementLoading}
                    onClick={() => void loadEntitlements(entitlementTarget.account.id)}
                  >
                    刷新
                  </Button>
                </div>
                {entitlements.length === 0 && !entitlementLoading ? (
                  <div className="rounded-md border border-border-subtle bg-subtle/40 px-3 py-5 text-center text-ink-muted">
                    暂无权益窗口数据，可等待上游观测头写入或手动录入。
                  </div>
                ) : (
                  entitlements.map((item) => {
                    const pct = Math.max(0, Math.min(100, Number(item.usedPercent ?? 0)));
                    const isExhausted = item.status.toUpperCase() === 'EXHAUSTED' || pct >= 100;
                    return (
                      <div key={item.id} className="space-y-2 rounded-md border border-border-subtle bg-surface p-3">
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <span className="sb-tabular-mono font-semibold text-ink">
                            {item.resourceCode} / {item.windowCode}
                          </span>
                          <div className="flex items-center gap-1.5">
                            <Badge mono size="sm">{item.sourceType}</Badge>
                            <Badge variant={isExhausted ? 'danger' : 'success'} mono size="sm">
                              {item.status}
                            </Badge>
                          </div>
                        </div>
                        <div className="h-2 overflow-hidden rounded-full bg-subtle">
                          <div
                            className={cn(
                              'h-full rounded-full transition-all',
                              isExhausted ? 'bg-danger' : pct >= 70 ? 'bg-warning' : 'bg-success',
                            )}
                            style={{ width: `${pct}%` }}
                          />
                        </div>
                        <div className="flex flex-wrap items-center justify-between gap-2 text-2xs text-ink-muted">
                          <span className="sb-tabular-mono">
                            已用 {pct.toFixed(1)}% ({item.usedValue} / {item.limitValue} {item.unit})
                          </span>
                          <span className="sb-tabular-mono">
                            重置: {item.resetTime || '—'}
                          </span>
                        </div>
                      </div>
                    );
                  })
                )}
              </div>

              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  void handleSaveEntitlement();
                }}
                className="space-y-3 rounded-md border border-border-subtle bg-subtle/40 p-3"
              >
                <div className="font-medium text-ink">手动录入 / 修正权益窗口</div>
                <div className="grid grid-cols-2 gap-2.5">
                  <div className="space-y-1">
                    <label className="text-2xs text-ink-secondary">resourceCode</label>
                    <Input
                      mono
                      value={entitlementForm.resourceCode}
                      onChange={(e) => setEntitlementForm((f) => ({ ...f, resourceCode: e.target.value }))}
                    />
                  </div>
                  <div className="space-y-1">
                    <label className="text-2xs text-ink-secondary">windowCode</label>
                    <Input
                      mono
                      value={entitlementForm.windowCode}
                      placeholder="5h / 1w"
                      onChange={(e) => setEntitlementForm((f) => ({ ...f, windowCode: e.target.value }))}
                    />
                  </div>
                </div>
                <div className="grid grid-cols-3 gap-2.5">
                  <div className="space-y-1">
                    <label className="text-2xs text-ink-secondary">usedPercent</label>
                    <Input
                      mono
                      value={entitlementForm.usedPercent}
                      placeholder="0~100"
                      onChange={(e) => setEntitlementForm((f) => ({ ...f, usedPercent: e.target.value }))}
                    />
                  </div>
                  <div className="space-y-1">
                    <label className="text-2xs text-ink-secondary">usedValue</label>
                    <Input
                      mono
                      value={entitlementForm.usedValue}
                      onChange={(e) => setEntitlementForm((f) => ({ ...f, usedValue: e.target.value }))}
                    />
                  </div>
                  <div className="space-y-1">
                    <label className="text-2xs text-ink-secondary">limitValue</label>
                    <Input
                      mono
                      value={entitlementForm.limitValue}
                      onChange={(e) => setEntitlementForm((f) => ({ ...f, limitValue: e.target.value }))}
                    />
                  </div>
                </div>
                <div className="grid grid-cols-2 gap-2.5">
                  <div className="space-y-1">
                    <label className="text-2xs text-ink-secondary">resetTime (可选)</label>
                    <Input
                      mono
                      placeholder="yyyy-MM-dd HH:mm:ss"
                      value={entitlementForm.resetTime}
                      onChange={(e) => setEntitlementForm((f) => ({ ...f, resetTime: e.target.value }))}
                    />
                  </div>
                  <div className="space-y-1">
                    <label className="text-2xs text-ink-secondary">status</label>
                    <Select
                      ariaLabel="权益状态"
                      value={entitlementForm.status}
                      onValueChange={(v) =>
                        setEntitlementForm((f) => ({ ...f, status: v as 'ACTIVE' | 'EXHAUSTED' }))
                      }
                      options={[
                        { value: 'ACTIVE', label: 'ACTIVE' },
                        { value: 'EXHAUSTED', label: 'EXHAUSTED (标记耗尽)' },
                      ]}
                      className="w-full"
                    />
                  </div>
                </div>
                <div className="flex justify-end">
                  <Button type="submit" size="sm" variant="primary" loading={savingEntitlement}>
                    保存权益窗口
                  </Button>
                </div>
              </form>
            </div>
          </DrawerContent>
        )}
      </Dialog>

      <ConfirmDialog
        open={deleteProviderTarget !== null}
        onOpenChange={(open) => {
          if (!open) setDeleteProviderTarget(null);
        }}
        title="删除供应商"
        description={
          deleteProviderTarget
            ? `确认删除供应商「${deleteProviderTarget.name}」？若仍有启用模型引用，服务端将返回 400005 拒绝删除。`
            : ''
        }
        confirmLabel="确认删除"
        loading={deletingProvider}
        onConfirm={handleDeleteProvider}
      />

      <ConfirmDialog
        open={deleteKeyTarget !== null}
        onOpenChange={(open) => {
          if (!open) setDeleteKeyTarget(null);
        }}
        title="移除上游账号"
        description={
          deleteKeyTarget
            ? `确认从资源池中移除账号 ${deleteKeyTarget.name || deleteKeyTarget.accountCode}（${deleteKeyTarget.keyMask}）？移除后不再参与上游请求。`
            : ''
        }
        confirmLabel="确认移除"
        loading={deletingKey}
        onConfirm={handleDeleteProviderKey}
      />

      {/* Model Capacity Drawer */}
      <Dialog
        open={modelDrawerOpen}
        onOpenChange={(open) => {
          setModelDrawerOpen(open);
          if (!open) setModelForm(null);
        }}
      >
        {modelForm && (
          <DrawerContent
            title={editingModelId === null ? '新建供应商模型' : '编辑供应商模型配置'}
            description={
              editingModelId === null
                ? '同供应商内 modelCode 唯一；配置来源优先级、容量上限与 USD/1M 三档单价'
                : `${modelForm.modelCode} · 配置优先级、并发、RPM/TPM、超时与 USD/1M 单价`
            }
            footer={
              <>
                <Button variant="secondary" onClick={() => setModelDrawerOpen(false)}>
                  取消
                </Button>
                <Button variant="primary" loading={savingModel} onClick={() => void handleSaveModel()}>
                  保存模型配置
                </Button>
              </>
            }
          >
            <form
              onSubmit={(e) => {
                e.preventDefault();
                void handleSaveModel();
              }}
              className="space-y-4 text-xs"
            >
              <div className="space-y-1.5">
                <label className="block font-medium text-ink" htmlFor="model-code">
                  模型编码 <span className="sb-tabular-mono text-ink-muted">(modelCode，同供应商内唯一)</span>
                </label>
                <Input
                  id="model-code"
                  mono
                  value={modelForm.modelCode}
                  placeholder="例如 gpt-5.2"
                  onChange={(e) => setModelForm((f) => (f ? { ...f, modelCode: e.target.value } : f))}
                />
              </div>

              <div className="space-y-1.5">
                <label className="block font-medium text-ink" htmlFor="upstream-model">
                  上游模型名 <span className="sb-tabular-mono text-ink-muted">(upstreamModel)</span>
                </label>
                <Input
                  id="upstream-model"
                  mono
                  value={modelForm.upstreamModel}
                  placeholder="例如 gpt-5.2"
                  onChange={(e) =>
                    setModelForm((f) => (f ? { ...f, upstreamModel: e.target.value } : f))
                  }
                />
              </div>

              <div className="grid grid-cols-2 gap-3">
                <div className="space-y-1.5">
                  <label className="block font-medium text-ink">所属供应商</label>
                  <Select
                    ariaLabel="所属供应商"
                    value={modelForm.providerId}
                    onValueChange={(v) => setModelForm((f) => (f ? { ...f, providerId: v } : f))}
                    className="w-full"
                    placeholder="请选择供应商"
                    options={providers.map((p) => ({
                      value: String(p.id),
                      label: `${p.name} (${p.providerCode})`,
                    }))}
                  />
                </div>
                <div className="space-y-1.5">
                  <label className="block font-medium text-ink" htmlFor="model-priority">
                    来源优先级 <span className="sb-tabular-mono text-ink-muted">(priority)</span>
                  </label>
                  <InputGroup
                    id="model-priority"
                    value={modelForm.priority}
                    onChange={(v) =>
                      setModelForm((f) => (f ? { ...f, priority: v ?? 100 } : f))
                    }
                  />
                </div>
              </div>

              <div className="grid grid-cols-2 gap-3.5">
                <div className="space-y-1.5">
                  <label className="block font-medium text-ink" htmlFor="total-concurrency">
                    总并发上限 <span className="sb-tabular-mono text-ink-muted">(totalConcurrency)</span>
                  </label>
                  <InputGroup
                    id="total-concurrency"
                    min={1}
                    unit="并发"
                    value={modelForm.totalConcurrency}
                    onChange={(v) =>
                      setModelForm((f) => (f ? { ...f, totalConcurrency: v ?? 0 } : f))
                    }
                  />
                </div>
                <div className="space-y-1.5">
                  <label className="block font-medium text-ink" htmlFor="default-user-concurrency">
                    默认单用户并发
                  </label>
                  <InputGroup
                    id="default-user-concurrency"
                    min={1}
                    unit="并发"
                    value={modelForm.defaultUserConcurrency}
                    onChange={(v) =>
                      setModelForm((f) => (f ? { ...f, defaultUserConcurrency: v ?? 0 } : f))
                    }
                  />
                </div>
              </div>

              <div className="space-y-1.5">
                <label className="block font-medium text-ink" htmlFor="total-rpm">
                  总 RPM 上限 <span className="sb-tabular-mono text-ink-muted">(totalRpm)</span>
                </label>
                <InputGroup
                  id="total-rpm"
                  min={1}
                  allowUnlimited
                  unit="req/min"
                  value={modelForm.totalRpm}
                  onChange={(v) => setModelForm((f) => (f ? { ...f, totalRpm: v } : f))}
                />
              </div>

              <div className="space-y-1.5">
                <label className="block font-medium text-ink" htmlFor="total-tpm">
                  总 TPM 上限 <span className="sb-tabular-mono text-ink-muted">(totalTpm)</span>
                </label>
                <InputGroup
                  id="total-tpm"
                  min={1}
                  allowUnlimited
                  unit="tokens/min"
                  value={modelForm.totalTpm}
                  onChange={(v) => setModelForm((f) => (f ? { ...f, totalTpm: v } : f))}
                />
              </div>

              <div className="grid grid-cols-2 gap-3.5">
                <div className="space-y-1.5">
                  <label className="block font-medium text-ink" htmlFor="max-output-tokens">
                    最大输出 Token
                  </label>
                  <InputGroup
                    id="max-output-tokens"
                    min={1}
                    value={modelForm.maxOutputTokens}
                    onChange={(v) =>
                      setModelForm((f) => (f ? { ...f, maxOutputTokens: v ?? 0 } : f))
                    }
                  />
                </div>
                <div className="space-y-1.5">
                  <label className="block font-medium text-ink" htmlFor="max-exec-seconds">
                    最长执行秒数
                  </label>
                  <InputGroup
                    id="max-exec-seconds"
                    min={1}
                    unit="s"
                    value={modelForm.maxExecSeconds}
                    onChange={(v) =>
                      setModelForm((f) => (f ? { ...f, maxExecSeconds: v ?? 0 } : f))
                    }
                  />
                </div>
              </div>

              <div className="space-y-1.5">
                <label className="block font-medium text-ink" htmlFor="max-wait-seconds">
                  最长排队等待秒数 <span className="sb-tabular-mono text-ink-muted">(maxWaitSeconds)</span>
                </label>
                <InputGroup
                  id="max-wait-seconds"
                  min={1}
                  max={600}
                  unit="s"
                  invalid={modelForm.maxWaitSeconds < 1 || modelForm.maxWaitSeconds > 600}
                  value={modelForm.maxWaitSeconds}
                  onChange={(v) =>
                    setModelForm((f) => (f ? { ...f, maxWaitSeconds: v ?? 0 } : f))
                  }
                />
              </div>

              <div className="space-y-2.5 rounded-md border border-border-subtle bg-subtle/40 p-3">
                <div className="flex items-center justify-between">
                  <span className="font-medium text-ink">模型单价（USD / 1M Tokens）</span>
                  <span className="sb-tabular-mono text-2xs text-ink-muted">DECIMAL(24,6) · 基准 $1.00</span>
                </div>
                <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                  <div className="space-y-1">
                    <label className="block text-2xs font-medium text-ink-secondary" htmlFor="input-price-per-m">
                      输入单价
                    </label>
                    <InputGroup
                      id="input-price-per-m"
                      min={0}
                      max={1000000}
                      step="any"
                      unit="$"
                      invalid={!Number.isFinite(modelForm.inputPricePerMillion) || modelForm.inputPricePerMillion < 0}
                      value={modelForm.inputPricePerMillion}
                      onChange={(v) =>
                        setModelForm((f) => (f ? { ...f, inputPricePerMillion: v ?? 0 } : f))
                      }
                    />
                  </div>
                  <div className="space-y-1">
                    <label className="block text-2xs font-medium text-ink-secondary" htmlFor="cached-input-price-per-m">
                      缓存命中输入
                    </label>
                    <InputGroup
                      id="cached-input-price-per-m"
                      min={0}
                      max={1000000}
                      step="any"
                      unit="$"
                      invalid={!Number.isFinite(modelForm.cachedInputPricePerMillion) || modelForm.cachedInputPricePerMillion < 0}
                      value={modelForm.cachedInputPricePerMillion}
                      onChange={(v) =>
                        setModelForm((f) => (f ? { ...f, cachedInputPricePerMillion: v ?? 0 } : f))
                      }
                    />
                  </div>
                  <div className="space-y-1">
                    <label className="block text-2xs font-medium text-ink-secondary" htmlFor="output-price-per-m">
                      输出单价
                    </label>
                    <InputGroup
                      id="output-price-per-m"
                      min={0}
                      max={1000000}
                      step="any"
                      unit="$"
                      invalid={!Number.isFinite(modelForm.outputPricePerMillion) || modelForm.outputPricePerMillion < 0}
                      value={modelForm.outputPricePerMillion}
                      onChange={(v) =>
                        setModelForm((f) => (f ? { ...f, outputPricePerMillion: v ?? 0 } : f))
                      }
                    />
                  </div>
                </div>
              </div>

              <div className="flex items-center justify-between gap-3 rounded-md border border-border-subtle bg-subtle/60 px-3 py-2.5">
                <div>
                  <div className="font-medium text-ink">模型状态（status）</div>
                  <div className="mt-0.5 text-2xs text-ink-muted">
                    当前：{modelForm.status === 'active' ? '启用（对外可调用）' : '停用（无物理删除，停用即拒绝新请求）'}
                  </div>
                </div>
                <Switch
                  checked={modelForm.status === 'active'}
                  onCheckedChange={(checked) =>
                    setModelForm((f) => (f ? { ...f, status: checked ? 'active' : 'disabled' } : f))
                  }
                  ariaLabel="模型启用状态"
                />
              </div>
            </form>
          </DrawerContent>
        )}
      </Dialog>
    </div>
  );
}
