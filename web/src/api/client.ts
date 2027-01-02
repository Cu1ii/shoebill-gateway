import type {
  AccountQuotaDashboardResponse,
  AccountQuotaWindow,
  AccountStatusUpdateInput,
  ApiErrorResponse,
  ApiKeyItem,
  AttemptSettlementItem,
  ConsumptionAnalyticsQuery,
  ConsumptionAnalyticsResponse,
  CreateKeyResponse,
  DashboardLiveResponse,
  EntitlementUpsertInput,
  EntitlementWindowItem,
  GatewaySettings,
  GroupModelAllocation,
  ManualRefreshResponse,
  ModelConfig,
  ModelUpsertInput,
  OAuthAuthorizeResponse,
  OAuthExchangeResponse,
  Provider,
  ProviderCreateInput,
  ProviderKey,
  ProviderKeyCreateInput,
  ProviderUpdateInput,
  QuotaPeriod,
  ReconcileSettlementInput,
  ResourceStatus,
  SupplierBalanceAdjustInput,
  SupplierBalanceLedgerItem,
  SupplierBalanceView,
  UpsertGroupModelItem,
  UsageRecordsPage,
  UsageRecordsQuery,
  UserGroup,
  UserItem,
} from '@/api/types';
import { MockApiError, mockStore } from '@/mock/store';

export const USE_MOCK = import.meta.env.VITE_USE_MOCK === 'true';
export const ADMIN_TOKEN_STORAGE_KEY = 'sb-admin-token';

export class GatewayClientError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

type AuthRequiredListener = () => void;
type ServiceUnavailableListener = (message: string) => void;

const authListeners = new Set<AuthRequiredListener>();
const unavailableListeners = new Set<ServiceUnavailableListener>();

export function onAuthRequired(fn: AuthRequiredListener): () => void {
  authListeners.add(fn);
  return () => authListeners.delete(fn);
}

export function onServiceUnavailable(fn: ServiceUnavailableListener): () => void {
  unavailableListeners.add(fn);
  return () => unavailableListeners.delete(fn);
}

export function getStoredAdminToken(): string {
  try {
    return localStorage.getItem(ADMIN_TOKEN_STORAGE_KEY) ?? '';
  } catch {
    return '';
  }
}

export function setStoredAdminToken(token: string): void {
  try {
    if (token.trim()) {
      localStorage.setItem(ADMIN_TOKEN_STORAGE_KEY, token.trim());
    } else {
      localStorage.removeItem(ADMIN_TOKEN_STORAGE_KEY);
    }
  } catch {
    // ignore storage errors
  }
}

async function runMock<T>(fn: () => T): Promise<T> {
  await new Promise((r) => setTimeout(r, 40));
  try {
    return fn();
  } catch (err) {
    if (err instanceof MockApiError) {
      if (err.status === 401 || err.payload.error.code === '100002') {
        authListeners.forEach((cb) => cb());
      }
      // 仅对依赖不可用（500001）触发全局 Fail-Closed 告警，避免误伤无可用上游（500003）
      if (err.payload.error.code === '500001') {
        unavailableListeners.forEach((cb) => cb('服务暂时不可用，请稍后重试'));
      }
      throw new GatewayClientError(err.status, err.payload.error.code, err.payload.error.message);
    }
    throw err;
  }
}

async function requestJson<T>(url: string, init?: RequestInit): Promise<T> {
  const token = getStoredAdminToken();
  const headers = new Headers(init?.headers ?? {});
  headers.set('Accept', 'application/json');
  if (init?.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  if (token) {
    headers.set('X-Admin-Token', token);
  }

  const resp = await fetch(url, { ...init, headers });
  if (!resp.ok) {
    let code = String(resp.status);
    let hasBackendCode = false;
    let message = '请求失败';
    try {
      const data = (await resp.json()) as Partial<ApiErrorResponse>;
      if (data.error) {
        if (data.error.code !== undefined) {
          code = String(data.error.code);
          hasBackendCode = true;
        }
        message = data.error.message ?? message;
      }
    } catch {
      // ignore non-json error body
    }
    if (resp.status === 401 || code === '100002') {
      authListeners.forEach((cb) => cb());
    }
    // 仅在依赖故障（500001）或无业务码的裸 503 时触发全局不可用提示，保留 500003 原始语义
    if (code === '500001' || (resp.status === 503 && !hasBackendCode)) {
      message = '服务暂时不可用，请稍后重试';
      unavailableListeners.forEach((cb) => cb(message));
    }
    throw new GatewayClientError(resp.status, code, message);
  }
  if (resp.status === 204) {
    return undefined as T;
  }
  return (await resp.json()) as T;
}

export const gatewayApi = {
  getDashboardLive(params?: {
    modelId?: number;
    groupId?: number;
    window?: '5m' | '1h' | '6h' | '24h';
  }): Promise<DashboardLiveResponse> {
    if (USE_MOCK) {
      return runMock(() => mockStore.getDashboardLive(params?.modelId, params?.groupId, params?.window));
    }
    const qs = new URLSearchParams();
    if (params?.modelId) qs.set('modelId', String(params.modelId));
    if (params?.groupId) qs.set('groupId', String(params.groupId));
    if (params?.window) qs.set('window', params.window);
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return requestJson<DashboardLiveResponse>(`/admin/api/dashboard/live${suffix}`);
  },

  getAccountQuotaDashboard(params?: {
    providerId?: number;
    providerKeyId?: number;
    modelId?: number;
    window?: AccountQuotaWindow;
  }): Promise<AccountQuotaDashboardResponse> {
    if (USE_MOCK) {
      return runMock(() =>
        mockStore.getAccountQuotaDashboard(
          params?.providerId,
          params?.providerKeyId,
          params?.modelId,
          params?.window,
        ),
      );
    }
    const qs = new URLSearchParams();
    if (params?.providerId) qs.set('providerId', String(params.providerId));
    if (params?.providerKeyId) qs.set('providerKeyId', String(params.providerKeyId));
    if (params?.modelId) qs.set('modelId', String(params.modelId));
    if (params?.window) qs.set('window', params.window);
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return requestJson<AccountQuotaDashboardResponse>(`/admin/api/dashboard/account-quota${suffix}`);
  },

  getRecords(query: UsageRecordsQuery): Promise<UsageRecordsPage> {
    if (USE_MOCK) {
      return runMock(() => mockStore.getRecords(query));
    }
    const qs = new URLSearchParams();
    Object.entries(query).forEach(([k, v]) => {
      if (v !== undefined && v !== '') qs.set(k, String(v));
    });
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return requestJson<UsageRecordsPage>(`/admin/api/records${suffix}`);
  },

  getRecordAttempts(requestId: string): Promise<AttemptSettlementItem[]> {
    if (USE_MOCK) {
      return runMock(() => mockStore.getRecordAttempts(requestId));
    }
    return requestJson<AttemptSettlementItem[]>(
      `/admin/api/records/${encodeURIComponent(requestId)}/attempts`,
    );
  },

  getConsumptionAnalytics(query: ConsumptionAnalyticsQuery): Promise<ConsumptionAnalyticsResponse> {
    if (USE_MOCK) {
      return runMock(() => mockStore.getConsumptionAnalytics(query));
    }
    const qs = new URLSearchParams();
    Object.entries(query).forEach(([k, v]) => {
      if (v !== undefined && v !== '') qs.set(k, String(v));
    });
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return requestJson<ConsumptionAnalyticsResponse>(`/admin/api/consumption/analytics${suffix}`);
  },

  getPendingReconcile(limit = 50): Promise<AttemptSettlementItem[]> {
    if (USE_MOCK) {
      return runMock(() => mockStore.getPendingReconcile(limit));
    }
    return requestJson<AttemptSettlementItem[]>(`/admin/api/consumption/pending-reconcile?limit=${limit}`);
  },

  reconcileSettlement(
    settlementKey: string,
    input?: ReconcileSettlementInput,
  ): Promise<AttemptSettlementItem> {
    if (USE_MOCK) {
      return runMock(() => mockStore.reconcileSettlement(settlementKey, input));
    }
    return requestJson<AttemptSettlementItem>(
      `/admin/api/consumption/reconcile/${encodeURIComponent(settlementKey)}`,
      {
        method: 'POST',
        body: JSON.stringify(input ?? {}),
      },
    );
  },

  getGroups(): Promise<UserGroup[]> {
    if (USE_MOCK) return runMock(() => mockStore.getGroups());
    return requestJson<UserGroup[]>('/admin/api/groups');
  },

  createGroup(input: { name: string; defaultUserQueueLimit: number }): Promise<UserGroup> {
    if (USE_MOCK) return runMock(() => mockStore.createGroup(input));
    return requestJson<UserGroup>('/admin/api/groups', { method: 'POST', body: JSON.stringify(input) });
  },

  updateGroup(id: number, input: { name: string; defaultUserQueueLimit: number }): Promise<UserGroup> {
    if (USE_MOCK) return runMock(() => mockStore.updateGroup(id, input));
    return requestJson<UserGroup>(`/admin/api/groups/${id}`, { method: 'PUT', body: JSON.stringify(input) });
  },

  deleteGroup(id: number): Promise<void> {
    if (USE_MOCK) return runMock(() => mockStore.deleteGroup(id));
    return requestJson<void>(`/admin/api/groups/${id}`, { method: 'DELETE' });
  },

  getGroupModels(modelId?: number): Promise<GroupModelAllocation[]> {
    if (USE_MOCK) return runMock(() => mockStore.getGroupModels(modelId));
    const qs = modelId ? `?modelId=${modelId}` : '';
    return requestJson<GroupModelAllocation[]>(`/admin/api/group-models${qs}`);
  },

  saveModelAllocations(modelId: number, items: UpsertGroupModelItem[]): Promise<GroupModelAllocation[]> {
    if (USE_MOCK) return runMock(() => mockStore.saveModelAllocations(modelId, items));
    return requestJson<GroupModelAllocation[]>('/admin/api/group-models', {
      method: 'PUT',
      body: JSON.stringify({ modelId, items }),
    });
  },

  getProviders(): Promise<Provider[]> {
    if (USE_MOCK) return runMock(() => mockStore.getProviders());
    return requestJson<Provider[]>('/admin/api/providers');
  },

  createProvider(input: ProviderCreateInput): Promise<Provider> {
    if (USE_MOCK) return runMock(() => mockStore.createProvider(input));
    return requestJson<Provider>('/admin/api/providers', { method: 'POST', body: JSON.stringify(input) });
  },

  updateProvider(id: number, input: ProviderUpdateInput): Promise<Provider> {
    if (USE_MOCK) return runMock(() => mockStore.updateProvider(id, input));
    return requestJson<Provider>(`/admin/api/providers/${id}`, { method: 'PUT', body: JSON.stringify(input) });
  },

  deleteProvider(id: number): Promise<void> {
    if (USE_MOCK) return runMock(() => mockStore.deleteProvider(id));
    return requestJson<void>(`/admin/api/providers/${id}`, { method: 'DELETE' });
  },

  addProviderKey(providerId: number, input: ProviderKeyCreateInput): Promise<ProviderKey> {
    if (USE_MOCK) return runMock(() => mockStore.addProviderKey(providerId, input));
    return requestJson<ProviderKey>(`/admin/api/providers/${providerId}/keys`, {
      method: 'POST',
      body: JSON.stringify(input),
    });
  },

  updateAccountStatus(accountId: number, input: AccountStatusUpdateInput): Promise<ProviderKey> {
    if (USE_MOCK) return runMock(() => mockStore.updateAccountStatus(accountId, input));
    return requestJson<ProviderKey>(`/admin/api/accounts/${accountId}/status`, {
      method: 'PUT',
      body: JSON.stringify(input),
    });
  },

  toggleProviderKeyStatus(keyId: number, status: ResourceStatus): Promise<ProviderKey> {
    return this.updateAccountStatus(keyId, { status });
  },

  deleteProviderKey(keyId: number): Promise<void> {
    if (USE_MOCK) return runMock(() => mockStore.deleteProviderKey(keyId));
    return requestJson<void>(`/admin/api/provider-keys/${keyId}`, { method: 'DELETE' });
  },

  authorizeOAuth(supplierCode: string, accountCode?: string): Promise<OAuthAuthorizeResponse> {
    if (USE_MOCK) return runMock(() => mockStore.authorizeOAuth(supplierCode, accountCode));
    return requestJson<OAuthAuthorizeResponse>(
      `/admin/api/suppliers/${encodeURIComponent(supplierCode)}/oauth/authorize`,
      {
        method: 'POST',
        body: JSON.stringify(accountCode && accountCode.trim() ? { accountCode: accountCode.trim() } : {}),
      },
    );
  },

  exchangeOAuth(
    supplierCode: string,
    input: { state?: string; code: string },
  ): Promise<OAuthExchangeResponse> {
    if (USE_MOCK) return runMock(() => mockStore.exchangeOAuth(supplierCode, input));
    return requestJson<OAuthExchangeResponse>(
      `/admin/api/suppliers/${encodeURIComponent(supplierCode)}/oauth/exchange`,
      {
        method: 'POST',
        body: JSON.stringify(input),
      },
    );
  },

  refreshAccountCredential(accountCode: string): Promise<ManualRefreshResponse> {
    if (USE_MOCK) return runMock(() => mockStore.refreshAccountCredential(accountCode));
    return requestJson<ManualRefreshResponse>(
      `/admin/api/accounts/${encodeURIComponent(accountCode)}/credential/refresh`,
      { method: 'POST' },
    );
  },

  getSupplierBalance(providerId: number): Promise<SupplierBalanceView> {
    if (USE_MOCK) return runMock(() => mockStore.getSupplierBalance(providerId));
    return requestJson<SupplierBalanceView>(`/admin/api/suppliers/${providerId}/balance`);
  },

  adjustSupplierBalance(
    providerId: number,
    input: SupplierBalanceAdjustInput,
  ): Promise<SupplierBalanceView> {
    if (USE_MOCK) return runMock(() => mockStore.adjustSupplierBalance(providerId, input));
    return requestJson<SupplierBalanceView>(`/admin/api/suppliers/${providerId}/balance`, {
      method: 'POST',
      body: JSON.stringify(input),
    });
  },

  getSupplierLedger(providerId: number, limit = 50): Promise<SupplierBalanceLedgerItem[]> {
    if (USE_MOCK) return runMock(() => mockStore.getSupplierLedger(providerId, limit));
    return requestJson<SupplierBalanceLedgerItem[]>(
      `/admin/api/suppliers/${providerId}/ledger?limit=${limit}`,
    );
  },

  getAccountEntitlements(accountId: number): Promise<EntitlementWindowItem[]> {
    if (USE_MOCK) return runMock(() => mockStore.getAccountEntitlements(accountId));
    return requestJson<EntitlementWindowItem[]>(`/admin/api/accounts/${accountId}/entitlements`);
  },

  upsertAccountEntitlement(
    accountId: number,
    input: EntitlementUpsertInput,
  ): Promise<EntitlementWindowItem[]> {
    if (USE_MOCK) return runMock(() => mockStore.upsertAccountEntitlement(accountId, input));
    return requestJson<EntitlementWindowItem[]>(`/admin/api/accounts/${accountId}/entitlements`, {
      method: 'PUT',
      body: JSON.stringify(input),
    });
  },

  getModels(): Promise<ModelConfig[]> {
    if (USE_MOCK) return runMock(() => mockStore.getModels());
    return requestJson<ModelConfig[]>('/admin/api/models');
  },

  upsertModel(id: number | null, input: ModelUpsertInput): Promise<ModelConfig> {
    if (USE_MOCK) return runMock(() => mockStore.upsertModel(id, input));
    if (id === null) {
      return requestJson<ModelConfig>('/admin/api/models', { method: 'POST', body: JSON.stringify(input) });
    }
    return requestJson<ModelConfig>(`/admin/api/models/${id}`, { method: 'PUT', body: JSON.stringify(input) });
  },

  getUsers(): Promise<UserItem[]> {
    if (USE_MOCK) return runMock(() => mockStore.getUsers());
    return requestJson<UserItem[]>('/admin/api/users');
  },

  createUser(input: {
    username: string;
    groupId: number;
    quotaPeriod: QuotaPeriod;
    quotaLimit: number | null;
  }): Promise<UserItem> {
    if (USE_MOCK) return runMock(() => mockStore.createUser(input));
    return requestJson<UserItem>('/admin/api/users', { method: 'POST', body: JSON.stringify(input) });
  },

  updateUser(
    id: number,
    input: {
      groupId: number;
      status: ResourceStatus;
      quotaPeriod: QuotaPeriod;
      quotaLimit: number | null;
      resetWindow?: boolean;
    },
  ): Promise<UserItem> {
    if (USE_MOCK) return runMock(() => mockStore.updateUser(id, input));
    return requestJson<UserItem>(`/admin/api/users/${id}`, { method: 'PUT', body: JSON.stringify(input) });
  },

  createApiKey(userId: number, name: string): Promise<CreateKeyResponse> {
    if (USE_MOCK) return runMock(() => mockStore.createApiKey(userId, name));
    return requestJson<CreateKeyResponse>('/admin/api/keys', {
      method: 'POST',
      body: JSON.stringify({ userId, name }),
    });
  },

  updateApiKeyStatus(keyId: number, status: 'active' | 'disabled'): Promise<ApiKeyItem> {
    if (USE_MOCK) return runMock(() => mockStore.updateApiKeyStatus(keyId, status));
    return requestJson<ApiKeyItem>(`/admin/api/keys/${keyId}`, {
      method: 'PUT',
      body: JSON.stringify({ status }),
    });
  },

  deleteApiKey(keyId: number): Promise<void> {
    if (USE_MOCK) return runMock(() => mockStore.deleteApiKey(keyId));
    return requestJson<void>(`/admin/api/keys/${keyId}`, { method: 'DELETE' });
  },

  getSettings(): Promise<GatewaySettings> {
    if (USE_MOCK) return runMock(() => mockStore.getSettings());
    return requestJson<GatewaySettings>('/admin/api/settings');
  },

  updateSettings(patch: Partial<GatewaySettings>): Promise<GatewaySettings> {
    if (USE_MOCK) return runMock(() => mockStore.updateSettings(patch));
    return requestJson<GatewaySettings>('/admin/api/settings', {
      method: 'PUT',
      body: JSON.stringify(patch),
    });
  },
};
