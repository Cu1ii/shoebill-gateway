import * as React from 'react';
import {
  AlertTriangle,
  Pencil,
  Plus,
  SlidersHorizontal,
  Trash2,
} from 'lucide-react';
import { GatewayClientError, gatewayApi } from '@/api/client';
import type { ModelConfig, UpsertGroupModelItem, UserGroup } from '@/api/types';
import { cn } from '@/lib/cn';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardBody, CardFooter, CardHeader, CardTitle } from '@/components/ui/card';
import { ConfirmDialog, Dialog, ModalContent } from '@/components/ui/dialog';
import { Input, InputGroup } from '@/components/ui/input';
import { Select } from '@/components/ui/select';
import { useToast } from '@/components/ui/toast';

const SERIES_BG = [
  'bg-series-1',
  'bg-series-2',
  'bg-series-3',
  'bg-series-4',
  'bg-series-5',
  'bg-series-6',
] as const;

interface DraftAllocation {
  groupId: number;
  groupName: string;
  capacityPercent: number;
  userConcurrencyLimit: number;
  userQueueLimit: number;
}

function formatInt(n: number): string {
  return n.toLocaleString('en-US');
}

function clampInt(value: number, min: number, max: number): number {
  if (!Number.isFinite(value)) return min;
  return Math.min(max, Math.max(min, Math.round(value)));
}

function toDraftList(modelId: number, allocations: Array<{
  groupId: number;
  groupName: string;
  modelId: number;
  capacityPercent: number;
  userConcurrencyLimit: number;
  userQueueLimit: number;
}>): DraftAllocation[] {
  return allocations
    .filter((a) => a.modelId === modelId)
    .map((a) => ({
      groupId: a.groupId,
      groupName: a.groupName,
      capacityPercent: a.capacityPercent,
      userConcurrencyLimit: a.userConcurrencyLimit,
      userQueueLimit: a.userQueueLimit,
    }));
}

export function GroupsPage() {
  const { pushToast } = useToast();

  const [groups, setGroups] = React.useState<UserGroup[]>([]);
  const [models, setModels] = React.useState<ModelConfig[]>([]);
  const [allAllocations, setAllAllocations] = React.useState<
    Awaited<ReturnType<typeof gatewayApi.getGroupModels>>
  >([]);

  const [selectedModelId, setSelectedModelId] = React.useState<string>('none');
  const effectiveModelId =
    selectedModelId !== 'none' && models.some((m) => String(m.id) === selectedModelId)
      ? selectedModelId
      : models[0]
        ? String(models[0].id)
        : 'none';

  const [draft, setDraft] = React.useState<DraftAllocation[]>([]);
  const [baseline, setBaseline] = React.useState<DraftAllocation[]>([]);
  const [allocLoading, setAllocLoading] = React.useState(false);
  const [saving, setSaving] = React.useState(false);
  const [highlightGroupId, setHighlightGroupId] = React.useState<number | null>(null);

  const allocatorRef = React.useRef<HTMLElement | null>(null);

  const [groupModalOpen, setGroupModalOpen] = React.useState(false);
  const [editingGroup, setEditingGroup] = React.useState<UserGroup | null>(null);
  const [formName, setFormName] = React.useState('');
  const [formQueueLimit, setFormQueueLimit] = React.useState<number>(50);
  const [submittingGroup, setSubmittingGroup] = React.useState(false);

  const [deleteTarget, setDeleteTarget] = React.useState<UserGroup | null>(null);
  const [deleting, setDeleting] = React.useState(false);

  const refreshGroupMeta = React.useCallback(async () => {
    const [gList, allAllocs] = await Promise.all([
      gatewayApi.getGroups(),
      gatewayApi.getGroupModels(),
    ]);
    setGroups(gList);
    setAllAllocations(allAllocs);
  }, []);

  React.useEffect(() => {
    void (async () => {
      try {
        const [mList] = await Promise.all([gatewayApi.getModels(), refreshGroupMeta()]);
        setModels(mList);
      } catch (err) {
        if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
        pushToast({
          tone: 'danger',
          title: '加载用户组与模型失败',
          detail: err instanceof Error ? err.message : '请求失败',
        });
      }
    })();
  }, [refreshGroupMeta, pushToast]);

  React.useEffect(() => {
    if (effectiveModelId === 'none') {
      setBaseline([]);
      setDraft([]);
      return;
    }
    const modelId = Number(effectiveModelId);
    let cancelled = false;
    setAllocLoading(true);
    gatewayApi
      .getGroupModels(modelId)
      .then((list) => {
        if (cancelled) return;
        const next = toDraftList(modelId, list);
        setBaseline(next);
        setDraft(next.map((d) => ({ ...d })));
      })
      .catch((err: unknown) => {
        if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
        if (!cancelled) {
          pushToast({
            tone: 'danger',
            title: '加载模型容量分配失败',
            detail: err instanceof Error ? err.message : '请求失败',
          });
        }
      })
      .finally(() => {
        if (!cancelled) setAllocLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [effectiveModelId, pushToast]);

  const selectedModel = models.find((m) => String(m.id) === effectiveModelId);

  const modelProviderMap = React.useMemo(() => {
    const map = new Map<number, string>();
    models.forEach((m) => map.set(m.id, m.providerName));
    return map;
  }, [models]);

  const formatModelLabel = (modelId: number, modelCode: string) => {
    const providerName = modelProviderMap.get(modelId);
    return providerName ? `${providerName} · ${modelCode}` : modelCode;
  };

  const totalPercent = React.useMemo(
    () => draft.reduce((sum, item) => sum + item.capacityPercent, 0),
    [draft],
  );
  const remainingPercent = 100 - totalPercent;
  const isOverAllocated = totalPercent > 100;
  const unallocatedPercent = Math.max(0, remainingPercent);
  const isDirty =
    draft.length !== baseline.length ||
    draft.some((d, i) => {
      const b = baseline[i];
      return (
        !b ||
        b.groupId !== d.groupId ||
        b.capacityPercent !== d.capacityPercent ||
        b.userConcurrencyLimit !== d.userConcurrencyLimit ||
        b.userQueueLimit !== d.userQueueLimit
      );
    });

  const groupSeriesIndex = React.useCallback(
    (groupId: number) => Math.max(0, groups.findIndex((g) => g.id === groupId)) % SERIES_BG.length,
    [groups],
  );

  const updateDraftItem = (groupId: number, patch: Partial<DraftAllocation>) => {
    setDraft((prev) =>
      prev.map((item) => (item.groupId === groupId ? { ...item, ...patch } : item)),
    );
  };

  const handleAddGroup = (group: UserGroup) => {
    if (!selectedModel) return;
    if (draft.some((d) => d.groupId === group.id)) return;
    const defaultPct = Math.max(1, Math.min(10, remainingPercent > 0 ? remainingPercent : 5));
    setDraft((prev) => [
      ...prev,
      {
        groupId: group.id,
        groupName: group.name,
        capacityPercent: defaultPct,
        userConcurrencyLimit: Math.max(1, selectedModel.defaultUserConcurrency || 1),
        userQueueLimit: Math.max(1, group.defaultUserQueueLimit),
      },
    ]);
  };

  const handleRemoveGroup = (groupId: number) => {
    setDraft((prev) => prev.filter((d) => d.groupId !== groupId));
  };

  const handleResetDraft = () => {
    setDraft(baseline.map((b) => ({ ...b })));
  };

  const handleSave = async () => {
    if (!selectedModel || saving) return;
    if (isOverAllocated) {
      pushToast({
        tone: 'danger',
        title: '容量占比总和超过 100% (#400002)',
        detail: `当前已分配 ${totalPercent}%，请调低部分用户组占比至总和 ≤ 100% 后再保存。`,
      });
      return;
    }
    const items: UpsertGroupModelItem[] = draft.map((d) => ({
      groupId: d.groupId,
      capacityPercent: clampInt(d.capacityPercent, 1, 100),
      userConcurrencyLimit: Math.max(1, Math.round(d.userConcurrencyLimit)),
      userQueueLimit: Math.max(1, Math.round(d.userQueueLimit)),
    }));
    setSaving(true);
    try {
      const saved = await gatewayApi.saveModelAllocations(selectedModel.id, items);
      const next = toDraftList(selectedModel.id, saved);
      setBaseline(next);
      setDraft(next.map((b) => ({ ...b })));
      await refreshGroupMeta();
      pushToast({
        tone: 'success',
        title: '容量配置已保存',
        detail: `模型 ${selectedModel.modelCode} 已更新 ${items.length} 个用户组配额，总计 ${totalPercent}%。`,
      });
    } catch (err) {
      if (err instanceof GatewayClientError) {
        if (err.status === 401 || err.status === 503) return;
        pushToast({
          tone: 'danger',
          title:
            err.code === '400002'
              ? '占比总和超限 (#400002)'
              : `保存容量失败 (#${err.code})`,
          detail: err.message,
        });
      } else {
        pushToast({
          tone: 'danger',
          title: '保存容量失败',
          detail: err instanceof Error ? err.message : '请求失败',
        });
      }
    } finally {
      setSaving(false);
    }
  };

  const openCreateModal = () => {
    setEditingGroup(null);
    setFormName('');
    setFormQueueLimit(50);
    setGroupModalOpen(true);
  };

  const openEditModal = (group: UserGroup) => {
    setEditingGroup(group);
    setFormName(group.name);
    setFormQueueLimit(group.defaultUserQueueLimit);
    setGroupModalOpen(true);
  };

  const handleSubmitGroup = async () => {
    if (submittingGroup) return;
    const name = formName.trim();
    const queueLimit = Math.round(formQueueLimit);
    if (!name) {
      pushToast({ tone: 'warning', title: '用户组名称不能为空', detail: '请输入有效的用户组名称。' });
      return;
    }
    if (!Number.isFinite(queueLimit) || queueLimit < 1) {
      pushToast({
        tone: 'warning',
        title: '默认单用户排队上限不合法',
        detail: '排队上限必须为 >= 1 的整数。',
      });
      return;
    }
    setSubmittingGroup(true);
    try {
      if (editingGroup) {
        await gatewayApi.updateGroup(editingGroup.id, {
          name,
          defaultUserQueueLimit: queueLimit,
        });
      } else {
        await gatewayApi.createGroup({ name, defaultUserQueueLimit: queueLimit });
      }
      setGroupModalOpen(false);
      await refreshGroupMeta();
      if (editingGroup) {
        const editingId = editingGroup.id;
        setDraft((prev) =>
          prev.map((d) => (d.groupId === editingId ? { ...d, groupName: name } : d)),
        );
      }
      pushToast({
        tone: 'success',
        title: editingGroup ? '用户组已更新' : '用户组已创建',
        detail: `「${name}」默认单用户排队上限为 ${queueLimit}。`,
      });
    } catch (err) {
      if (err instanceof GatewayClientError) {
        if (err.status === 401 || err.status === 503) return;
        pushToast({
          tone: 'danger',
          title: `保存用户组失败 (#${err.code})`,
          detail: err.message,
        });
      } else {
        pushToast({
          tone: 'danger',
          title: '保存用户组失败',
          detail: err instanceof Error ? err.message : '请求失败',
        });
      }
    } finally {
      setSubmittingGroup(false);
    }
  };

  const handleDeleteGroup = async () => {
    if (!deleteTarget || deleting) return;
    if (deleteTarget.isDefault) {
      pushToast({
        tone: 'warning',
        title: '内置默认组禁止删除',
        detail: '受保护资源（#400005）不可删除。',
      });
      return;
    }
    setDeleting(true);
    try {
      await gatewayApi.deleteGroup(deleteTarget.id);
      const deletedId = deleteTarget.id;
      setDeleteTarget(null);
      await refreshGroupMeta();
      setDraft((prev) => prev.filter((d) => d.groupId !== deletedId));
      setBaseline((prev) => prev.filter((d) => d.groupId !== deletedId));
      pushToast({
        tone: 'success',
        title: '用户组已删除',
        detail: `已删除「${deleteTarget.name}」，其在各模型下的挂载配置已同步清理。`,
      });
    } catch (err) {
      if (err instanceof GatewayClientError) {
        if (err.status === 401 || err.status === 503) return;
        pushToast({
          tone: 'danger',
          title: `删除失败 (#${err.code})`,
          detail: err.message,
        });
      } else {
        pushToast({
          tone: 'danger',
          title: '删除失败',
          detail: err instanceof Error ? err.message : '请求失败',
        });
      }
    } finally {
      setDeleting(false);
    }
  };

  const handleLocateCapacity = (group: UserGroup) => {
    const mounted = allAllocations.filter((a) => a.groupId === group.id);
    const targetModelId = mounted[0]?.modelId ?? models[0]?.id;
    if (targetModelId) setSelectedModelId(String(targetModelId));
    setHighlightGroupId(group.id);
    allocatorRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  };

  const unmountedGroups = groups.filter((g) => !draft.some((d) => d.groupId === g.id));

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-[20px] font-semibold tracking-tight text-ink">用户组与容量</h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            按「用户组 × 模型」配置百分比硬隔离容量，各组互不借用
          </p>
        </div>
        <Button variant="primary" onClick={openCreateModal}>
          <Plus className="h-4 w-4" />
          <span>新建用户组</span>
        </Button>
      </div>

      <Card className="overflow-hidden">
        <CardHeader>
          <div className="flex flex-wrap items-center gap-2">
            <CardTitle>用户组概览</CardTitle>
            <Badge mono size="sm">
              {groups.length} 个组
            </Badge>
          </div>
          <span className="text-xs text-ink-muted">点击「配置容量」可在下方分配器中快速定位</span>
        </CardHeader>

        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left text-[13px]">
            <thead>
              <tr className="border-b border-border bg-subtle/70 text-xs font-medium text-ink-secondary">
                <th className="w-[220px] px-5 py-2.5">用户组名称</th>
                <th className="w-[100px] px-4 py-2.5">成员数</th>
                <th className="px-4 py-2.5">已挂载模型及容量占比</th>
                <th className="w-[170px] px-4 py-2.5 text-right">默认单用户排队上限</th>
                <th className="w-[210px] px-5 py-2.5 text-right">操作</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border-subtle">
              {groups.map((g, idx) => {
                const groupModels = allAllocations.filter((a) => a.groupId === g.id);
                return (
                  <tr key={g.id} className="transition-colors hover:bg-hover/50">
                    <td className="px-5 py-3.5 font-medium text-ink">
                      <div className="flex flex-wrap items-center gap-2">
                        <span
                          className={cn(
                            'h-2 w-2 shrink-0 rounded-full',
                            SERIES_BG[idx % SERIES_BG.length],
                          )}
                        />
                        <span>{g.name}</span>
                        {g.groupCode && (
                          <Badge size="sm" variant="neutral" mono>
                            {g.groupCode}
                          </Badge>
                        )}
                        {g.isDefault && (
                          <Badge size="sm" variant="default" mono>
                            默认组 · 禁删
                          </Badge>
                        )}
                      </div>
                    </td>
                    <td className="sb-tabular-mono px-4 py-3.5 text-ink-secondary">
                      {g.memberCount} 人
                    </td>
                    <td className="px-4 py-3.5">
                      {groupModels.length > 0 ? (
                        <div className="flex flex-wrap items-center gap-1.5">
                          {groupModels.map((gm) => (
                            <span
                              key={`${gm.modelId}-${gm.groupId}`}
                              title={formatModelLabel(gm.modelId, gm.modelCode)}
                              className="sb-tabular-mono inline-flex items-center rounded-xs border border-border bg-subtle px-2 py-0.5 text-xs text-ink"
                            >
                              {formatModelLabel(gm.modelId, gm.modelCode)}
                              <span className="ml-1 font-semibold text-accent">
                                ({gm.capacityPercent}%)
                              </span>
                            </span>
                          ))}
                        </div>
                      ) : (
                        <span className="text-xs text-ink-muted">尚未挂载任何模型</span>
                      )}
                    </td>
                    <td className="sb-tabular-mono px-4 py-3.5 text-right text-ink">
                      {g.defaultUserQueueLimit}
                    </td>
                    <td className="px-5 py-3.5 text-right">
                      <div className="inline-flex items-center gap-1.5">
                        <Button size="sm" variant="ghost" onClick={() => handleLocateCapacity(g)}>
                          <SlidersHorizontal className="h-3.5 w-3.5" />
                          <span>配置容量</span>
                        </Button>
                        <Button size="sm" variant="ghost" onClick={() => openEditModal(g)}>
                          <Pencil className="h-3.5 w-3.5" />
                          <span>编辑</span>
                        </Button>
                        {g.isDefault ? (
                          <Button
                            size="sm"
                            variant="ghost"
                            disabled
                            title="内置默认组禁止删除"
                            aria-label={`${g.name} 为内置默认组，禁止删除`}
                          >
                            <Trash2 className="h-3.5 w-3.5" />
                            <span>删除</span>
                          </Button>
                        ) : (
                          <Button
                            size="sm"
                            variant="ghost"
                            className="text-danger hover:bg-danger-soft hover:text-danger-text"
                            onClick={() => setDeleteTarget(g)}
                          >
                            <Trash2 className="h-3.5 w-3.5" />
                            <span>删除</span>
                          </Button>
                        )}
                      </div>
                    </td>
                  </tr>
                );
              })}
              {groups.length === 0 && (
                <tr>
                  <td colSpan={5} className="px-4 py-10 text-center text-sm text-ink-muted">
                    暂无用户组数据
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </Card>

      <section ref={allocatorRef} className="scroll-mt-20">
        <Card className="overflow-hidden">
          <CardHeader className="py-4">
            <div className="flex flex-wrap items-center gap-3">
              <CardTitle>模型容量硬隔离分配器</CardTitle>
              <span className="hidden h-4 w-px bg-border sm:block" />
              <Select
                ariaLabel="选择要配置容量的模型"
                value={effectiveModelId}
                onValueChange={setSelectedModelId}
                disabled={models.length === 0}
                className="min-w-[260px]"
                options={
                  models.length > 0
                    ? models.map((m) => ({
                        value: String(m.id),
                        label: `${m.modelCode} (${m.providerName})`,
                      }))
                    : [{ value: 'none', label: '暂无可用模型', disabled: true }]
                }
              />
              {allocLoading && <span className="text-xs text-ink-muted">正在加载分配…</span>}
            </div>

            {selectedModel && (
              <div className="flex flex-wrap items-center gap-2 text-xs">
                <span className="sb-tabular-mono rounded-md border border-accent-border bg-accent-soft px-2.5 py-1 font-medium text-accent">
                  {formatModelLabel(selectedModel.id, selectedModel.modelCode)}
                </span>
                <span className="sb-tabular-mono rounded-md border border-border bg-subtle px-2.5 py-1 text-ink">
                  总并发 <strong className="font-semibold">{selectedModel.totalConcurrency}</strong>
                </span>
                <span className="sb-tabular-mono rounded-md border border-border bg-subtle px-2.5 py-1 text-ink">
                  总 RPM{' '}
                  <strong className="font-semibold">
                    {selectedModel.totalRpm === null ? '不限' : formatInt(selectedModel.totalRpm)}
                  </strong>
                </span>
                <span className="sb-tabular-mono rounded-md border border-border bg-subtle px-2.5 py-1 text-ink">
                  总 TPM{' '}
                  <strong className="font-semibold">
                    {selectedModel.totalTpm === null ? '不限' : formatInt(selectedModel.totalTpm)}
                  </strong>
                </span>
              </div>
            )}
          </CardHeader>

          <div className="space-y-3 border-b border-border bg-subtle/40 px-5 py-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="text-xs font-medium text-ink-secondary">全局容量分配视图</span>
              <span
                className={cn(
                  'sb-tabular-mono text-xs font-semibold',
                  isOverAllocated ? 'text-danger-text' : 'text-ink',
                )}
              >
                总计 {totalPercent}% / 剩余 {remainingPercent}%
              </span>
            </div>

            <div
              className="flex h-5 w-full overflow-hidden rounded-xs border border-border bg-surface"
              role="img"
              aria-label={`已分配容量 ${totalPercent}%，剩余 ${remainingPercent}%`}
            >
              {draft.map((item) => (
                <div
                  key={item.groupId}
                  title={`${item.groupName} ${item.capacityPercent}%`}
                  className={cn(
                    'h-full shrink-0 transition-all duration-150',
                    SERIES_BG[groupSeriesIndex(item.groupId)],
                  )}
                  style={{ width: `${Math.min(100, Math.max(0, item.capacityPercent))}%` }}
                />
              ))}
              <div
                title={`未分配余量 ${unallocatedPercent}%`}
                className="bg-hatch-unalloc h-full shrink-0 transition-all duration-150"
                style={{ width: `${unallocatedPercent}%` }}
              />
            </div>

            {isOverAllocated && (
              <div
                role="alert"
                className="flex items-start gap-2 rounded-md border border-danger-border bg-danger-soft px-3 py-2 text-xs text-danger-text"
              >
                <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-danger" aria-hidden="true" />
                <span>
                  <strong>容量超配危险告警：</strong>当前用户组占比总和为{' '}
                  <span className="sb-tabular-mono font-semibold">{totalPercent}%</span>
                  ，超出 100% 上限{' '}
                  <span className="sb-tabular-mono font-semibold">{totalPercent - 100}%</span>
                  。后端硬隔离校验将拒绝保存（错误码 400002），请调低占比或移除部分挂载组。
                </span>
              </div>
            )}

            <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-xs text-ink-secondary">
              {draft.map((item) => (
                <span key={item.groupId} className="inline-flex items-center gap-1.5">
                  <span
                    className={cn(
                      'h-2.5 w-2.5 rounded-xs',
                      SERIES_BG[groupSeriesIndex(item.groupId)],
                    )}
                  />
                  <span>{item.groupName}</span>
                  <span className="sb-tabular-mono font-medium text-ink">
                    {item.capacityPercent}%
                  </span>
                </span>
              ))}
              <span className="inline-flex items-center gap-1.5">
                <span className="bg-hatch-unalloc h-2.5 w-2.5 rounded-xs border border-border" />
                <span>未分配余量</span>
                <span className="sb-tabular-mono font-medium text-ink">{unallocatedPercent}%</span>
              </span>
            </div>
          </div>

          <CardBody flush>
            <div className="overflow-x-auto">
              <table className="w-full border-collapse text-left text-[13px]">
                <thead>
                  <tr className="border-b border-border bg-subtle/70 text-xs font-medium text-ink-secondary">
                    <th className="w-[190px] px-5 py-2.5">用户组</th>
                    <th className="w-[270px] px-4 py-2.5">容量占比 (1~100%)</th>
                    <th className="w-[145px] px-4 py-2.5">单用户并发上限</th>
                    <th className="w-[145px] px-4 py-2.5">单用户排队上限</th>
                    <th className="px-4 py-2.5">实时折算容量 (只读)</th>
                    <th className="w-[110px] px-5 py-2.5 text-right">操作</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-border-subtle">
                  {draft.map((item) => {
                    if (!selectedModel) return null;
                    const conc = Math.ceil(
                      (selectedModel.totalConcurrency * item.capacityPercent) / 100,
                    );
                    const rpm =
                      selectedModel.totalRpm === null
                        ? null
                        : Math.floor((selectedModel.totalRpm * item.capacityPercent) / 100);
                    const tpm =
                      selectedModel.totalTpm === null
                        ? null
                        : Math.floor((selectedModel.totalTpm * item.capacityPercent) / 100);

                    return (
                      <tr
                        key={item.groupId}
                        className={cn(
                          'transition-colors hover:bg-hover/40',
                          highlightGroupId === item.groupId && 'bg-accent-soft/40',
                        )}
                      >
                        <td className="px-5 py-3 font-medium text-ink">
                          <div className="flex items-center gap-2">
                            <span
                              className={cn(
                                'h-2.5 w-2.5 shrink-0 rounded-xs',
                                SERIES_BG[groupSeriesIndex(item.groupId)],
                              )}
                            />
                            <span>{item.groupName}</span>
                          </div>
                        </td>
                        <td className="px-4 py-3">
                          <div className="flex items-center gap-3">
                            <input
                              type="range"
                              min={1}
                              max={100}
                              value={item.capacityPercent}
                              aria-label={`${item.groupName} 容量占比滑块`}
                              onChange={(e) =>
                                updateDraftItem(item.groupId, {
                                  capacityPercent: clampInt(Number(e.target.value), 1, 100),
                                })
                              }
                              className="accent-accent h-1.5 w-full cursor-pointer rounded-pill bg-subtle"
                            />
                            <div className="w-[88px] shrink-0">
                              <InputGroup
                                value={item.capacityPercent}
                                min={1}
                                max={100}
                                unit="%"
                                onChange={(v) =>
                                  updateDraftItem(item.groupId, {
                                    capacityPercent: clampInt(v ?? 1, 1, 100),
                                  })
                                }
                              />
                            </div>
                          </div>
                        </td>
                        <td className="px-4 py-3">
                          <Input
                            type="number"
                            min={1}
                            mono
                            aria-label={`${item.groupName} 单用户并发上限`}
                            value={item.userConcurrencyLimit}
                            onChange={(e) =>
                              updateDraftItem(item.groupId, {
                                userConcurrencyLimit: Math.max(1, Number(e.target.value) || 1),
                              })
                            }
                            onBlur={() =>
                              updateDraftItem(item.groupId, {
                                userConcurrencyLimit: Math.max(
                                  1,
                                  Math.round(item.userConcurrencyLimit),
                                ),
                              })
                            }
                            className="w-24 text-right"
                          />
                        </td>
                        <td className="px-4 py-3">
                          <Input
                            type="number"
                            min={1}
                            mono
                            aria-label={`${item.groupName} 单用户排队上限`}
                            value={item.userQueueLimit}
                            onChange={(e) =>
                              updateDraftItem(item.groupId, {
                                userQueueLimit: Math.max(1, Number(e.target.value) || 1),
                              })
                            }
                            onBlur={() =>
                              updateDraftItem(item.groupId, {
                                userQueueLimit: Math.max(1, Math.round(item.userQueueLimit)),
                              })
                            }
                            className="w-24 text-right"
                          />
                        </td>
                        <td className="px-4 py-3">
                          <div className="flex flex-wrap items-center gap-1.5">
                            <span className="sb-tabular-mono rounded-xs border border-border bg-subtle px-2 py-0.5 text-xs text-ink">
                              并发 <strong className="font-semibold">{conc}</strong>
                            </span>
                            <span className="sb-tabular-mono rounded-xs border border-border bg-subtle px-2 py-0.5 text-xs text-ink">
                              RPM <strong className="font-semibold">{rpm === null ? '不限' : formatInt(rpm)}</strong>
                            </span>
                            <span className="sb-tabular-mono rounded-xs border border-border bg-subtle px-2 py-0.5 text-xs text-ink">
                              TPM <strong className="font-semibold">{tpm === null ? '不限' : formatInt(tpm)}</strong>
                            </span>
                          </div>
                        </td>
                        <td className="px-5 py-3 text-right">
                          <Button
                            size="sm"
                            variant="ghost"
                            className="text-danger hover:bg-danger-soft hover:text-danger-text"
                            onClick={() => handleRemoveGroup(item.groupId)}
                          >
                            移除
                          </Button>
                        </td>
                      </tr>
                    );
                  })}

                  {unmountedGroups.map((g) => (
                    <tr
                      key={`unmounted-${g.id}`}
                      className={cn(
                        'bg-subtle/30 text-ink-secondary',
                        highlightGroupId === g.id && 'bg-accent-soft/30',
                      )}
                    >
                      <td className="px-5 py-3 font-medium">
                        <div className="flex items-center gap-2">
                          <span className="h-2.5 w-2.5 shrink-0 rounded-xs bg-neutral" />
                          <span>{g.name}</span>
                        </div>
                      </td>
                      <td className="px-4 py-3">
                        <div className="flex items-center gap-3 opacity-60">
                          <input
                            type="range"
                            min={1}
                            max={100}
                            value={1}
                            disabled
                            aria-label={`${g.name} 未挂载，不可调整占比`}
                            className="h-1.5 w-full cursor-not-allowed rounded-pill bg-subtle"
                          />
                          <div className="w-[88px] shrink-0">
                            <Input value="0" disabled mono className="text-right" />
                          </div>
                        </div>
                      </td>
                      <td className="px-4 py-3">
                        <Input value="" readOnly placeholder="—" disabled mono className="w-24 text-right" />
                      </td>
                      <td className="px-4 py-3">
                        <Input value="" readOnly placeholder="—" disabled mono className="w-24 text-right" />
                      </td>
                      <td className="px-4 py-3">
                        <span className="sb-tabular-mono inline-block rounded-xs border border-border bg-subtle px-2.5 py-1 text-xs text-ink-secondary">
                          未挂载 · 请求返回 403 model_forbidden
                        </span>
                      </td>
                      <td className="px-5 py-3 text-right">
                        <Button
                          size="sm"
                          variant="secondary"
                          disabled={!selectedModel}
                          onClick={() => handleAddGroup(g)}
                        >
                          <Plus className="h-3.5 w-3.5" />
                          <span>添加</span>
                        </Button>
                      </td>
                    </tr>
                  ))}

                  {draft.length === 0 && unmountedGroups.length === 0 && (
                    <tr>
                      <td colSpan={6} className="px-4 py-10 text-center text-sm text-ink-muted">
                        暂无用户组可分配
                      </td>
                    </tr>
                  )}
                </tbody>
              </table>
            </div>
          </CardBody>

          <div className="border-t border-border bg-subtle/60 px-5 py-2.5 text-xs leading-relaxed text-ink-secondary">
            折算规则：<span className="sb-tabular-mono">组并发 = ceil(总并发 × 占比 / 100)</span>；
            <span className="sb-tabular-mono">组 RPM/TPM = floor(总量 × 占比 / 100)</span>
            （模型总量为不限时显示「不限」）。硬隔离配额互不借用，保存时后端最终校验占比总和 ≤ 100%。
          </div>

          <CardFooter className="justify-end bg-surface">
            <span className="mr-auto text-xs text-ink-muted">
              {isDirty ? '存在未保存的容量修改' : '当前配置与已保存版本一致'}
            </span>
            <Button variant="secondary" onClick={handleResetDraft} disabled={saving || !isDirty}>
              还原变更
            </Button>
            <Button
              variant="primary"
              loading={saving}
              disabled={!selectedModel || isOverAllocated}
              onClick={() => void handleSave()}
              title={isOverAllocated ? '占比总和超过 100%，无法保存' : undefined}
            >
              保存容量配置
            </Button>
          </CardFooter>
        </Card>
      </section>

      <Dialog open={groupModalOpen} onOpenChange={setGroupModalOpen}>
        <ModalContent
          title={editingGroup ? '编辑用户组' : '新建用户组'}
          description="配置用户组基础信息与新成员加入该组时的默认排队上限。模型挂载与占比请在下方分配器中维护。"
          className="max-w-[460px]"
        >
          <form
            className="space-y-4"
            onSubmit={(e) => {
              e.preventDefault();
              void handleSubmitGroup();
            }}
          >
            <div className="space-y-1.5">
              <label htmlFor="group-name-input" className="block text-xs font-medium text-ink">
                用户组名称
              </label>
              <Input
                id="group-name-input"
                value={formName}
                onChange={(e) => setFormName(e.target.value)}
                placeholder="例如：研发核心组"
                maxLength={64}
              />
            </div>
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink">默认单用户排队上限</label>
              <InputGroup
                value={formQueueLimit}
                min={1}
                max={100000}
                unit="个排队请求"
                onChange={(v) => setFormQueueLimit(Math.max(1, Math.round(v ?? 1)))}
              />
            </div>
            {editingGroup?.isDefault && (
              <p className="rounded-md border border-border bg-subtle px-3 py-2 text-xs text-ink-secondary">
                当前为内置默认组：可修改名称与默认排队上限，但禁止删除。
              </p>
            )}
            <div className="flex justify-end gap-2 pt-2">
              <Button variant="secondary" onClick={() => setGroupModalOpen(false)}>
                取消
              </Button>
              <Button type="submit" variant="primary" loading={submittingGroup}>
                {editingGroup ? '保存修改' : '创建用户组'}
              </Button>
            </div>
          </form>
        </ModalContent>
      </Dialog>

      <ConfirmDialog
        open={deleteTarget !== null}
        onOpenChange={(open) => {
          if (!open && !deleting) setDeleteTarget(null);
        }}
        title={`删除用户组「${deleteTarget?.name ?? ''}」`}
        description="删除后该用户组及其全部模型容量挂载关系将被移除。若组下仍有关联用户，后端将返回受保护错误（#400005）并拒绝删除。此操作不可撤销。"
        confirmLabel="确认删除"
        danger
        loading={deleting}
        onConfirm={handleDeleteGroup}
      />
    </div>
  );
}
