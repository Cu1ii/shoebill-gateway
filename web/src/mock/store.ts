import type {
  AccountQuotaDashboardResponse,
  AccountQuotaTrendPoint,
  AccountQuotaWindow,
  AccountQuotaWindowSummary,
  ApiErrorResponse,
  ApiKeyItem,
  CreateKeyResponse,
  DashboardGroupSlice,
  DashboardLiveResponse,
  DashboardModelLive,
  DashboardUserLiveRow,
  GatewaySettings,
  GroupModelAllocation,
  ModelConfig,
  Provider,
  ProviderKey,
  ProviderKeyModelQuotaRow,
  ProviderModelQuotaRow,
  QuotaPeriod,
  ResourceStatus,
  UpsertGroupModelItem,
  UsageRecordsPage,
  UsageRecordsQuery,
  UserGroup,
  UserItem,
} from '@/api/types';
import { createInitialMockState, type MockDbState } from '@/mock/seed';

export class MockApiError extends Error {
  readonly status: number;
  readonly payload: ApiErrorResponse;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.status = status;
    this.payload = { error: { code, message } };
  }
}

function nowFormatted(): string {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`;
}

function nextWindowEndFormatted(period: QuotaPeriod): string {
  const d = new Date();
  const addMs =
    period === '5h' ? 5 * 3600_000 : period === '1w' ? 7 * 86400_000 : 30 * 86400_000;
  const end = new Date(d.getTime() + addMs);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${end.getFullYear()}-${pad(end.getMonth() + 1)}-${pad(end.getDate())} ${pad(end.getHours())}:${pad(end.getMinutes())}:${pad(end.getSeconds())}`;
}

function randomHex(len: number): string {
  const chars = '0123456789abcdef';
  let out = '';
  for (let i = 0; i < len; i++) {
    out += chars[Math.floor(Math.random() * chars.length)];
  }
  return out;
}

class MockStore {
  private state: MockDbState = createInitialMockState();
  private pollTick = 0;

  reset(): void {
    this.state = createInitialMockState();
    this.pollTick = 0;
  }

  setFailClosed(degraded: boolean): void {
    this.state.dependencyDegraded = degraded;
  }

  private clone<T>(v: T): T {
    return JSON.parse(JSON.stringify(v)) as T;
  }

  getDashboardLive(
    modelId?: number,
    groupId?: number,
    _window?: '5m' | '1h' | '6h' | '24h',
  ): DashboardLiveResponse {
    this.pollTick += 1;
    const jitter = (seed: number, span: number) => ((this.pollTick + seed) % (span * 2 + 1)) - span;

    const modelRows: DashboardModelLive[] = this.state.models
      .filter((m) => m.status === 'active' && (!modelId || m.id === modelId))
      .map((m, idx) => {
        const factorNum = Number(m.backoffFactor);
        const availableModelConc = Math.max(1, Math.floor(m.totalConcurrency * factorNum));
        const allocs = this.state.groupModels.filter(
          (gm) => gm.modelId === m.id && (!groupId || gm.groupId === groupId),
        );
        const groups: DashboardGroupSlice[] = allocs.map((gm, gIdx) => {
          const configuredConc = Math.max(1, Math.ceil((m.totalConcurrency * gm.capacityPercent) / 100));
          const availableConc = Math.max(1, Math.ceil((availableModelConc * gm.capacityPercent) / 100));
          const baseLoad = Math.min(availableConc, Math.max(1, Math.floor(availableConc * (0.65 + (gIdx % 2) * 0.2))));
          const activeConc = Math.max(0, Math.min(availableConc, baseLoad + jitter(idx + gIdx, 2)));
          const queuedCount = activeConc >= availableConc ? 2 + ((this.pollTick + gIdx) % 5) : (idx === 2 ? 3 + gIdx : 0);
          return {
            groupId: gm.groupId,
            groupName: gm.groupName,
            activeConc,
            configuredConc,
            availableConc,
            queuedCount,
          };
        });
        const totalActive = Math.min(
          availableModelConc,
          groups.reduce((acc, g) => acc + g.activeConc, 0),
        );
        const totalQueued = groups.reduce((acc, g) => acc + g.queuedCount, 0);
        return {
          modelId: m.id,
          modelCode: m.modelCode,
          configuredConc: m.totalConcurrency,
          availableConc: availableModelConc,
          activeConc: totalActive,
          backoffFactor: m.backoffFactor,
          backoffRecoverHint:
            factorNum < 1
              ? factorNum <= 0.5
                ? '已触底 0.50 · 等待 60s 静默恢复'
                : '60s 无 429 后每分钟 +0.10 恢复'
              : '正常 100%',
          queuedCount: totalQueued,
          groups,
        };
      });

    const userLiveTemplate: DashboardUserLiveRow[] = [
      {
        userId: 1024,
        username: 'zhangwei',
        groupId: 2,
        groupName: '研发核心组',
        modelId: 10,
        modelCode: 'claude-sonnet-4',
        activeConcurrency: Math.min(20, 18 + Math.max(-2, jitter(1, 2))),
        userConcurrencyLimit: 20,
        queuedCount: Math.max(1, 6 + jitter(2, 2)),
        userQueueLimit: 100,
        triggerState: 'starvation_reserved',
        starvationReserved: true,
      },
      {
        userId: 1038,
        username: 'linyue',
        groupId: 3,
        groupName: '算法实验组',
        modelId: 10,
        modelCode: 'claude-sonnet-4',
        activeConcurrency: 20,
        userConcurrencyLimit: 20,
        queuedCount: Math.max(1, 4 + jitter(3, 1)),
        userQueueLimit: 100,
        triggerState: 'user_concurrency_limit',
        starvationReserved: false,
      },
      {
        userId: 1052,
        username: 'chenmo',
        groupId: 4,
        groupName: '数据分析组',
        modelId: 11,
        modelCode: 'gpt-4.1',
        activeConcurrency: Math.min(25, 19 + jitter(4, 2)),
        userConcurrencyLimit: 25,
        queuedCount: Math.max(0, 2 + jitter(5, 1)),
        userQueueLimit: 60,
        triggerState: 'instance_public_queued',
        starvationReserved: false,
      },
      {
        userId: 1019,
        username: 'wanghao',
        groupId: 2,
        groupName: '研发核心组',
        modelId: 11,
        modelCode: 'gpt-4.1',
        activeConcurrency: Math.max(4, 12 + jitter(6, 3)),
        userConcurrencyLimit: 50,
        queuedCount: 0,
        userQueueLimit: 120,
        triggerState: 'direct',
        starvationReserved: false,
      },
      {
        userId: 1088,
        username: 'zhouyi',
        groupId: 1,
        groupName: '默认组',
        modelId: 10,
        modelCode: 'claude-sonnet-4',
        activeConcurrency: Math.max(1, 4 + jitter(7, 1)),
        userConcurrencyLimit: 8,
        queuedCount: 0,
        userQueueLimit: 50,
        triggerState: 'direct',
        starvationReserved: false,
      },
    ];

    const filteredUsers = userLiveTemplate.filter(
      (u) => (!modelId || u.modelId === modelId) && (!groupId || u.groupId === groupId),
    );

    const trend = [
      { label: '14:00', directAllow: 41, queuedAllow: 7, upstream429: 1, gateway429: 1, quota403: 3 },
      { label: '14:15', directAllow: 44, queuedAllow: 9, upstream429: 1, gateway429: 2, quota403: 3 },
      { label: '14:30', directAllow: 48, queuedAllow: 14, upstream429: 2, gateway429: 2, quota403: 4 },
      { label: '14:45', directAllow: 51, queuedAllow: 21, upstream429: 24, gateway429: 5, quota403: 3 },
      { label: '15:00', directAllow: 49, queuedAllow: 18, upstream429: 3, gateway429: 2, quota403: 4 },
      { label: '现在', directAllow: 52 + (this.pollTick % 3), queuedAllow: 16 + (this.pollTick % 4), upstream429: 2, gateway429: 1, quota403: 3 },
    ];

    const filteredRecords = this.state.records.filter(
      (r) => (!modelId || r.modelId === modelId) && (!groupId || r.groupId === groupId),
    );
    const totalPromptTokens = filteredRecords.reduce((acc, r) => acc + r.promptTokens, 0);
    const totalCachedPromptTokens = filteredRecords.reduce((acc, r) => acc + r.cachedPromptTokens, 0);
    const totalCostUsd = Number(
      filteredRecords.reduce((acc, r) => acc + r.costUsd, 0).toFixed(6),
    );
    const cacheHitRate =
      totalPromptTokens === 0
        ? '0.0%'
        : `${((totalCachedPromptTokens * 100) / totalPromptTokens).toFixed(1)}%`;

    return {
      updatedTime: nowFormatted(),
      onlineInstances: 2,
      dependencyDegraded: this.state.dependencyDegraded,
      grafanaEmbedUrl: this.state.settings.grafana_embed_url,
      kpis: {
        totalRequests: 128450 + this.pollTick * 17,
        requestsPerSecond: (42.8 + (this.pollTick % 5) * 0.4).toFixed(1),
        deltaPercent: '+12.4%',
        prdSuccessRate: this.state.dependencyDegraded ? '96.18%' : '99.42%',
        rateLimitedTotal: 1204 + this.pollTick,
        queuedAllowedCount: 968 + this.pollTick,
        queueTimeoutCount: 64,
        serviceQpsRejectCount: 38,
        overTpmCount: 12,
        upstream429Count: 122,
        insufficientQuotaCount: 318,
        execP99Seconds: '4.82s',
        execAvgSeconds: '1.24s',
        execP95Seconds: '3.15s',
        execTimeoutCount: 7,
        totalPromptTokens,
        totalCachedPromptTokens,
        cacheHitRate,
        totalCostUsd,
      },
      trend,
      models: modelRows,
      users: filteredUsers,
    };
  }

  getRecords(query: UsageRecordsQuery): UsageRecordsPage {
    const page = Math.max(1, query.page ?? 1);
    const pageSize = Math.min(200, Math.max(1, query.pageSize ?? 10));
    const searchLower = (query.search ?? '').trim().toLowerCase();

    const filtered = this.state.records.filter((r) => {
      if (query.userId && r.userId !== query.userId) return false;
      if (query.apiKeyId && r.apiKeyId !== query.apiKeyId) return false;
      if (query.groupId && r.groupId !== query.groupId) return false;
      if (query.modelId && r.modelId !== query.modelId) return false;
      if (query.disposition && r.disposition !== query.disposition) return false;
      if (query.rejectReason && r.rejectReason !== query.rejectReason) return false;
      if (query.triggerCondition && r.triggerCondition !== query.triggerCondition) return false;
      if (query.reasoningEffort) {
        if (query.reasoningEffort === '__none__') {
          if (r.reasoningEffort !== null && r.reasoningEffort !== '') return false;
        } else if (r.reasoningEffort !== query.reasoningEffort) {
          return false;
        }
      }
      if (query.startTime && r.createTime < query.startTime) return false;
      if (query.endTime && r.createTime > query.endTime) return false;
      if (searchLower) {
        const hay = `${r.requestId} ${r.username} ${r.keyPrefix} ${r.modelCode} ${r.reasoningEffort ?? ''}`.toLowerCase();
        if (!hay.includes(searchLower)) return false;
      }
      return true;
    });

    const start = (page - 1) * pageSize;
    return {
      items: this.clone(filtered.slice(start, start + pageSize)),
      total: filtered.length,
      page,
      pageSize,
    };
  }

  getGroups(): UserGroup[] {
    return this.clone(this.state.groups);
  }

  createGroup(input: { name: string; defaultUserQueueLimit: number }): UserGroup {
    const name = input.name.trim();
    if (!name || input.defaultUserQueueLimit < 1) {
      throw new MockApiError(400, '400001', '用户组名称不能为空，且排队上限需 >= 1');
    }
    if (this.state.groups.some((g) => g.name === name)) {
      throw new MockApiError(409, '400003', `用户组「${name}」已存在`);
    }
    const ts = nowFormatted();
    const created: UserGroup = {
      id: ++this.state.nextId,
      name,
      isDefault: false,
      defaultUserQueueLimit: input.defaultUserQueueLimit,
      memberCount: 0,
      createTime: ts,
      updateTime: ts,
    };
    this.state.groups.push(created);
    return this.clone(created);
  }

  updateGroup(id: number, input: { name: string; defaultUserQueueLimit: number }): UserGroup {
    const group = this.state.groups.find((g) => g.id === id);
    if (!group) throw new MockApiError(404, '400004', '用户组不存在');
    const name = input.name.trim();
    if (!name || input.defaultUserQueueLimit < 1) {
      throw new MockApiError(400, '400001', '参数不合法：排队上限必须 >= 1');
    }
    if (this.state.groups.some((g) => g.id !== id && g.name === name)) {
      throw new MockApiError(409, '400003', `用户组「${name}」已存在`);
    }
    group.name = name;
    group.defaultUserQueueLimit = input.defaultUserQueueLimit;
    group.updateTime = nowFormatted();
    this.state.groupModels.forEach((gm) => {
      if (gm.groupId === id) gm.groupName = name;
    });
    this.state.users.forEach((u) => {
      if (u.groupId === id) u.groupName = name;
    });
    return this.clone(group);
  }

  deleteGroup(id: number): void {
    const group = this.state.groups.find((g) => g.id === id);
    if (!group) throw new MockApiError(404, '400004', '用户组不存在');
    if (group.isDefault) {
      throw new MockApiError(400, '400005', '内置默认组禁止删除');
    }
    if (this.state.users.some((u) => u.groupId === id)) {
      throw new MockApiError(400, '400005', '该用户组下仍有关联用户，请先迁移成员');
    }
    this.state.groups = this.state.groups.filter((g) => g.id !== id);
    this.state.groupModels = this.state.groupModels.filter((gm) => gm.groupId !== id);
  }

  getGroupModels(modelId?: number): GroupModelAllocation[] {
    const list = modelId
      ? this.state.groupModels.filter((gm) => gm.modelId === modelId)
      : this.state.groupModels;
    return this.clone(list);
  }

  saveModelAllocations(modelId: number, items: UpsertGroupModelItem[]): GroupModelAllocation[] {
    const model = this.state.models.find((m) => m.id === modelId);
    if (!model) throw new MockApiError(404, '400004', '模型不存在');
    let sum = 0;
    for (const item of items) {
      if (item.capacityPercent < 1 || item.capacityPercent > 100) {
        throw new MockApiError(400, '400001', '容量百分比必须在 1~100 之间');
      }
      if (item.userConcurrencyLimit < 1 || item.userQueueLimit < 1) {
        throw new MockApiError(400, '400001', '单用户并发与排队上限必须 >= 1');
      }
      sum += item.capacityPercent;
    }
    if (sum > 100) {
      throw new MockApiError(400, '400002', `模型 ${model.modelCode} 各组占比总和为 ${sum}%，不得超过 100%`);
    }

    this.state.groupModels = this.state.groupModels.filter((gm) => gm.modelId !== modelId);
    for (const item of items) {
      const group = this.state.groups.find((g) => g.id === item.groupId);
      if (!group) throw new MockApiError(404, '400004', `用户组 ID ${item.groupId} 不存在`);
      this.state.groupModels.push({
        id: ++this.state.nextId,
        groupId: group.id,
        groupName: group.name,
        modelId: model.id,
        modelCode: model.modelCode,
        capacityPercent: item.capacityPercent,
        userConcurrencyLimit: item.userConcurrencyLimit,
        userQueueLimit: item.userQueueLimit,
      });
    }
    return this.getGroupModels(modelId);
  }

  getProviders(): Provider[] {
    return this.clone(this.state.providers);
  }

  createProvider(input: { name: string; baseUrl: string; supportsCancel: boolean }): Provider {
    const name = input.name.trim();
    const baseUrl = input.baseUrl.trim();
    if (!name || !baseUrl.startsWith('http')) {
      throw new MockApiError(400, '400001', '供应商名称或 Base URL 格式不合法');
    }
    if (this.state.providers.some((p) => p.name === name)) {
      throw new MockApiError(409, '400003', `供应商「${name}」已存在`);
    }
    const created: Provider = {
      id: ++this.state.nextId,
      name,
      baseUrl,
      supportsCancel: input.supportsCancel,
      status: 'active',
      keys: [],
      createTime: nowFormatted(),
    };
    this.state.providers.push(created);
    return this.clone(created);
  }

  updateProvider(
    id: number,
    input: { name: string; baseUrl: string; supportsCancel: boolean; status: ResourceStatus },
  ): Provider {
    const provider = this.state.providers.find((p) => p.id === id);
    if (!provider) throw new MockApiError(404, '400004', '供应商不存在');
    if (!input.name.trim() || !input.baseUrl.trim().startsWith('http')) {
      throw new MockApiError(400, '400001', '供应商名称或 Base URL 不合法');
    }
    provider.name = input.name.trim();
    provider.baseUrl = input.baseUrl.trim();
    provider.supportsCancel = input.supportsCancel;
    provider.status = input.status;
    this.state.models.forEach((m) => {
      if (m.providerId === id) {
        m.providerName = provider.name;
        m.supportsCancel = provider.supportsCancel;
      }
    });
    return this.clone(provider);
  }

  deleteProvider(id: number): void {
    const provider = this.state.providers.find((p) => p.id === id);
    if (!provider) throw new MockApiError(404, '400004', '供应商不存在');
    if (this.state.models.some((m) => m.providerId === id && m.status === 'active')) {
      throw new MockApiError(400, '400005', '该供应商仍有已启用模型引用，请先停用关联模型');
    }
    this.state.providers = this.state.providers.filter((p) => p.id !== id);
  }

  addProviderKey(providerId: number, rawKey: string, name?: string): ProviderKey {
    const provider = this.state.providers.find((p) => p.id === providerId);
    if (!provider) throw new MockApiError(404, '400004', '供应商不存在');
    const trimmed = rawKey.trim();
    if (trimmed.length < 8) {
      throw new MockApiError(400, '400001', '上游 API Key 长度至少 8 位');
    }
    const keyName = name && name.trim() ? name.trim() : `key-${Date.now()}`;
    if (keyName.length > 64) {
      throw new MockApiError(400, '400001', '上游账号 Key 名称长度须 <= 64');
    }
    const created: ProviderKey = {
      id: ++this.state.nextId,
      providerId,
      name: keyName,
      keyMask: `****${trimmed.slice(-4)}`,
      status: 'active',
      createTime: nowFormatted(),
    };
    provider.keys.push(created);
    return this.clone(created);
  }

  toggleProviderKeyStatus(keyId: number, status: ResourceStatus): ProviderKey {
    for (const p of this.state.providers) {
      const k = p.keys.find((item) => item.id === keyId);
      if (k) {
        k.status = status;
        return this.clone(k);
      }
    }
    throw new MockApiError(404, '400004', '上游 Key 不存在');
  }

  deleteProviderKey(keyId: number): void {
    for (const p of this.state.providers) {
      const idx = p.keys.findIndex((item) => item.id === keyId);
      if (idx >= 0) {
        p.keys.splice(idx, 1);
        return;
      }
    }
    throw new MockApiError(404, '400004', '上游 Key 不存在');
  }

  getModels(): ModelConfig[] {
    return this.clone(this.state.models);
  }

  upsertModel(
    id: number | null,
    input: Omit<ModelConfig, 'id' | 'providerName' | 'supportsCancel' | 'backoffFactor'>,
  ): ModelConfig {
    if (!input.modelCode.trim() || !input.upstreamModel.trim()) {
      throw new MockApiError(400, '400001', 'model_code 与上游模型名不能为空');
    }
    if (
      input.totalConcurrency < 1 ||
      input.defaultUserConcurrency < 1 ||
      input.maxOutputTokens < 1 ||
      input.maxExecSeconds < 1 ||
      input.maxWaitSeconds < 1 ||
      input.maxWaitSeconds > 600
    ) {
      throw new MockApiError(400, '400001', '容量、超时参数不合法（max_wait_seconds 须在 1~600 之间）');
    }
    if ((input.totalRpm !== null && input.totalRpm < 1) || (input.totalTpm !== null && input.totalTpm < 1)) {
      throw new MockApiError(400, '400001', 'RPM / TPM 若设置上限则必须 >= 1');
    }
    const prices = [
      input.inputPricePerMillion,
      input.cachedInputPricePerMillion,
      input.outputPricePerMillion,
    ];
    if (prices.some((p) => !Number.isFinite(p) || p < 0 || p > 1_000_000)) {
      throw new MockApiError(400, '400001', '模型单价须在 0 ~ 1,000,000 USD/1M 之间');
    }
    const provider = this.state.providers.find((p) => p.id === input.providerId);
    if (!provider) throw new MockApiError(404, '400004', '所属供应商不存在');

    if (id === null) {
      if (this.state.models.some((m) => m.modelCode === input.modelCode.trim())) {
        throw new MockApiError(409, '400003', `模型编码 ${input.modelCode} 已存在`);
      }
      const created: ModelConfig = {
        ...input,
        id: ++this.state.nextId,
        modelCode: input.modelCode.trim(),
        upstreamModel: input.upstreamModel.trim(),
        providerName: provider.name,
        supportsCancel: provider.supportsCancel,
        backoffFactor: '1.00',
      };
      this.state.models.push(created);
      return this.clone(created);
    }

    const existing = this.state.models.find((m) => m.id === id);
    if (!existing) throw new MockApiError(404, '400004', '模型不存在');
    if (this.state.models.some((m) => m.id !== id && m.modelCode === input.modelCode.trim())) {
      throw new MockApiError(409, '400003', `模型编码 ${input.modelCode} 已存在`);
    }
    Object.assign(existing, {
      ...input,
      modelCode: input.modelCode.trim(),
      upstreamModel: input.upstreamModel.trim(),
      providerName: provider.name,
      supportsCancel: provider.supportsCancel,
    });
    return this.clone(existing);
  }

  getUsers(): UserItem[] {
    return this.clone(this.state.users.map((u) => ({
      ...u,
      keys: u.keys.filter((k) => k.status !== 'deleted'),
    })));
  }

  createUser(input: {
    username: string;
    groupId: number;
    quotaPeriod: QuotaPeriod;
    quotaLimit: number | null;
  }): UserItem {
    const username = input.username.trim();
    if (!username) throw new MockApiError(400, '400001', '用户名不能为空');
    if (this.state.users.some((u) => u.username === username)) {
      throw new MockApiError(409, '400003', `用户「${username}」已存在`);
    }
    if (input.quotaLimit !== null && (input.quotaLimit < 0.000001 || input.quotaLimit > 1_000_000_000)) {
      throw new MockApiError(400, '400001', '美元额度上限需在 0.000001 ~ 1,000,000,000 USD 之间或设为不限');
    }
    const group = this.state.groups.find((g) => g.id === input.groupId);
    if (!group) throw new MockApiError(404, '400004', '所属用户组不存在');
    const created: UserItem = {
      id: ++this.state.nextId,
      username,
      groupId: group.id,
      groupName: group.name,
      status: 'active',
      quotaPeriod: input.quotaPeriod,
      quotaLimit: input.quotaLimit,
      quotaUsed: 0,
      quotaWindowStartTime: nowFormatted(),
      nextResetTime: nextWindowEndFormatted(input.quotaPeriod),
      keys: [],
    };
    group.memberCount += 1;
    this.state.users.push(created);
    return this.clone(created);
  }

  updateUser(
    id: number,
    input: {
      groupId: number;
      status: ResourceStatus;
      quotaPeriod: QuotaPeriod;
      quotaLimit: number | null;
      resetWindow?: boolean;
    },
  ): UserItem {
    const user = this.state.users.find((u) => u.id === id);
    if (!user) throw new MockApiError(404, '400004', '用户不存在');
    if (input.quotaLimit !== null && (input.quotaLimit < 0.000001 || input.quotaLimit > 1_000_000_000)) {
      throw new MockApiError(400, '400001', '美元额度上限需在 0.000001 ~ 1,000,000,000 USD 之间或设为不限');
    }
    const nextGroup = this.state.groups.find((g) => g.id === input.groupId);
    if (!nextGroup) throw new MockApiError(404, '400004', '目标用户组不存在');
    if (user.groupId !== nextGroup.id) {
      const oldGroup = this.state.groups.find((g) => g.id === user.groupId);
      if (oldGroup && oldGroup.memberCount > 0) oldGroup.memberCount -= 1;
      nextGroup.memberCount += 1;
    }
    user.groupId = nextGroup.id;
    user.groupName = nextGroup.name;
    user.status = input.status;
    user.quotaPeriod = input.quotaPeriod;
    user.quotaLimit = input.quotaLimit;
    if (input.resetWindow) {
      user.quotaUsed = 0;
      user.quotaWindowStartTime = nowFormatted();
      user.nextResetTime = nextWindowEndFormatted(input.quotaPeriod);
    }
    return this.clone(user);
  }

  createApiKey(userId: number, name: string): CreateKeyResponse {
    const user = this.state.users.find((u) => u.id === userId);
    if (!user) throw new MockApiError(404, '400004', '用户不存在');
    const trimmed = name.trim();
    if (!trimmed) throw new MockApiError(400, '400001', 'Key 名称不能为空');
    const rawHex = randomHex(32);
    const plainKey = `sb-sk-${rawHex}`;
    const keyItem: ApiKeyItem = {
      id: ++this.state.nextId,
      userId,
      name: trimmed,
      keyPrefix: `sb-sk-${rawHex.slice(0, 4)}...${rawHex.slice(-4)}`,
      status: 'active',
      createTime: nowFormatted(),
      lastUsedTime: null,
    };
    user.keys.push(keyItem);
    return { key: this.clone(keyItem), plainKey };
  }

  updateApiKeyStatus(keyId: number, status: 'active' | 'disabled'): ApiKeyItem {
    for (const u of this.state.users) {
      const key = u.keys.find((k) => k.id === keyId && k.status !== 'deleted');
      if (key) {
        key.status = status;
        return this.clone(key);
      }
    }
    throw new MockApiError(404, '400004', 'API Key 不存在');
  }

  deleteApiKey(keyId: number): void {
    for (const u of this.state.users) {
      const key = u.keys.find((k) => k.id === keyId);
      if (key) {
        key.status = 'deleted';
        return;
      }
    }
    throw new MockApiError(404, '400004', 'API Key 不存在');
  }

  getSettings(): GatewaySettings {
    return this.clone(this.state.settings);
  }

  updateSettings(patch: Partial<GatewaySettings>): GatewaySettings {
    const next = { ...this.state.settings, ...patch };
    if (
      next.service_qps_limit < 1 ||
      next.default_max_exec_seconds < 1 ||
      next.default_max_wait_seconds < 1 ||
      next.default_max_wait_seconds > 600 ||
      next.default_user_queue_limit < 1 ||
      next.non_cancellable_hard_cap_seconds < 1 ||
      next.starvation_protect_seconds < 1
    ) {
      throw new MockApiError(400, '400001', '设置参数超出合法范围（max_wait_seconds 须为 1~600）');
    }
    if (next.grafana_embed_url && !/^https?:\/\//.test(next.grafana_embed_url)) {
      throw new MockApiError(400, '400001', 'Grafana URL 必须以 http:// 或 https:// 开头');
    }
    if (next.grafana_quota_embed_url && !/^https?:\/\//.test(next.grafana_quota_embed_url)) {
      throw new MockApiError(400, '400001', 'Grafana 额度大盘 URL 必须以 http:// 或 https:// 开头');
    }
    this.state.settings = next;
    return this.clone(this.state.settings);
  }

  getAccountQuotaDashboard(
    providerId?: number,
    providerKeyId?: number,
    modelId?: number,
    window: AccountQuotaWindow = '5h',
  ): AccountQuotaDashboardResponse {
    const makeSummary = (
      costUsd: number,
      uncached: number,
      cached: number,
      output: number,
      reqs: number,
    ): AccountQuotaWindowSummary => {
      const inputTokens = uncached + cached;
      const totalTokens = inputTokens + output;
      const cacheHitRate =
        inputTokens === 0 ? '0.0%' : `${((cached * 100) / inputTokens).toFixed(1)}%`;
      return {
        costUsd: Number(costUsd.toFixed(6)),
        inputTokens,
        uncachedInputTokens: uncached,
        cachedInputTokens: cached,
        outputTokens: output,
        totalTokens,
        cacheHitRate,
        requestCount: reqs,
      };
    };

    const sumSummaries = (list: AccountQuotaWindowSummary[]): AccountQuotaWindowSummary => {
      let cost = 0;
      let uncached = 0;
      let cached = 0;
      let output = 0;
      let reqs = 0;
      for (const s of list) {
        cost += s.costUsd;
        uncached += s.uncachedInputTokens;
        cached += s.cachedInputTokens;
        output += s.outputTokens;
        reqs += s.requestCount;
      }
      return makeSummary(cost, uncached, cached, output, reqs);
    };

    const keyModelsAll: ProviderKeyModelQuotaRow[] = [];
    for (const model of this.state.models) {
      const provider = this.state.providers.find((p) => p.id === model.providerId);
      if (!provider) continue;
      const keys = provider.keys.length > 0 ? provider.keys : [];
      keys.forEach((k, idx) => {
        if (providerId && provider.id !== providerId) return;
        if (providerKeyId && k.id !== providerKeyId) return;
        if (modelId && model.id !== modelId) return;
        if (k.status !== 'active' && idx > 0) return;

        const baseScale = (model.id === 10 ? 1.4 : model.id === 11 ? 1.1 : 0.65) * (idx === 0 ? 1 : 0.72);
        const u5 = Math.round(18_000 * baseScale);
        const c5 = Math.round(28_000 * baseScale);
        const o5 = Math.round(6_400 * baseScale);
        const costFor = (u: number, c: number, o: number) =>
          (u * model.inputPricePerMillion +
            c * model.cachedInputPricePerMillion +
            o * model.outputPricePerMillion) /
          1_000_000;

        const w5h = makeSummary(costFor(u5, c5, o5), u5, c5, o5, Math.max(1, Math.round(34 * baseScale)));
        const w1w = makeSummary(
          costFor(u5 * 14, c5 * 16, o5 * 14),
          u5 * 14,
          c5 * 16,
          o5 * 14,
          Math.max(1, Math.round(460 * baseScale)),
        );
        const w1m = makeSummary(
          costFor(u5 * 52, c5 * 60, o5 * 50),
          u5 * 52,
          c5 * 60,
          o5 * 50,
          Math.max(1, Math.round(1820 * baseScale)),
        );

        keyModelsAll.push({
          providerId: provider.id,
          providerName: provider.name,
          providerKeyId: k.id,
          providerKeyName: k.name ?? `key-${k.id}`,
          providerKeyMask: k.keyMask,
          modelId: model.id,
          modelCode: model.modelCode,
          w5h,
          w1w,
          w1m,
        });
      });
    }

    const pmMap = new Map<string, ProviderModelQuotaRow>();
    for (const row of keyModelsAll) {
      const key = `${row.providerId}:${row.modelId}`;
      const existing = pmMap.get(key);
      if (!existing) {
        const m = this.state.models.find((item) => item.id === row.modelId);
        pmMap.set(key, {
          providerId: row.providerId,
          providerName: row.providerName,
          modelId: row.modelId,
          modelCode: row.modelCode,
          upstreamModel: m?.upstreamModel ?? row.modelCode,
          inputPricePerMillion: m?.inputPricePerMillion ?? 0,
          cachedInputPricePerMillion: m?.cachedInputPricePerMillion ?? 0,
          outputPricePerMillion: m?.outputPricePerMillion ?? 0,
          w5h: row.w5h,
          w1w: row.w1w,
          w1m: row.w1m,
        });
      } else {
        existing.w5h = sumSummaries([existing.w5h, row.w5h]);
        existing.w1w = sumSummaries([existing.w1w, row.w1w]);
        existing.w1m = sumSummaries([existing.w1m, row.w1m]);
      }
    }

    if (!providerKeyId) {
      for (const m of this.state.models) {
        if (providerId && m.providerId !== providerId) continue;
        if (modelId && m.id !== modelId) continue;
        const key = `${m.providerId}:${m.id}`;
        if (!pmMap.has(key)) {
          const zero = makeSummary(0, 0, 0, 0, 0);
          pmMap.set(key, {
            providerId: m.providerId,
            providerName: m.providerName,
            modelId: m.id,
            modelCode: m.modelCode,
            upstreamModel: m.upstreamModel,
            inputPricePerMillion: m.inputPricePerMillion,
            cachedInputPricePerMillion: m.cachedInputPricePerMillion,
            outputPricePerMillion: m.outputPricePerMillion,
            w5h: zero,
            w1w: zero,
            w1m: zero,
          });
        }
      }
    }

    const providerModels = Array.from(pmMap.values()).sort((a, b) => b.w1m.costUsd - a.w1m.costUsd);
    const providerKeyModels = [...keyModelsAll].sort((a, b) => b.w1m.costUsd - a.w1m.costUsd);

    const summary5h = sumSummaries(providerKeyModels.map((r) => r.w5h));
    const summary1w = sumSummaries(providerKeyModels.map((r) => r.w1w));
    const summary1m = sumSummaries(providerKeyModels.map((r) => r.w1m));

    const activeSummary = window === '1w' ? summary1w : window === '1m' ? summary1m : summary5h;
    const bucketCount = window === '1w' ? 14 : 15;
    const labels5h = [
      '07:00', '07:20', '07:40', '08:00', '08:20', '08:40', '09:00', '09:20',
      '09:40', '10:00', '10:20', '10:40', '11:00', '11:20', '现在',
    ];
    const labels1w = [
      '12-25 00:00', '12-25 12:00', '12-26 00:00', '12-26 12:00', '12-27 00:00', '12-27 12:00',
      '12-28 00:00', '12-28 12:00', '12-29 00:00', '12-29 12:00', '12-30 00:00', '12-30 12:00',
      '12-31 00:00', '现在',
    ];
    const labels1m = [
      '12-03', '12-05', '12-07', '12-09', '12-11', '12-13', '12-15', '12-17',
      '12-19', '12-21', '12-23', '12-25', '12-27', '12-29', '现在',
    ];
    const labels = window === '1w' ? labels1w : window === '1m' ? labels1m : labels5h;
    const weights = Array.from({ length: bucketCount }, (_, i) => 0.65 + ((i * 5) % 7) * 0.1);
    const weightSum = weights.reduce((acc, w) => acc + w, 0);

    const trend: AccountQuotaTrendPoint[] = labels.map((label, i) => {
      const ratio = weights[i] / weightSum;
      return {
        label,
        costUsd: Number((activeSummary.costUsd * ratio).toFixed(6)),
        uncachedInputTokens: Math.round(activeSummary.uncachedInputTokens * ratio),
        cachedInputTokens: Math.round(activeSummary.cachedInputTokens * ratio),
        outputTokens: Math.round(activeSummary.outputTokens * ratio),
        requestCount: Math.round(activeSummary.requestCount * ratio),
      };
    });

    return {
      updatedTime: nowFormatted(),
      grafanaQuotaEmbedUrl: this.state.settings.grafana_quota_embed_url,
      activeWindow: window,
      summary5h,
      summary1w,
      summary1m,
      providerModels,
      providerKeyModels,
      trend,
    };
  }
}

export const mockStore = new MockStore();

declare global {
  interface Window {
    __SHOEBILL_MOCK__?: {
      setFailClosed: (degraded: boolean) => void;
      reset: () => void;
    };
  }
}

if (typeof window !== 'undefined') {
  window.__SHOEBILL_MOCK__ = {
    setFailClosed: (degraded: boolean) => mockStore.setFailClosed(degraded),
    reset: () => mockStore.reset(),
  };
}
