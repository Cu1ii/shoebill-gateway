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
  triggerState: 'direct' | 'user_concurrency_limit' | 'group_concurrency_full' | 'starvation_reserved' | 'instance_public_queued';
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

export interface UserGroup {
  id: number;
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
  name?: string;
  keyMask: string;
  status: ResourceStatus;
  createTime: string;
}

export interface Provider {
  id: number;
  name: string;
  baseUrl: string;
  supportsCancel: boolean;
  status: ResourceStatus;
  keys: ProviderKey[];
  createTime: string;
}

export interface ModelConfig {
  id: number;
  modelCode: string;
  upstreamModel: string;
  providerId: number;
  providerName: string;
  supportsCancel: boolean;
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
  backoffFactor: string;
  status: ResourceStatus;
}

export interface ApiKeyItem {
  id: number;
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
