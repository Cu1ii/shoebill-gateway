import * as React from 'react';
import { AlertTriangle, RefreshCw, Trash2 } from 'lucide-react';
import { GatewayClientError, gatewayApi } from '@/api/client';
import { ERROR_CODE_DICTIONARY } from '@/api/errorCodes';
import type { ModelConfig, Provider, ProviderKey, ResourceStatus } from '@/api/types';
import { cn } from '@/lib/cn';
import { formatPricePerMillion, hasAtMostDecimals } from '@/lib/format';
import { Badge, StatusDot } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardBody, CardHeader, CardTitle } from '@/components/ui/card';
import { ConfirmDialog, Dialog, DrawerContent, ModalContent } from '@/components/ui/dialog';
import { Input, InputGroup } from '@/components/ui/input';
import { Select } from '@/components/ui/select';
import { Switch } from '@/components/ui/switch';
import { useToast } from '@/components/ui/toast';

interface ProviderFormState {
  name: string;
  baseUrl: string;
  supportsCancel: boolean;
  status: ResourceStatus;
}

interface ModelFormState {
  modelCode: string;
  upstreamModel: string;
  providerId: string;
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

function formatError(err: unknown): { code: string; message: string } {
  if (err instanceof GatewayClientError) {
    const dictLabel = ERROR_CODE_DICTIONARY.find((item) => item.code === err.code)?.label;
    return { code: err.code, message: dictLabel ? `${dictLabel}：${err.message}` : err.message };
  }
  return { code: 'unknown', message: err instanceof Error ? err.message : '请求失败，请稍后重试' };
}

export function ProvidersPage() {
  const { pushToast } = useToast();

  const [providers, setProviders] = React.useState<Provider[]>([]);
  const [models, setModels] = React.useState<ModelConfig[]>([]);
  const [loading, setLoading] = React.useState(true);
  const [refreshing, setRefreshing] = React.useState(false);

  // Provider create / edit modal
  const [providerModalOpen, setProviderModalOpen] = React.useState(false);
  const [editingProviderId, setEditingProviderId] = React.useState<number | null>(null);
  const [providerForm, setProviderForm] = React.useState<ProviderFormState>({
    name: '',
    baseUrl: '',
    supportsCancel: true,
    status: 'active',
  });
  const [savingProvider, setSavingProvider] = React.useState(false);

  // Provider delete confirm
  const [deleteProviderTarget, setDeleteProviderTarget] = React.useState<Provider | null>(null);
  const [deletingProvider, setDeletingProvider] = React.useState(false);

  // Provider upstream key pool
  const [keyModalProvider, setKeyModalProvider] = React.useState<Provider | null>(null);
  const [newUpstreamKey, setNewUpstreamKey] = React.useState('');
  const [newUpstreamKeyName, setNewUpstreamKeyName] = React.useState('');
  const [savingKey, setSavingKey] = React.useState(false);
  const [togglingKeyId, setTogglingKeyId] = React.useState<number | null>(null);
  const [deleteKeyTarget, setDeleteKeyTarget] = React.useState<ProviderKey | null>(null);
  const [deletingKey, setDeletingKey] = React.useState(false);

  // Model capacity drawer
  const [modelDrawerOpen, setModelDrawerOpen] = React.useState(false);
  const [editingModelId, setEditingModelId] = React.useState<number | null>(null);
  const [modelForm, setModelForm] = React.useState<ModelFormState | null>(null);
  const [savingModel, setSavingModel] = React.useState(false);

  const loadAll = React.useCallback(async (silent = false) => {
    if (silent) setRefreshing(true);
    else setLoading(true);
    try {
      const [pList, mList] = await Promise.all([gatewayApi.getProviders(), gatewayApi.getModels()]);
      setProviders(pList);
      setModels(mList);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `加载配置失败 (${info.code})`, detail: info.message });
    } finally {
      setLoading(false);
      setRefreshing(false);
    }
  }, [pushToast]);

  React.useEffect(() => {
    void loadAll();
  }, [loadAll]);

  const openCreateProvider = () => {
    setEditingProviderId(null);
    setProviderForm({ name: '', baseUrl: '', supportsCancel: true, status: 'active' });
    setProviderModalOpen(true);
  };

  const openEditProvider = (p: Provider) => {
    setEditingProviderId(p.id);
    setProviderForm({
      name: p.name,
      baseUrl: p.baseUrl,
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
    setSavingProvider(true);
    try {
      if (editingProviderId === null) {
        await gatewayApi.createProvider({
          name: trimmedName,
          baseUrl: trimmedUrl,
          supportsCancel: providerForm.supportsCancel,
        });
        pushToast({ tone: 'success', title: `供应商「${trimmedName}」已创建` });
      } else {
        await gatewayApi.updateProvider(editingProviderId, {
          name: trimmedName,
          baseUrl: trimmedUrl,
          supportsCancel: providerForm.supportsCancel,
          status: providerForm.status,
        });
        pushToast({ tone: 'success', title: `供应商「${trimmedName}」已更新` });
      }
      setProviderModalOpen(false);
      await loadAll(true);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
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
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      if (err instanceof GatewayClientError && err.code === '400005') {
        pushToast({
          tone: 'warning',
          title: '受保护资源禁止删除 (400005)',
          detail: `${err.message}。请先停用或调整关联模型后再删除供应商。`,
        });
      } else {
        pushToast({
          tone: 'danger',
          title: `删除供应商失败 (${info.code})`,
          detail: info.message,
        });
      }
    } finally {
      setDeletingProvider(false);
    }
  };

  const handleAddProviderKey = async () => {
    if (!keyModalProvider) return;
    const trimmed = newUpstreamKey.trim();
    if (trimmed.length < 8) {
      pushToast({ tone: 'warning', title: '上游 Key 长度至少 8 位' });
      return;
    }
    const trimmedName = newUpstreamKeyName.trim();
    if (trimmedName.length > 64) {
      pushToast({ tone: 'warning', title: '账号名称长度须 <= 64 字符' });
      return;
    }
    setSavingKey(true);
    try {
      await gatewayApi.addProviderKey(keyModalProvider.id, trimmed, trimmedName || undefined);
      pushToast({
        tone: 'success',
        title: '上游 Key 已加入轮询池',
        detail: `${trimmedName ? `${trimmedName} · ` : ''}掩码 ****${trimmed.slice(-4)} 已启用 Round-Robin 轮询`,
      });
      setKeyModalProvider(null);
      setNewUpstreamKey('');
      setNewUpstreamKeyName('');
      await loadAll(true);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `添加 Key 失败 (${info.code})`, detail: info.message });
    } finally {
      setSavingKey(false);
    }
  };

  const handleToggleKey = async (key: ProviderKey) => {
    const next: ResourceStatus = key.status === 'active' ? 'disabled' : 'active';
    setTogglingKeyId(key.id);
    try {
      await gatewayApi.toggleProviderKeyStatus(key.id, next);
      pushToast({
        tone: 'success',
        title: `上游 Key ${key.keyMask} 已${next === 'active' ? '启用' : '停用'}`,
      });
      await loadAll(true);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `切换 Key 状态失败 (${info.code})`, detail: info.message });
    } finally {
      setTogglingKeyId(null);
    }
  };

  const handleDeleteProviderKey = async () => {
    if (!deleteKeyTarget) return;
    setDeletingKey(true);
    try {
      await gatewayApi.deleteProviderKey(deleteKeyTarget.id);
      pushToast({ tone: 'success', title: `上游 Key ${deleteKeyTarget.keyMask} 已移除` });
      setDeleteKeyTarget(null);
      await loadAll(true);
    } catch (err) {
      setDeleteKeyTarget(null);
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `删除 Key 失败 (${info.code})`, detail: info.message });
    } finally {
      setDeletingKey(false);
    }
  };

  const openCreateModel = () => {
    const firstProvider = providers[0];
    setEditingModelId(null);
    setModelForm({
      modelCode: '',
      upstreamModel: '',
      providerId: firstProvider ? String(firstProvider.id) : '',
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
      !Number.isInteger(modelForm.maxExecSeconds) || modelForm.maxExecSeconds < 1
    ) {
      pushToast({ tone: 'warning', title: '参数校验失败', detail: '并发、Token 与执行超时参数须为 ≥ 1 的整数' });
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
            ? `模型「${modelForm.modelCode.trim()}」已创建`
            : `模型「${modelForm.modelCode.trim()}」容量与美元单价已更新`,
      });
      setModelDrawerOpen(false);
      await loadAll(true);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `保存模型失败 (${info.code})`, detail: info.message });
    } finally {
      setSavingModel(false);
    }
  };

  return (
    <div className="space-y-4">
      <section className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-[20px] font-semibold tracking-tight text-ink">供应商与模型</h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            配置上游 OpenAI 兼容供应商、多 Key 轮询池、对外模型总容量与美元单价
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
              <Card key={idx} className="h-[260px] animate-pulse bg-subtle/60" />
            ))
          : providers.map((provider) => {
              const mountedModels = models.filter((m) => m.providerId === provider.id);
              return (
                <Card key={provider.id} className="flex flex-col justify-between">
                  <CardBody className="space-y-3.5">
                    <div className="flex items-start justify-between gap-3">
                      <div className="min-w-0 space-y-1">
                        <div className="flex flex-wrap items-center gap-2">
                          <h2 className="text-[15px] font-semibold text-ink">{provider.name}</h2>
                          <Badge mono size="sm">
                            openai_compatible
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

                    <div className="flex flex-wrap items-center gap-2">
                      {provider.supportsCancel ? (
                        <Badge variant="success">支持取消</Badge>
                      ) : (
                        <Badge variant="warning">不支持取消 · 后台续读</Badge>
                      )}
                      {provider.supportsCancel && (
                        <span className="text-2xs text-ink-muted">取消后立即释放上游并发</span>
                      )}
                    </div>

                    <div className="space-y-2 rounded-md border border-border-subtle bg-subtle/50 p-3">
                      <div className="flex items-center justify-between gap-2">
                        <span className="text-xs font-medium text-ink-secondary">
                          上游 Key 池（Round-Robin 轮询）
                        </span>
                        <div className="flex items-center gap-2">
                          <span className="sb-tabular-mono text-2xs text-ink-muted">
                            {provider.keys.filter((k) => k.status === 'active').length}/{provider.keys.length} 启用
                          </span>
                          <Button
                            size="sm"
                            variant="secondary"
                            onClick={() => {
                              setKeyModalProvider(provider);
                              setNewUpstreamKey('');
                              setNewUpstreamKeyName('');
                            }}
                          >
                            + 添加 Key
                          </Button>
                        </div>
                      </div>

                      {provider.keys.length === 0 ? (
                        <div className="py-2 text-xs text-ink-muted">暂无上游 Key，点击「+ 添加 Key」配置</div>
                      ) : (
                        <div className="space-y-1.5">
                          {provider.keys.map((k) => (
                            <div
                              key={k.id}
                              className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-border-subtle bg-surface px-2.5 py-1.5"
                            >
                              <div className="flex items-center gap-2">
                                <Switch
                                  checked={k.status === 'active'}
                                  disabled={togglingKeyId === k.id}
                                  onCheckedChange={() => void handleToggleKey(k)}
                                  ariaLabel={`切换上游 Key ${k.keyMask} 启用状态`}
                                />
                                {k.name && (
                                  <span className="text-xs font-medium text-ink">{k.name}</span>
                                )}
                                <span className="sb-tabular-mono text-xs font-medium text-ink-secondary">
                                  {k.keyMask}
                                </span>
                                {k.status === 'active' ? (
                                  <Badge variant="success" size="sm">
                                    启用
                                  </Badge>
                                ) : (
                                  <Badge variant="neutral" size="sm">
                                    停用
                                  </Badge>
                                )}
                              </div>
                              <Button
                                size="sm"
                                variant="ghost"
                                className="text-danger-text hover:bg-danger-soft"
                                onClick={() => setDeleteKeyTarget(k)}
                              >
                                <Trash2 className="h-3 w-3" />
                                删除
                              </Button>
                            </div>
                          ))}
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
              <CardTitle>对外模型总容量表</CardTitle>
              <Badge mono size="sm">
                共 {models.length} 个模型
              </Badge>
            </div>
            <p className="mt-0.5 text-xs text-ink-muted">
              定义网关对外暴露的 modelCode 及其全局并发、RPM/TPM、超时边界与美元单价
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
                <th className="px-4 py-2.5">modelCode / upstreamModel</th>
                <th className="px-4 py-2.5">供应商</th>
                <th className="px-4 py-2.5 text-right">总并发</th>
                <th className="px-4 py-2.5 text-right">总 RPM</th>
                <th className="px-4 py-2.5 text-right">总 TPM</th>
                <th className="px-4 py-2.5 text-right">默认单用户并发</th>
                <th className="px-4 py-2.5 text-right">单价 ($/1M)</th>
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
                    <div className="sb-tabular-mono text-xs font-semibold text-ink">{m.modelCode}</div>
                    <div className="sb-tabular-mono mt-0.5 text-2xs text-ink-muted">{m.upstreamModel}</div>
                  </td>
                  <td className="px-4 py-3 text-xs text-ink">{m.providerName}</td>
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
                    <div title="未命中缓存输入 / 缓存命中输入 / 输出单价（美元 / 1M Tokens）">
                      <div>入 {formatPricePerMillion(m.inputPricePerMillion)} · 出 {formatPricePerMillion(m.outputPricePerMillion)}</div>
                      <div className="mt-0.5 text-accent">缓 {formatPricePerMillion(m.cachedInputPricePerMillion)}</div>
                    </div>
                  </td>
                  <td className="sb-tabular-mono px-4 py-3 text-right text-xs text-ink-secondary">
                    {m.maxExecSeconds}s / {m.maxWaitSeconds}s
                  </td>
                  <td className="px-4 py-3 text-center">
                    <div className="inline-flex flex-col items-center gap-1">
                      {m.status === 'active' ? (
                        <Badge variant="success" size="sm">
                          启用
                        </Badge>
                      ) : (
                        <Badge variant="neutral" size="sm">
                          停用
                        </Badge>
                      )}
                      {providerDisabled && (
                        <Badge variant="warning" size="sm">
                          供应商已停用
                        </Badge>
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
                  <td colSpan={10} className="px-4 py-10 text-center text-sm text-ink-muted">
                    暂无对外模型，点击右上角「+ 新建模型」创建。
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
          description="配置 OpenAI 兼容上游接口地址与取消能力，保存后立即对路由生效"
        >
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void handleSaveProvider();
            }}
            className="space-y-4"
          >
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink" htmlFor="provider-name">
                供应商名称
              </label>
              <Input
                id="provider-name"
                value={providerForm.name}
                placeholder="例如 Anthropic Direct"
                onChange={(e) => setProviderForm((f) => ({ ...f, name: e.target.value }))}
              />
            </div>
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink" htmlFor="provider-base-url">
                Base URL
              </label>
              <Input
                id="provider-base-url"
                mono
                value={providerForm.baseUrl}
                placeholder="https://api.example.com/v1"
                onChange={(e) => setProviderForm((f) => ({ ...f, baseUrl: e.target.value }))}
              />
            </div>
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

      {/* Add Upstream Key Modal */}
      <Dialog
        open={keyModalProvider !== null}
        onOpenChange={(open) => {
          if (!open) {
            setKeyModalProvider(null);
            setNewUpstreamKey('');
            setNewUpstreamKeyName('');
          }
        }}
      >
        <ModalContent
          title="添加上游 Key"
          description={
            keyModalProvider
              ? `目标供应商：${keyModalProvider.name}（密钥保存后仅展示 ****xxxx 掩码）`
              : undefined
          }
        >
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void handleAddProviderKey();
            }}
            className="space-y-4"
          >
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink" htmlFor="upstream-api-key-name">
                账号名称（可选）
              </label>
              <Input
                id="upstream-api-key-name"
                value={newUpstreamKeyName}
                placeholder="例如 openai-prod-acct-1（用于额度大盘 provider_key 拆分）"
                onChange={(e) => setNewUpstreamKeyName(e.target.value)}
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
                value={newUpstreamKey}
                placeholder="sk-..."
                onChange={(e) => setNewUpstreamKey(e.target.value)}
              />
              <p className="text-2xs text-ink-muted">提交后自动加入 Round-Robin 轮询池，列表仅显示尾号掩码。</p>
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
        title="移除上游 Key"
        description={
          deleteKeyTarget
            ? `确认从轮询池中删除上游 Key（${deleteKeyTarget.keyMask}）？移除后该 Key 不再参与上游请求。`
            : ''
        }
        confirmLabel="确认删除"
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
            title={editingModelId === null ? '新建模型（容量与美元单价）' : '编辑模型容量与美元单价'}
            description={
              editingModelId === null
                ? '新建对外模型，配置全局并发、速率上限与 USD/1M 三档单价'
                : `${modelForm.modelCode} · 配置全局并发、RPM/TPM、超时边界与 USD/1M 三档单价`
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
                  对外模型编码 <span className="sb-tabular-mono text-ink-muted">(modelCode)</span>
                </label>
                <Input
                  id="model-code"
                  mono
                  value={modelForm.modelCode}
                  placeholder="例如 claude-sonnet-4"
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
                  placeholder="例如 anthropic/claude-sonnet-4-20250514"
                  onChange={(e) =>
                    setModelForm((f) => (f ? { ...f, upstreamModel: e.target.value } : f))
                  }
                />
              </div>

              <div className="space-y-1.5">
                <label className="block font-medium text-ink">所属供应商</label>
                <Select
                  ariaLabel="所属供应商"
                  value={modelForm.providerId}
                  onValueChange={(v) => setModelForm((f) => (f ? { ...f, providerId: v } : f))}
                  className="w-full"
                  placeholder="请选择供应商"
                  options={providers.map((p) => ({ value: String(p.id), label: p.name }))}
                />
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
                  <p className="text-2xs text-ink-muted">建议 ≤ 总并发一半</p>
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
                <p className={cn('text-2xs', modelForm.maxWaitSeconds < 1 || modelForm.maxWaitSeconds > 600 ? 'text-danger-text' : 'text-ink-muted')}>
                  允许范围：1 ~ 600 秒
                </p>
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
                <p className="text-2xs text-ink-muted">
                  按供应商实际单价填写（最多 6 位小数，全填 0 表示免费模型）。参考：GPT-4.1 $2 / $0.5 / $8、Claude Sonnet 4 $3 / $0.3 / $15。
                </p>
              </div>

              <div className="flex items-center justify-between gap-3 rounded-md border border-border-subtle bg-subtle/60 px-3 py-2.5">
                <div>
                  <div className="font-medium text-ink">模型状态（status）</div>
                  <div className="mt-0.5 text-2xs text-ink-muted">
                    当前：{modelForm.status === 'active' ? '启用（对外可调用）' : '停用（拒绝新请求）'}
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

              <div className="flex items-start gap-2.5 rounded-md border border-warning-border bg-warning-soft px-3 py-2.5 text-xs leading-relaxed text-warning-text">
                <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0 text-warning" aria-hidden="true" />
                <span>下调模型总容量不会改写已有用户组的分配百分比，各组实际可用绝对值将自动重新折算。</span>
              </div>
            </form>
          </DrawerContent>
        )}
      </Dialog>
    </div>
  );
}
