import * as React from 'react';
import {
  AlertTriangle,
  ChevronDown,
  ChevronRight,
  Copy,
  Info,
  Search,
} from 'lucide-react';
import { GatewayClientError, gatewayApi } from '@/api/client';
import type { ApiKeyItem, QuotaPeriod, ResourceStatus, UserGroup, UserItem } from '@/api/types';
import { cn } from '@/lib/cn';
import { formatUsd, hasAtMostDecimals } from '@/lib/format';
import { Badge, StatusDot } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardHeader, CardTitle } from '@/components/ui/card';
import { ConfirmDialog, Dialog, ModalContent } from '@/components/ui/dialog';
import { Input, InputGroup } from '@/components/ui/input';
import { Select } from '@/components/ui/select';
import { Switch } from '@/components/ui/switch';
import { useToast } from '@/components/ui/toast';
import { QuotaMeter } from '@/components/domain/QuotaMeter';

interface UserFormState {
  username: string;
  groupId: string;
  status: ResourceStatus;
  quotaPeriod: QuotaPeriod;
  quotaLimit: number | null;
  resetWindow: boolean;
}

interface SecretKeyResult {
  plainKey: string;
  username: string;
  groupName: string;
}

function formatError(err: unknown): { code: string; message: string } {
  if (err instanceof GatewayClientError) return { code: err.code, message: err.message };
  return { code: 'unknown', message: err instanceof Error ? err.message : '请求失败，请稍后重试' };
}

export function UsersKeysPage() {
  const { pushToast } = useToast();

  const [users, setUsers] = React.useState<UserItem[]>([]);
  const [groups, setGroups] = React.useState<UserGroup[]>([]);
  const [loading, setLoading] = React.useState(true);
  const [selectedGroupId, setSelectedGroupId] = React.useState<string>('all');
  const [keyword, setKeyword] = React.useState('');
  const [expandedUserIds, setExpandedUserIds] = React.useState<Set<number>>(new Set());
  const initializedExpandRef = React.useRef(false);

  // Create / edit user modal
  const [userModalOpen, setUserModalOpen] = React.useState(false);
  const [editingUser, setEditingUser] = React.useState<UserItem | null>(null);
  const [userForm, setUserForm] = React.useState<UserFormState>({
    username: '',
    groupId: '',
    status: 'active',
    quotaPeriod: '5h',
    quotaLimit: 1,
    resetWindow: false,
  });
  const [savingUser, setSavingUser] = React.useState(false);

  // Reset quota window confirm
  const [resetUserTarget, setResetUserTarget] = React.useState<UserItem | null>(null);
  const [resettingWindow, setResettingWindow] = React.useState(false);

  // Issue Key modal
  const [issueUserTarget, setIssueUserTarget] = React.useState<UserItem | null>(null);
  const [issueKeyName, setIssueKeyName] = React.useState('');
  const [issuingKey, setIssuingKey] = React.useState(false);

  // One-time plaintext SecretBox modal
  const [secretModalOpen, setSecretModalOpen] = React.useState(false);
  const [secretResult, setSecretResult] = React.useState<SecretKeyResult | null>(null);
  const [copied, setCopied] = React.useState(false);

  // Key toggle / delete
  const [togglingKeyId, setTogglingKeyId] = React.useState<number | null>(null);
  const [deleteKeyTarget, setDeleteKeyTarget] = React.useState<{ user: UserItem; key: ApiKeyItem } | null>(null);
  const [deletingKey, setDeletingKey] = React.useState(false);

  const loadUsers = React.useCallback(async (silent = false) => {
    if (!silent) setLoading(true);
    try {
      const list = await gatewayApi.getUsers();
      setUsers(list);
      if (!initializedExpandRef.current && list.length > 0) {
        initializedExpandRef.current = true;
        setExpandedUserIds(new Set([list[0].id]));
      }
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `加载用户失败 (${info.code})`, detail: info.message });
    } finally {
      setLoading(false);
    }
  }, [pushToast]);

  const loadGroups = React.useCallback(async () => {
    try {
      const list = await gatewayApi.getGroups();
      setGroups(list);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `加载用户组失败 (${info.code})`, detail: info.message });
    }
  }, [pushToast]);

  React.useEffect(() => {
    void loadUsers();
    void loadGroups();
  }, [loadUsers, loadGroups]);

  const filteredUsers = React.useMemo(() => {
    const kw = keyword.trim().toLowerCase();
    return users.filter((u) => {
      if (selectedGroupId !== 'all' && u.groupId !== Number(selectedGroupId)) return false;
      if (kw) {
        const matchName = u.username.toLowerCase().includes(kw);
        const matchUid = String(u.id).includes(kw) || `uid_${u.id}`.includes(kw);
        if (!matchName && !matchUid) return false;
      }
      return true;
    });
  }, [users, selectedGroupId, keyword]);

  const toggleExpand = (userId: number) => {
    setExpandedUserIds((prev) => {
      const next = new Set(prev);
      if (next.has(userId)) next.delete(userId);
      else next.add(userId);
      return next;
    });
  };

  const openCreateUser = () => {
    const defaultGroup = groups.find((g) => g.isDefault) ?? groups[0];
    setEditingUser(null);
    setUserForm({
      username: '',
      groupId: defaultGroup ? String(defaultGroup.id) : '',
      status: 'active',
      quotaPeriod: '5h',
      quotaLimit: 1,
      resetWindow: false,
    });
    setUserModalOpen(true);
  };

  const openEditUser = (u: UserItem) => {
    setEditingUser(u);
    setUserForm({
      username: u.username,
      groupId: String(u.groupId),
      status: u.status,
      quotaPeriod: u.quotaPeriod,
      quotaLimit: u.quotaLimit,
      resetWindow: false,
    });
    setUserModalOpen(true);
  };

  const handleSaveUser = async () => {
    if (!editingUser && !userForm.username.trim()) {
      pushToast({ tone: 'warning', title: '参数校验失败', detail: '用户名不能为空' });
      return;
    }
    if (!userForm.groupId || Number(userForm.groupId) <= 0) {
      pushToast({ tone: 'warning', title: '参数校验失败', detail: '请选择所属用户组' });
      return;
    }
    if (
      userForm.quotaLimit !== null &&
      (!Number.isFinite(userForm.quotaLimit) ||
        userForm.quotaLimit < 0.000001 ||
        userForm.quotaLimit > 1_000_000_000 ||
        !hasAtMostDecimals(userForm.quotaLimit, 6))
    ) {
      pushToast({
        tone: 'warning',
        title: '参数校验失败',
        detail: '美元额度上限须在 0.000001 ~ 1,000,000,000 USD 之间（最多 6 位小数）或设为不限',
      });
      return;
    }
    const groupId = Number(userForm.groupId);
    setSavingUser(true);
    try {
      if (editingUser) {
        await gatewayApi.updateUser(editingUser.id, {
          groupId,
          status: userForm.status,
          quotaPeriod: userForm.quotaPeriod,
          quotaLimit: userForm.quotaLimit,
          resetWindow: userForm.resetWindow || undefined,
        });
        pushToast({
          tone: 'success',
          title: `用户「${editingUser.username}」额度配置已更新`,
          detail: userForm.resetWindow ? '已同时重置当前窗口已用额度' : undefined,
        });
      } else {
        const created = await gatewayApi.createUser({
          username: userForm.username.trim(),
          groupId,
          quotaPeriod: userForm.quotaPeriod,
          quotaLimit: userForm.quotaLimit,
        });
        if (userForm.status !== 'active') {
          await gatewayApi.updateUser(created.id, {
            groupId,
            status: userForm.status,
            quotaPeriod: userForm.quotaPeriod,
            quotaLimit: userForm.quotaLimit,
          });
        }
        pushToast({ tone: 'success', title: `用户「${created.username}」已创建` });
        setExpandedUserIds((prev) => new Set(prev).add(created.id));
      }
      setUserModalOpen(false);
      await loadUsers(true);
      void loadGroups();
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `保存用户失败 (${info.code})`, detail: info.message });
    } finally {
      setSavingUser(false);
    }
  };

  const handleResetWindow = async () => {
    if (!resetUserTarget) return;
    setResettingWindow(true);
    try {
      await gatewayApi.updateUser(resetUserTarget.id, {
        groupId: resetUserTarget.groupId,
        status: resetUserTarget.status,
        quotaPeriod: resetUserTarget.quotaPeriod,
        quotaLimit: resetUserTarget.quotaLimit,
        resetWindow: true,
      });
      pushToast({
        tone: 'success',
        title: `已重置「${resetUserTarget.username}」当前额度窗口`,
        detail: '当前窗口已花费金额已清零并重新计算重置时间',
      });
      setResetUserTarget(null);
      await loadUsers(true);
    } catch (err) {
      setResetUserTarget(null);
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `重置窗口失败 (${info.code})`, detail: info.message });
    } finally {
      setResettingWindow(false);
    }
  };

  const openIssueKey = (u: UserItem) => {
    setIssueUserTarget(u);
    setIssueKeyName('');
  };

  const handleIssueKey = async () => {
    if (!issueUserTarget) return;
    const trimmed = issueKeyName.trim();
    if (!trimmed) {
      pushToast({ tone: 'warning', title: '请输入 Key 名称' });
      return;
    }
    setIssuingKey(true);
    try {
      const res = await gatewayApi.createApiKey(issueUserTarget.id, trimmed);
      setIssueUserTarget(null);
      setIssueKeyName('');
      setCopied(false);
      setSecretResult({
        plainKey: res.plainKey,
        username: issueUserTarget.username,
        groupName: issueUserTarget.groupName,
      });
      setExpandedUserIds((prev) => new Set(prev).add(issueUserTarget.id));
      setSecretModalOpen(true);
      await loadUsers(true);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `签发 Key 失败 (${info.code})`, detail: info.message });
    } finally {
      setIssuingKey(false);
    }
  };

  const closeSecretModal = () => {
    setSecretModalOpen(false);
    setSecretResult(null);
    setCopied(false);
  };

  const handleCopySecret = async () => {
    if (!secretResult) return;
    try {
      await navigator.clipboard.writeText(secretResult.plainKey);
      setCopied(true);
      pushToast({
        tone: 'success',
        title: '已复制网关 Key',
        detail: '完整明文已写入剪贴板，请妥善保管',
      });
      window.setTimeout(() => setCopied(false), 2000);
    } catch {
      pushToast({
        tone: 'warning',
        title: '自动复制失败',
        detail: '请手动选中明文框中的 Key 复制',
      });
    }
  };

  const handleToggleApiKey = async (key: ApiKeyItem) => {
    const next: 'active' | 'disabled' = key.status === 'active' ? 'disabled' : 'active';
    setTogglingKeyId(key.id);
    try {
      await gatewayApi.updateApiKeyStatus(key.id, next);
      pushToast({
        tone: 'success',
        title: `Key「${key.name}」已${next === 'active' ? '启用' : '停用'}`,
      });
      await loadUsers(true);
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `更新 Key 状态失败 (${info.code})`, detail: info.message });
    } finally {
      setTogglingKeyId(null);
    }
  };

  const handleDeleteApiKey = async () => {
    if (!deleteKeyTarget) return;
    setDeletingKey(true);
    try {
      await gatewayApi.deleteApiKey(deleteKeyTarget.key.id);
      pushToast({ tone: 'success', title: `Key「${deleteKeyTarget.key.name}」已删除` });
      setDeleteKeyTarget(null);
      await loadUsers(true);
    } catch (err) {
      setDeleteKeyTarget(null);
      if (err instanceof GatewayClientError && (err.status === 401 || err.status === 503)) return;
      const info = formatError(err);
      pushToast({ tone: 'danger', title: `删除 Key 失败 (${info.code})`, detail: info.message });
    } finally {
      setDeletingKey(false);
    }
  };

  return (
    <div className="space-y-4">
      <section className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-[20px] font-semibold tracking-tight text-ink">用户 / Key / 额度</h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            管理内部用户所属组、固定窗口美元花费额度池（基准 $1.00）与网关 API Key
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <Select
            size="sm"
            ariaLabel="按所属用户组筛选"
            value={selectedGroupId}
            onValueChange={setSelectedGroupId}
            className="min-w-[140px]"
            options={[
              { value: 'all', label: '全部用户组' },
              ...groups.map((g) => ({ value: String(g.id), label: g.name })),
            ]}
          />
          <div className="relative">
            <Search
              className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-ink-muted"
              aria-hidden="true"
            />
            <Input
              aria-label="搜索用户名或 UID"
              value={keyword}
              onChange={(e) => setKeyword(e.target.value)}
              placeholder="搜索用户名 / UID..."
              className="h-[26px] w-[190px] pl-8 text-xs"
            />
          </div>
          <Button variant="primary" size="md" onClick={openCreateUser}>
            + 新建用户
          </Button>
        </div>
      </section>

      <div className="flex items-start gap-3 rounded-lg border border-quota-border bg-quota-soft/60 px-4 py-3 text-quota-text">
        <Info className="mt-0.5 h-4 w-4 shrink-0 text-quota" aria-hidden="true" />
        <p className="text-xs leading-relaxed">
          额度独立于限流：美元花费额度按用户维度全模型共享固定窗口池（基准{' '}
          <span className="sb-tabular-mono font-medium">$1.00</span>，周期{' '}
          <span className="sb-tabular-mono font-medium">5h / 1w / 1m</span>
          ），请求前仅校验剩余额度 &gt; $0，结束后按模型供应商单价扣减实际花费；耗尽后直接返回{' '}
          <span className="sb-tabular-mono font-semibold">403 insufficient_quota</span>
          ，不进入排队，不计入触发限流与成功率分母。Key 权限继承所属用户组。
        </p>
      </div>

      <Card className="overflow-hidden">
        <CardHeader>
          <div className="flex flex-wrap items-center gap-2">
            <CardTitle>用户额度与密钥列表</CardTitle>
            <Badge mono size="sm">
              {filteredUsers.length} / {users.length} 位用户
            </Badge>
          </div>
          <span className="sb-tabular-mono text-2xs text-ink-muted">GET /admin/api/users</span>
        </CardHeader>

        <div className="overflow-x-auto">
          <table className="w-full border-collapse text-left">
            <thead>
              <tr className="border-b border-border bg-subtle/70 text-2xs font-medium text-ink-secondary">
                <th className="w-10 py-2.5 pl-4 pr-2" />
                <th className="px-3 py-2.5">用户 / UID</th>
                <th className="px-3 py-2.5">所属用户组</th>
                <th className="px-3 py-2.5">状态</th>
                <th className="px-3 py-2.5">额度周期</th>
                <th className="min-w-[270px] px-3 py-2.5">美元额度池 (USD)</th>
                <th className="px-3 py-2.5 text-right">Key 数</th>
                <th className="px-4 py-2.5 text-right">操作</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-border-subtle text-sm">
              {filteredUsers.map((u) => {
                const isExpanded = expandedUserIds.has(u.id);
                const activeKeysCount = u.keys.filter((k) => k.status !== 'deleted').length;
                return (
                  <React.Fragment key={u.id}>
                    <tr
                      className={cn(
                        'transition-colors hover:bg-hover/40',
                        isExpanded && 'bg-subtle/40',
                      )}
                    >
                      <td className="py-3 pl-4 pr-2 text-ink-muted">
                        <button
                          type="button"
                          onClick={() => toggleExpand(u.id)}
                          aria-label={isExpanded ? `收起 ${u.username} 的 Key 列表` : `展开 ${u.username} 的 Key 列表`}
                          aria-expanded={isExpanded}
                          className="cursor-pointer rounded p-0.5 hover:bg-hover hover:text-ink"
                        >
                          {isExpanded ? (
                            <ChevronDown className="h-4 w-4" />
                          ) : (
                            <ChevronRight className="h-4 w-4" />
                          )}
                        </button>
                      </td>
                      <td className="px-3 py-3">
                        <div className="font-medium text-ink">{u.username}</div>
                        <div className="sb-tabular-mono flex flex-wrap items-center gap-x-2 text-2xs text-ink-muted">
                          <span>uid_{u.id}</span>
                          {u.userCode && <span>{u.userCode}</span>}
                        </div>
                      </td>
                      <td className="px-3 py-3">
                        <span className="text-xs font-medium text-ink">{u.groupName}</span>
                      </td>
                      <td className="px-3 py-3">
                        {u.status === 'active' ? (
                          <Badge variant="success" size="sm">
                            <StatusDot tone="success" />
                            启用
                          </Badge>
                        ) : (
                          <Badge variant="neutral" size="sm">
                            <StatusDot tone="neutral" />
                            停用
                          </Badge>
                        )}
                      </td>
                      <td className="px-3 py-3">
                        <Badge mono size="sm">
                          {u.quotaPeriod}
                        </Badge>
                      </td>
                      <td className="px-3 py-3">
                        <QuotaMeter
                          used={u.quotaUsed}
                          limit={u.quotaLimit}
                          nextResetTime={u.nextResetTime}
                        />
                      </td>
                      <td className="sb-tabular-mono px-3 py-3 text-right text-xs font-medium text-ink">
                        {activeKeysCount} Keys
                      </td>
                      <td className="px-4 py-3 text-right">
                        <div className="flex flex-wrap items-center justify-end gap-1">
                          <Button size="sm" variant="ghost" onClick={() => toggleExpand(u.id)}>
                            {isExpanded ? '收起' : '展开'}
                          </Button>
                          <Button size="sm" variant="ghost" onClick={() => openEditUser(u)}>
                            编辑额度
                          </Button>
                          <Button size="sm" variant="ghost" className="text-accent" onClick={() => openIssueKey(u)}>
                            签发 Key
                          </Button>
                          <Button
                            size="sm"
                            variant="ghost"
                            className="text-ink-secondary"
                            onClick={() => setResetUserTarget(u)}
                          >
                            重置窗口
                          </Button>
                        </div>
                      </td>
                    </tr>

                    {isExpanded && (
                      <tr className="bg-subtle/60">
                        <td colSpan={8} className="border-t border-border-subtle px-8 py-3.5">
                          <div className="overflow-hidden rounded-md border border-border bg-surface">
                            <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border-subtle bg-subtle px-3.5 py-2 text-2xs text-ink-secondary">
                              <span>
                                该用户的网关 Key（权限继承「{u.groupName}」，列表仅展示 Key 前缀）
                              </span>
                              <Button size="sm" variant="secondary" onClick={() => openIssueKey(u)}>
                                + 签发 Key
                              </Button>
                            </div>
                            {u.keys.length === 0 ? (
                              <div className="px-4 py-5 text-center text-xs text-ink-muted">
                                暂无网关 Key，点击「签发 Key」为该用户创建凭证。
                              </div>
                            ) : (
                              <table className="w-full border-collapse text-left">
                                <thead>
                                  <tr className="border-b border-border-subtle text-2xs font-medium text-ink-muted">
                                    <th className="px-3.5 py-2">Key 名称</th>
                                    <th className="px-3.5 py-2">前缀</th>
                                    <th className="px-3.5 py-2">状态</th>
                                    <th className="px-3.5 py-2">创建时间</th>
                                    <th className="px-3.5 py-2">最近使用时间</th>
                                    <th className="px-3.5 py-2 text-right">操作</th>
                                  </tr>
                                </thead>
                                <tbody className="divide-y divide-border-subtle text-xs">
                                  {u.keys
                                    .filter((k) => k.status !== 'deleted')
                                    .map((key) => (
                                    <tr key={key.id} className="hover:bg-hover/30">
                                      <td className="px-3.5 py-2.5 font-medium text-ink">
                                        <div>{key.name}</div>
                                        {key.apiKeyCode && (
                                          <div className="sb-tabular-mono text-2xs font-normal text-ink-muted">
                                            {key.apiKeyCode}
                                          </div>
                                        )}
                                      </td>
                                      <td className="sb-tabular-mono px-3.5 py-2.5 text-ink">
                                        {key.keyPrefix}
                                      </td>
                                      <td className="px-3.5 py-2.5">
                                        {key.status === 'active' ? (
                                          <Badge variant="success" size="sm" mono>
                                            active
                                          </Badge>
                                        ) : (
                                          <Badge variant="neutral" size="sm" mono>
                                            disabled
                                          </Badge>
                                        )}
                                      </td>
                                      <td className="sb-tabular-mono px-3.5 py-2.5 text-2xs text-ink-secondary">
                                        {key.createTime}
                                      </td>
                                      <td className="sb-tabular-mono px-3.5 py-2.5 text-2xs text-ink-secondary">
                                        {key.lastUsedTime ?? '从未使用'}
                                      </td>
                                      <td className="px-3.5 py-2.5 text-right">
                                        <div className="inline-flex items-center gap-2">
                                          <Button
                                            size="sm"
                                            variant="ghost"
                                            disabled={togglingKeyId === key.id}
                                            onClick={() => void handleToggleApiKey(key)}
                                          >
                                            {key.status === 'active' ? '停用' : '启用'}
                                          </Button>
                                          <Button
                                            size="sm"
                                            variant="ghost"
                                            className="text-danger-text hover:bg-danger-soft"
                                            onClick={() => setDeleteKeyTarget({ user: u, key })}
                                          >
                                            删除
                                          </Button>
                                        </div>
                                      </td>
                                    </tr>
                                  ))}
                                </tbody>
                              </table>
                            )}
                          </div>
                        </td>
                      </tr>
                    )}
                  </React.Fragment>
                );
              })}
              {!loading && filteredUsers.length === 0 && (
                <tr>
                  <td colSpan={8} className="px-4 py-10 text-center text-sm text-ink-muted">
                    未找到匹配的用户
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </Card>

      {/* Create / Edit User Modal */}
      <Dialog open={userModalOpen} onOpenChange={setUserModalOpen}>
        <ModalContent
          title={editingUser ? `编辑用户额度 · ${editingUser.username}` : '新建用户'}
          description="配置所属用户组与美元花费固定窗口额度池（基准 $1.00），模型权限由用户组统一决定"
        >
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void handleSaveUser();
            }}
            className="space-y-4"
          >
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink" htmlFor="user-username">
                用户名
              </label>
              <Input
                id="user-username"
                value={userForm.username}
                disabled={editingUser !== null}
                placeholder="例如 zhangwei"
                onChange={(e) => setUserForm((f) => ({ ...f, username: e.target.value }))}
              />
            </div>

            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink">所属用户组</label>
              <Select
                ariaLabel="所属用户组"
                value={userForm.groupId}
                onValueChange={(v) => setUserForm((f) => ({ ...f, groupId: v }))}
                className="w-full"
                placeholder="请选择用户组"
                options={groups.map((g) => ({ value: String(g.id), label: g.name }))}
              />
            </div>

            <div className="grid grid-cols-2 gap-3.5">
              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-ink">账号状态</label>
                <Select
                  ariaLabel="账号状态"
                  value={userForm.status}
                  onValueChange={(v) => setUserForm((f) => ({ ...f, status: v as ResourceStatus }))}
                  className="w-full"
                  options={[
                    { value: 'active', label: '启用 (active)' },
                    { value: 'disabled', label: '停用 (disabled)' },
                  ]}
                />
              </div>
              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-ink">额度周期</label>
                <Select
                  ariaLabel="额度周期"
                  value={userForm.quotaPeriod}
                  onValueChange={(v) =>
                    setUserForm((f) => ({ ...f, quotaPeriod: v as QuotaPeriod }))
                  }
                  className="w-full"
                  options={[
                    { value: '5h', label: '5h（5 小时窗口）' },
                    { value: '1w', label: '1w（1 周窗口）' },
                    { value: '1m', label: '1m（1 月窗口）' },
                  ]}
                />
              </div>
            </div>

            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink" htmlFor="user-quota-limit">
                美元花费上限（基准 $1.00，点击右侧「不限」设为无上限）
              </label>
              <InputGroup
                id="user-quota-limit"
                allowUnlimited
                defaultNumeric={1}
                min={0.000001}
                max={1_000_000_000}
                step="any"
                unit="USD"
                value={userForm.quotaLimit}
                onChange={(v) => setUserForm((f) => ({ ...f, quotaLimit: v }))}
              />
            </div>

            {editingUser && (
              <div className="flex items-center justify-between gap-3 rounded-md border border-warning-border bg-warning-soft/60 px-3 py-2.5">
                <div>
                  <div className="text-xs font-medium text-warning-text">
                    立即重置当前窗口已用额度
                  </div>
                  <div className="mt-0.5 text-2xs text-ink-secondary">
                    勾选后保存会将已花费 {formatUsd(editingUser.quotaUsed)} 清零
                  </div>
                </div>
                <Switch
                  checked={userForm.resetWindow}
                  onCheckedChange={(checked) =>
                    setUserForm((f) => ({ ...f, resetWindow: checked }))
                  }
                  ariaLabel="立即重置当前窗口已用额度"
                />
              </div>
            )}

            <div className="flex justify-end gap-2 pt-2">
              <Button variant="secondary" onClick={() => setUserModalOpen(false)}>
                取消
              </Button>
              <Button type="submit" variant="primary" loading={savingUser}>
                保存
              </Button>
            </div>
          </form>
        </ModalContent>
      </Dialog>

      <ConfirmDialog
        open={resetUserTarget !== null}
        onOpenChange={(open) => {
          if (!open) setResetUserTarget(null);
        }}
        title="确认重置当前额度窗口"
        description={
          resetUserTarget
            ? `确认立即重置用户「${resetUserTarget.username}」的当前美元额度窗口？已花费的 ${formatUsd(resetUserTarget.quotaUsed)} 将清零并重新计时。`
            : ''
        }
        confirmLabel="确认重置"
        danger={false}
        loading={resettingWindow}
        onConfirm={handleResetWindow}
      />

      {/* Issue Key Modal */}
      <Dialog
        open={issueUserTarget !== null}
        onOpenChange={(open) => {
          if (!open) {
            setIssueUserTarget(null);
            setIssueKeyName('');
          }
        }}
      >
        <ModalContent
          title="签发网关 Key"
          description={
            issueUserTarget
              ? `所属用户：${issueUserTarget.username}（${issueUserTarget.groupName}），权限自动继承用户组`
              : undefined
          }
        >
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void handleIssueKey();
            }}
            className="space-y-4"
          >
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-ink" htmlFor="issue-key-name">
                Key 名称
              </label>
              <Input
                id="issue-key-name"
                autoFocus
                value={issueKeyName}
                placeholder="例如 IDE-Cursor-主用"
                onChange={(e) => setIssueKeyName(e.target.value)}
              />
              <p className="text-2xs text-ink-muted">
                用于区分用途；完整明文仅在签发成功后展示一次。
              </p>
            </div>
            <div className="flex justify-end gap-2 pt-2">
              <Button variant="secondary" onClick={() => setIssueUserTarget(null)}>
                取消
              </Button>
              <Button type="submit" variant="primary" loading={issuingKey}>
                确认签发
              </Button>
            </div>
          </form>
        </ModalContent>
      </Dialog>

      {/* One-Time Plaintext SecretBox Modal */}
      <Dialog
        open={secretModalOpen}
        onOpenChange={(open) => {
          if (!open) closeSecretModal();
        }}
      >
        {secretResult && (
          <ModalContent
            title="网关 Key 签发成功"
            description={`${secretResult.username} · ${secretResult.groupName}`}
          >
            <div className="space-y-4">
              <div className="space-y-1.5">
                <label className="block text-xs font-medium text-ink-secondary">
                  新网关 API Key（明文）
                </label>
                <div className="flex items-center justify-between gap-3 rounded-lg border-2 border-accent/50 bg-accent-soft/50 p-3">
                  <code className="sb-tabular-mono break-all text-[13px] font-semibold text-ink select-all">
                    {secretResult.plainKey}
                  </code>
                  <Button variant="primary" size="sm" onClick={() => void handleCopySecret()}>
                    <Copy className="h-3.5 w-3.5" />
                    {copied ? '已复制' : '一键复制'}
                  </Button>
                </div>
              </div>

              <div className="flex items-start gap-2.5 rounded-lg border border-warning-border bg-warning-soft px-3.5 py-2.5 text-warning-text">
                <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-warning" aria-hidden="true" />
                <div className="text-xs leading-relaxed">
                  <div className="font-semibold">明文仅显示一次，关闭后不可找回</div>
                  <p className="mt-0.5 text-ink-secondary">
                    关闭弹窗后服务端仅保存 Key 前缀与哈希摘要，请立即复制并妥善保存。
                  </p>
                </div>
              </div>

              <div className="space-y-1.5">
                <div className="sb-tabular-mono rounded-md border border-border-subtle bg-subtle px-3 py-2 text-xs text-ink">
                  Authorization: Bearer {secretResult.plainKey.slice(0, 12)}...{secretResult.plainKey.slice(-4)}
                </div>
                <p className="text-2xs text-ink-muted">
                  权限自动继承「{secretResult.groupName}」已挂载模型。
                </p>
              </div>

              <div className="flex justify-end border-t border-border-subtle pt-3">
                <Button variant="primary" onClick={closeSecretModal}>
                  我已保存，完成并关闭
                </Button>
              </div>
            </div>
          </ModalContent>
        )}
      </Dialog>

      <ConfirmDialog
        open={deleteKeyTarget !== null}
        onOpenChange={(open) => {
          if (!open) setDeleteKeyTarget(null);
        }}
        title="删除网关 Key"
        description={
          deleteKeyTarget
            ? `确认删除用户「${deleteKeyTarget.user.username}」的 Key「${deleteKeyTarget.key.name}」（${deleteKeyTarget.key.keyPrefix}）？删除后该凭证将立即失效且无法恢复。`
            : ''
        }
        confirmLabel="确认删除"
        loading={deletingKey}
        onConfirm={handleDeleteApiKey}
      />
    </div>
  );
}
