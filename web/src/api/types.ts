export interface ApiErrorBody {
  code: string;
  message: string;
  remaining_quota_usd?: number;
  reset_time?: string;
}

export interface ApiErrorResponse {
  error: ApiErrorBody;
}

export type ResourceStatus = 'active' | 'disabled';
export type ApiKeyStatus = 'active' | 'disabled' | 'deleted';
export type QuotaPeriod = '5h' | '1w' | '1m';

// SUB-001 & SUB-002 supplier / account / settlement enums
export type BillingMode = 'PAY_AS_YOU_GO' | 'SUBSCRIPTION';
export type AuthType = 'API_KEY' | 'OAUTH';
export type UpstreamProtocol =
  | 'OPENAI_CHAT'
  | 'OPENAI_RESPONSES'
  | 'CODEX_RESPONSES'
  | 'SYSTEM_ONE';
export type ClientProtocol = 'CHAT' | 'SYSTEM_ONE';
export type CredentialStatus = 'VALID' | 'REFRESHING_FAILED' | 'REAUTH_REQUIRED';
export type AccountHealthStatus =
  | 'AVAILABLE'
  | 'COOLDOWN'
  | 'UNHEALTHY'
  | 'INSUFFICIENT_BALANCE'
  | 'QUOTA_EXHAUSTED'
  | 'TOKEN_EXPIRED'
  | 'DISABLED'
  | 'PROBING';
export type BalanceLedgerType = 'API_SETTLE' | 'SUBSCRIPTION_USAGE' | 'TOPUP' | 'RESET';
export type AttemptSettlementStatus =
  | 'PENDING_SETTLE'
  | 'PENDING_RECONCILE'
  | 'SETTLED'
  | 'OVERAGE'
  | 'RELEASED';

export type Disposition =
  | 'direct_allow'
  | 'queued_allow'
  | 'rejected'
  | 'exec_timeout'
  | 'caller_cancelled';

export type RejectReason =
  | 'service_rate_limit'
  | 'invalid_api_key'
  | 'model_not_found'
  | 'model_forbidden'
  | 'insufficient_quota'
  | 'invalid_request'
  | 'single_request_over_tpm'
  | 'queue_full'
  | 'queue_timeout'
  | 'upstream_429'
  | 'upstream_error'
  | 'exec_timeout'
  | 'dependency_unavailable'
  | null;

export type TriggerCondition =
  | 'user_concurrency_limit'
  | 'group_concurrency_full'
  | 'group_rpm_full'
  | 'group_tpm_full'
  | 'starvation_reserved'
  | 'instance_public_queued'
  | null;

export interface DashboardGroupSlice {
  groupId: number;
  groupName: string;
  activeConc: number;
  configuredConc: number;
  availableConc: number;
  queuedCount: number;
}

export interface DashboardModelLive {
  modelId: number;
  modelCode: string;
  configuredConc: number;
  availableConc: number;
  activeConc: number;
  backoffFactor: string;
  backoffRecoverHint: string;
  queuedCount: number;
  groups: DashboardGroupSlice[];
}

export interface DashboardUserLiveRow {
  userId: number;
  username: string;
  groupId: number;
  groupName: string;
  modelId: number;
  modelCode: string;
  activeConcurrency: number;
  userConcurrencyLimit: number;
  queuedCount: number;
  userQueueLimit: number;
  triggerState:
    | 'direct'
    | 'user_concurrency_limit'
    | 'group_concurrency_full'
    | 'starvation_reserved'
    | 'instance_public_queued';
  starvationReserved: boolean;
}

export interface DashboardTrendPoint {
  label: string;
  directAllow: number;
  queuedAllow: number;
  upstream429: number;
  gateway429: number;
  quota403: number;
}

export interface DashboardKpiSummary {
  totalRequests: number;
  requestsPerSecond: string;
  deltaPercent: string;
  prdSuccessRate: string;
  rateLimitedTotal: number;
  queuedAllowedCount: number;
  queueTimeoutCount: number;
  serviceQpsRejectCount: number;
  overTpmCount: number;
  upstream429Count: number;
  insufficientQuotaCount: number;
  execP99Seconds: string;
  execAvgSeconds: string;
  execP95Seconds: string;
  execTimeoutCount: number;
  totalPromptTokens: number;
  totalCachedPromptTokens: number;
  cacheHitRate: string;
  totalCostUsd: number;
}

export interface DashboardLiveResponse {
  updatedTime: string;
  onlineInstances: number;
  dependencyDegraded: boolean;
  grafanaEmbedUrl: string;
  kpis: DashboardKpiSummary;
  trend: DashboardTrendPoint[];
  models: DashboardModelLive[];
  users: DashboardUserLiveRow[];
}

export interface UsageRecord {
  id: number;
  requestId: string;
  createTime: string;
  finishTime: string;
  userId: number | null;
  username: string;
  apiKeyId: number | null;
  keyPrefix: string;
  groupId: number | null;
  groupName: string;
  modelId: number | null;
  modelCode: string;
  requestedModel: string;
  providerName: string;
  reasoningEffort: string | null;
  disposition: Disposition;
  rejectReason: RejectReason;
  triggerCondition: TriggerCondition;
  httpStatus: number;
  errorCode: string | null;
  queueWaitMs: number;
  execDurationMs: number;
  promptTokens: number;
  cachedPromptTokens: number;
  completionTokens: number;
  costUsd: number;
  settlementStatus: string;
  attemptCount: number;
  upstreamStopped: boolean | null;
  supportsCancel: boolean | null;
}

export interface UsageRecordsQuery {
  page?: number;
  pageSize?: number;
  startTime?: string;
  endTime?: string;
  userId?: number;
  apiKeyId?: number;
  groupId?: number;
  modelId?: number;
  disposition?: Disposition | '';
  rejectReason?: Exclude<RejectReason, null> | '';
  triggerCondition?: Exclude<TriggerCondition, null> | '';
  reasoningEffort?: string;
  search?: string;
}

export interface UsageRecordsPage {
  items: UsageRecord[];
  total: number;
  page: number;
  pageSize: number;
}

export interface AttemptSettlementItem {
  id: number;
  eventId: string;
  requestId: string;
  attemptId: string;
  settlementKey: string;
  supplierId: number | null;
  supplierCode: string;
  modelId: number | null;
  modelCode: string;
  accountId: number | null;
  accountCode: string;
  supplierType: string;
  inputPricePerMillion: number;
  cachedInputPricePerMillion: number;
  outputPricePerMillion: number;
  priceMultiplier: number;
  inputTokens: number;
  cachedInputTokens: number;
  outputTokens: number;
  zeroOutputWaived: boolean;
  apiCostUsd: number;
  userCostUsd: number;
  overageUsd: number;
  feeKnown: boolean;
  settlementStatus: AttemptSettlementStatus | string;
  reconcileNote: string;
  createTime: string;
}

export interface ConsumptionPeriodSummary {
  requestCount: number;
  totalInputTokens: number;
  cachedInputTokens: number;
  totalOutputTokens: number;
  apiCostUsd: number;
  userCostUsd: number;
}

export interface ConsumptionAnalyticsQuery {
  startTime?: string;
  endTime?: string;
  userId?: number;
  apiKeyId?: number;
  groupId?: number;
  providerId?: number;
  modelId?: number;
  disposition?: Disposition | '';
}

export interface ConsumptionAnalyticsResponse {
  startTime: string;
  endTime: string;
  previousStartTime: string;
  previousEndTime: string;
  current: ConsumptionPeriodSummary;
  previous: ConsumptionPeriodSummary;
  requestDeltaPercent: string;
  costDeltaPercent: string;
}

export interface ReconcileSettlementInput {
  inputTokens?: number;
  cachedInputTokens?: number;
  outputTokens?: number;
  note?: string;
}

export interface UserGroup {
  id: number;
  groupCode?: string;
  name: string;
  isDefault: boolean;
  defaultUserQueueLimit: number;
  memberCount: number;
  createTime: string;
  updateTime: string;
}

export interface GroupModelAllocation {
  id: number;
  groupId: number;
  groupName: string;
  modelId: number;
  modelCode: string;
  capacityPercent: number;
  userConcurrencyLimit: number;
  userQueueLimit: number;
}

export interface UpsertGroupModelItem {
  groupId: number;
  capacityPercent: number;
  userConcurrencyLimit: number;
  userQueueLimit: number;
}

export interface ProviderKey {
  id: number;
  providerId: number;
  accountCode: string;
  name?: string;
  authType: AuthType;
  externalIdentity: string | null;
  keyMask: string;
  balanceScopeCode: string;
  priority: number;
  weight: number;
  maxConcurrency: number | null;
  healthStatus: AccountHealthStatus;
  credentialStatus: CredentialStatus;
  expiresTime: string | null;
  localSpentUsd: number;
  status: ResourceStatus;
  createTime: string;
}

export interface Provider {
  id: number;
  providerCode: string;
  name: string;
  billingMode: BillingMode;
  authType: AuthType;
  upstreamProtocol: UpstreamProtocol;
  supplierType?: string;
  protocol?: string;
  baseUrl: string;
  supportsCancel: boolean;
  priceMultiplier: number;
  balanceScopeCode: string;
  balanceUsd: number | null;
  overageUsd: number;
  balancePaused: boolean;
  status: ResourceStatus;
  keys: ProviderKey[];
  createTime: string;
}

export interface ProviderCreateInput {
  name: string;
  baseUrl: string;
  supportsCancel: boolean;
  billingMode?: BillingMode;
  authType?: AuthType;
  upstreamProtocol?: UpstreamProtocol;
  priceMultiplier?: number;
  balanceScopeCode?: string;
  balanceUsd?: number | null;
}

export interface ProviderUpdateInput {
  name: string;
  baseUrl: string;
  supportsCancel: boolean;
  status: ResourceStatus;
  billingMode?: BillingMode;
  authType?: AuthType;
  upstreamProtocol?: UpstreamProtocol;
  priceMultiplier?: number;
  balanceScopeCode?: string;
}

export interface ProviderKeyCreateInput {
  apiKey: string;
  name?: string;
  authType?: AuthType;
  credentialExpiresTime?: string;
  balanceScopeCode?: string;
  priority?: number;
  weight?: number;
  maxConcurrency?: number | null;
}

export interface AccountStatusUpdateInput {
  status?: ResourceStatus;
  healthStatus?: AccountHealthStatus;
}

export interface OAuthAuthorizeResponse {
  state: string;
  authUrl: string;
  expiresInSeconds: number;
}

export interface OAuthExchangeResponse {
  accountCode: string;
  externalIdentity: string;
  credentialCode: string;
  credentialVersion: number;
  credentialStatus: CredentialStatus | string;
  expiresTime: string | null;
  reauthorized: boolean;
}

export interface ManualRefreshResponse {
  taskId: string;
  credentialCode: string;
  expectedVersion: number;
  submitted: boolean;
}

export interface SupplierBalanceView {
  providerId: number;
  providerCode: string;
  billingMode: BillingMode;
  supplierType: string;
  balanceScopeCode: string;
  balanceUsd: number | null;
  reservedUsd: number;
  availableUsd: number | null;
  overageUsd: number;
  paused: boolean;
  seq: number;
}

export interface SupplierBalanceAdjustInput {
  action: 'topup' | 'set';
  amountUsd?: number | null;
  remark?: string;
}

export interface SupplierBalanceLedgerItem {
  id: number;
  settlementKey: string;
  requestId: string | null;
  attemptId: string | null;
  providerId: number;
  accountId: number | null;
  balanceScopeCode: string;
  ledgerType: BalanceLedgerType | string;
  deltaUsd: number;
  apiCostUsd: number;
  userCostUsd: number;
  balanceAfterUsd: number | null;
  overageUsd: number;
  ledgerSeq: number;
  remark: string;
  createTime: string;
}

export interface EntitlementWindowItem {
  id: number;
  balanceScopeCode: string;
  accountId: number;
  resourceCode: string;
  windowCode: string;
  unit: string;
  usedValue: number;
  limitValue: number;
  usedPercent: number;
  resetTime: string | null;
  observedTime: string;
  sourceType: string;
  status: string;
}

export interface EntitlementUpsertInput {
  resourceCode: string;
  windowCode: string;
  unit?: string;
  usedValue?: number;
  limitValue?: number;
  usedPercent?: number;
  resetTime?: string | null;
  status?: string;
}

export interface ModelConfig {
  id: number;
  supplierModelCode: string;
  modelCode: string;
  upstreamModel: string;
  providerId: number;
  supplierCode: string;
  providerName: string;
  billingMode: BillingMode;
  supplierType?: string;
  upstreamProtocol: UpstreamProtocol;
  supportsCancel: boolean;
  priority: number;
  totalConcurrency: number;
  totalRpm: number | null;
  totalTpm: number | null;
  defaultUserConcurrency: number;
  maxOutputTokens: number;
  maxExecSeconds: number;
  maxWaitSeconds: number;
  inputPricePerMillion: number;
  cachedInputPricePerMillion: number;
  outputPricePerMillion: number;
  priceMultiplier: number;
  backoffFactor: string;
  status: ResourceStatus;
}

export interface ModelUpsertInput {
  modelCode: string;
  upstreamModel: string;
  providerId: number;
  totalConcurrency: number;
  totalRpm: number | null;
  totalTpm: number | null;
  defaultUserConcurrency: number;
  maxOutputTokens: number;
  maxExecSeconds: number;
  maxWaitSeconds: number;
  inputPricePerMillion: number;
  cachedInputPricePerMillion: number;
  outputPricePerMillion: number;
  priority?: number;
  status: ResourceStatus;
}

export interface ApiKeyItem {
  id: number;
  apiKeyCode?: string;
  userId: number;
  name: string;
  keyPrefix: string;
  status: ApiKeyStatus;
  createTime: string;
  lastUsedTime: string | null;
}

export interface CreateKeyResponse {
  key: ApiKeyItem;
  plainKey: string;
}

export interface UserItem {
  id: number;
  userCode?: string;
  username: string;
  groupId: number;
  groupName: string;
  status: ResourceStatus;
  quotaPeriod: QuotaPeriod;
  quotaLimit: number | null;
  quotaUsed: number;
  quotaWindowStartTime: string;
  nextResetTime: string;
  keys: ApiKeyItem[];
}

export interface GatewaySettings {
  service_qps_limit: number;
  grafana_embed_url: string;
  grafana_quota_embed_url: string;
  default_max_exec_seconds: number;
  default_max_wait_seconds: number;
  default_user_queue_limit: number;
  non_cancellable_hard_cap_seconds: number;
  starvation_protect_seconds: number;
  max_attempts: number;
  affinity_ttl_seconds: number;
  account_429_cooldown_seconds: number;
  account_unhealthy_threshold: number;
  account_probe_interval_seconds: number;
  instanceId: string;
  adminTokenConfigured: boolean;
}

export type AccountQuotaWindow = '5h' | '1w' | '1m';

export interface AccountQuotaWindowSummary {
  costUsd: number;
  inputTokens: number;
  uncachedInputTokens: number;
  cachedInputTokens: number;
  outputTokens: number;
  totalTokens: number;
  cacheHitRate: string;
  requestCount: number;
}

export interface ProviderModelQuotaRow {
  providerId: number;
  providerName: string;
  modelId: number;
  modelCode: string;
  upstreamModel: string;
  inputPricePerMillion: number;
  cachedInputPricePerMillion: number;
  outputPricePerMillion: number;
  w5h: AccountQuotaWindowSummary;
  w1w: AccountQuotaWindowSummary;
  w1m: AccountQuotaWindowSummary;
}

export interface ProviderKeyModelQuotaRow {
  providerId: number;
  providerName: string;
  providerKeyId: number | null;
  providerKeyName: string;
  providerKeyMask: string;
  modelId: number;
  modelCode: string;
  w5h: AccountQuotaWindowSummary;
  w1w: AccountQuotaWindowSummary;
  w1m: AccountQuotaWindowSummary;
}

export interface AccountQuotaTrendPoint {
  label: string;
  costUsd: number;
  uncachedInputTokens: number;
  cachedInputTokens: number;
  outputTokens: number;
  requestCount: number;
}

export interface AccountQuotaDashboardResponse {
  updatedTime: string;
  grafanaQuotaEmbedUrl: string;
  activeWindow: AccountQuotaWindow;
  summary5h: AccountQuotaWindowSummary;
  summary1w: AccountQuotaWindowSummary;
  summary1m: AccountQuotaWindowSummary;
  providerModels: ProviderModelQuotaRow[];
  providerKeyModels: ProviderKeyModelQuotaRow[];
  trend: AccountQuotaTrendPoint[];
}
