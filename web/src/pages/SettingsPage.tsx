import * as React from 'react';
import {
  AlertTriangle,
  Check,
  Info,
  KeyRound,
  Lock,
  Radio,
  RotateCcw,
  Save,
  ShieldAlert,
  ShieldCheck,
} from 'lucide-react';
import { gatewayApi, GatewayClientError } from '@/api/client';
import type { GatewaySettings } from '@/api/types';
import { Badge, StatusDot } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardBody, CardHeader, CardTitle } from '@/components/ui/card';
import { Input, InputGroup } from '@/components/ui/input';
import { useToast } from '@/components/ui/toast';
import { HttpCodeBadge } from '@/components/domain/HttpCodeBadge';

interface SettingsDraft {
  service_qps_limit: number | null;
  grafana_embed_url: string;
  grafana_quota_embed_url: string;
  default_max_exec_seconds: number | null;
  default_max_wait_seconds: number | null;
  default_user_queue_limit: number | null;
  non_cancellable_hard_cap_seconds: number | null;
  starvation_protect_seconds: number | null;
  max_attempts: number | null;
  affinity_ttl_seconds: number | null;
  account_429_cooldown_seconds: number | null;
  account_unhealthy_threshold: number | null;
  account_probe_interval_seconds: number | null;
}

function toDraft(settings: GatewaySettings): SettingsDraft {
  return {
    service_qps_limit: settings.service_qps_limit,
    grafana_embed_url: settings.grafana_embed_url,
    grafana_quota_embed_url: settings.grafana_quota_embed_url ?? '',
    default_max_exec_seconds: settings.default_max_exec_seconds,
    default_max_wait_seconds: settings.default_max_wait_seconds,
    default_user_queue_limit: settings.default_user_queue_limit,
    non_cancellable_hard_cap_seconds: settings.non_cancellable_hard_cap_seconds,
    starvation_protect_seconds: settings.starvation_protect_seconds,
    max_attempts: settings.max_attempts,
    affinity_ttl_seconds: settings.affinity_ttl_seconds,
    account_429_cooldown_seconds: settings.account_429_cooldown_seconds,
    account_unhealthy_threshold: settings.account_unhealthy_threshold,
    account_probe_interval_seconds: settings.account_probe_interval_seconds,
  };
}

function isPositiveInt(n: number | null): n is number {
  return n !== null && Number.isInteger(n) && n >= 1;
}

const PROMETHEUS_LABELS = [
  'model',
  'group',
  'provider',
  'disposition',
  'reject_reason',
  'trigger_condition',
  'outcome_class',
];

function NumericSettingField({
  id,
  label,
  settingKey,
  value,
  onChange,
  unit,
  min,
  max,
  hint,
  error,
  disabled,
}: {
  id: string;
  label: string;
  settingKey: string;
  value: number | null;
  onChange: (value: number | null) => void;
  unit: string;
  min: number;
  max?: number;
  hint?: React.ReactNode;
  error?: string;
  disabled?: boolean;
}) {
  return (
    <div className="space-y-1.5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <label htmlFor={id} className="text-sm font-medium text-ink">
          {label}
        </label>
        <code className="sb-tabular-mono rounded-xs bg-subtle px-1.5 py-0.5 text-2xs text-ink-secondary">
          {settingKey}
        </code>
      </div>
      <fieldset disabled={disabled} className={disabled ? 'opacity-60' : undefined}>
        <InputGroup
          id={id}
          value={value}
          onChange={onChange}
          unit={unit}
          min={min}
          max={max}
          allowUnlimited={false}
          invalid={Boolean(error)}
        />
      </fieldset>
      {error ? (
        <p className="text-2xs font-medium text-danger-text">{error}</p>
      ) : hint ? (
        <p className="text-2xs leading-relaxed text-ink-muted">{hint}</p>
      ) : null}
    </div>
  );
}

export function SettingsPage({ onOpenTokenModal }: { onOpenTokenModal: () => void }) {
  const { pushToast } = useToast();
  const [settings, setSettings] = React.useState<GatewaySettings | null>(null);
  const [draft, setDraft] = React.useState<SettingsDraft | null>(null);
  const [loading, setLoading] = React.useState(true);
  const [loadError, setLoadError] = React.useState<string | null>(null);
  const [saving, setSaving] = React.useState(false);

  const loadSettings = React.useCallback(async () => {
    setLoading(true);
    setLoadError(null);
    try {
      const data = await gatewayApi.getSettings();
      setSettings(data);
      setDraft(toDraft(data));
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.code === '500001')) {
        return;
      }
      setLoadError(err instanceof Error ? err.message : '加载系统设置失败');
    } finally {
      setLoading(false);
    }
  }, []);

  React.useEffect(() => {
    void loadSettings();
  }, [loadSettings]);

  const errors = React.useMemo(() => {
    if (!draft) return {} as Partial<Record<keyof SettingsDraft, string>>;
    const next: Partial<Record<keyof SettingsDraft, string>> = {};
    if (!isPositiveInt(draft.service_qps_limit)) {
      next.service_qps_limit = '须为 ≥ 1 的整数（单机限流不支持「不限」）';
    }
    const url = draft.grafana_embed_url.trim();
    if (url && !/^https?:\/\//.test(url)) {
      next.grafana_embed_url = 'Grafana URL 须以 http:// 或 https:// 开头，或留空';
    }
    const quotaUrl = draft.grafana_quota_embed_url.trim();
    if (quotaUrl && !/^https?:\/\//.test(quotaUrl)) {
      next.grafana_quota_embed_url = 'Grafana 额度大盘 URL 须以 http:// 或 https:// 开头，或留空';
    }
    if (!isPositiveInt(draft.default_max_exec_seconds)) {
      next.default_max_exec_seconds = '须为 ≥ 1 秒的整数';
    }
    if (
      !isPositiveInt(draft.default_max_wait_seconds) ||
      draft.default_max_wait_seconds > 600
    ) {
      next.default_max_wait_seconds = '范围须为 1 ~ 600 秒';
    }
    if (!isPositiveInt(draft.default_user_queue_limit)) {
      next.default_user_queue_limit = '须为 ≥ 1 条的整数';
    }
    if (!isPositiveInt(draft.starvation_protect_seconds)) {
      next.starvation_protect_seconds = '须为 ≥ 1 秒的整数';
    }
    if (!isPositiveInt(draft.non_cancellable_hard_cap_seconds)) {
      next.non_cancellable_hard_cap_seconds = '须为 ≥ 1 秒的整数';
    }
    if (
      draft.max_attempts === null ||
      !Number.isInteger(draft.max_attempts) ||
      draft.max_attempts < 1 ||
      draft.max_attempts > 10
    ) {
      next.max_attempts = '范围须为 1 ~ 10 的整数';
    }
    if (!isPositiveInt(draft.affinity_ttl_seconds)) {
      next.affinity_ttl_seconds = '须为 ≥ 1 秒的整数';
    }
    if (!isPositiveInt(draft.account_429_cooldown_seconds)) {
      next.account_429_cooldown_seconds = '须为 ≥ 1 秒的整数';
    }
    if (!isPositiveInt(draft.account_unhealthy_threshold)) {
      next.account_unhealthy_threshold = '须为 ≥ 1 次的整数';
    }
    if (!isPositiveInt(draft.account_probe_interval_seconds)) {
      next.account_probe_interval_seconds = '须为 ≥ 1 秒的整数';
    }
    return next;
  }, [draft]);

  const hasErrors = Object.keys(errors).length > 0;
  const isDirty = React.useMemo(() => {
    if (!settings || !draft) return false;
    return (
      settings.service_qps_limit !== draft.service_qps_limit ||
      settings.grafana_embed_url !== draft.grafana_embed_url.trim() ||
      (settings.grafana_quota_embed_url ?? '') !== draft.grafana_quota_embed_url.trim() ||
      settings.default_max_exec_seconds !== draft.default_max_exec_seconds ||
      settings.default_max_wait_seconds !== draft.default_max_wait_seconds ||
      settings.default_user_queue_limit !== draft.default_user_queue_limit ||
      settings.non_cancellable_hard_cap_seconds !== draft.non_cancellable_hard_cap_seconds ||
      settings.starvation_protect_seconds !== draft.starvation_protect_seconds ||
      settings.max_attempts !== draft.max_attempts ||
      settings.affinity_ttl_seconds !== draft.affinity_ttl_seconds ||
      settings.account_429_cooldown_seconds !== draft.account_429_cooldown_seconds ||
      settings.account_unhealthy_threshold !== draft.account_unhealthy_threshold ||
      settings.account_probe_interval_seconds !== draft.account_probe_interval_seconds
    );
  }, [settings, draft]);

  const updateField = <K extends keyof SettingsDraft>(key: K, value: SettingsDraft[K]) => {
    setDraft((prev) => (prev ? { ...prev, [key]: value } : prev));
  };

  const handleSave = async () => {
    if (
      !draft ||
      hasErrors ||
      draft.service_qps_limit === null ||
      draft.default_max_exec_seconds === null ||
      draft.default_max_wait_seconds === null ||
      draft.default_user_queue_limit === null ||
      draft.non_cancellable_hard_cap_seconds === null ||
      draft.starvation_protect_seconds === null ||
      draft.max_attempts === null ||
      draft.affinity_ttl_seconds === null ||
      draft.account_429_cooldown_seconds === null ||
      draft.account_unhealthy_threshold === null ||
      draft.account_probe_interval_seconds === null
    ) {
      pushToast({
        tone: 'warning',
        title: '参数校验未通过 (400 #400001)',
        detail: '请修正标红字段后再保存（注意 max_wait_seconds 须为 1~600 秒，max_attempts 须为 1~10 次）。',
      });
      return;
    }
    setSaving(true);
    try {
      // 严格白名单组装 13 个设置字段：后端 @JsonIgnoreProperties(ignoreUnknown = false)，严禁带出 instanceId / adminTokenConfigured
      const patch: Partial<GatewaySettings> = {
        service_qps_limit: draft.service_qps_limit,
        grafana_embed_url: draft.grafana_embed_url.trim(),
        grafana_quota_embed_url: draft.grafana_quota_embed_url.trim(),
        default_max_exec_seconds: draft.default_max_exec_seconds,
        default_max_wait_seconds: draft.default_max_wait_seconds,
        default_user_queue_limit: draft.default_user_queue_limit,
        non_cancellable_hard_cap_seconds: draft.non_cancellable_hard_cap_seconds,
        starvation_protect_seconds: draft.starvation_protect_seconds,
        max_attempts: draft.max_attempts,
        affinity_ttl_seconds: draft.affinity_ttl_seconds,
        account_429_cooldown_seconds: draft.account_429_cooldown_seconds,
        account_unhealthy_threshold: draft.account_unhealthy_threshold,
        account_probe_interval_seconds: draft.account_probe_interval_seconds,
      };
      const saved = await gatewayApi.updateSettings(patch);
      setSettings(saved);
      setDraft(toDraft(saved));
      pushToast({
        tone: 'success',
        title: '已保存全部 13 项白名单设置',
        detail: '已广播热更新至全部网关实例（shoebill:pubsub:config_reload）',
      });
    } catch (err) {
      if (err instanceof GatewayClientError && (err.status === 401 || err.code === '500001')) {
        return;
      }
      pushToast({
        tone: 'danger',
        title:
          err instanceof GatewayClientError
            ? `保存失败（HTTP ${err.status} · #${err.code}）`
            : '保存失败',
        detail: err instanceof Error ? err.message : '网络请求异常，请稍后重试',
      });
    } finally {
      setSaving(false);
    }
  };

  const codeChip = (text: string) => (
    <code className="sb-tabular-mono rounded-xs border border-border-subtle bg-subtle px-1.5 py-0.5 text-2xs font-medium text-ink">
      {text}
    </code>
  );

  return (
    <div className="space-y-4">
      <section className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-[20px] font-semibold tracking-tight text-ink">系统设置</h1>
          <p className="mt-0.5 text-sm text-ink-secondary">
            全局白名单参数配置与网关运行时安全契约（保存后自动广播热更新）
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2.5">
          <Badge variant="success" className="h-[32px] rounded-md px-2.5">
            <StatusDot tone="success" pulse={saving} />
            <span className="sb-tabular-mono">shoebill:pubsub:config_reload</span>
          </Badge>
          {isDirty && (
            <Badge variant="warning" className="h-[32px] rounded-md px-2.5">
              有未保存更改
            </Badge>
          )}
          <Button
            variant="secondary"
            disabled={!isDirty || saving || !draft}
            onClick={() => settings && setDraft(toDraft(settings))}
          >
            <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
            重置更改
          </Button>
          <Button
            variant="primary"
            loading={saving}
            disabled={!draft || loading}
            onClick={() => void handleSave()}
          >
            <Save className="h-3.5 w-3.5" aria-hidden="true" />
            保存全部设置
          </Button>
        </div>
      </section>

      {loadError && (
        <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-danger-border bg-danger-soft px-4 py-2.5 text-xs text-danger-text">
          <div className="flex items-center gap-2">
            <AlertTriangle className="h-4 w-4 shrink-0 text-danger" aria-hidden="true" />
            <span>{loadError}</span>
          </div>
          <Button variant="danger-soft" size="sm" onClick={() => void loadSettings()}>
            重新加载
          </Button>
        </div>
      )}

      <section className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        <Card className="flex flex-col justify-between">
          <div>
            <CardHeader>
              <CardTitle>服务层单机限流 (Layer 1)</CardTitle>
              <Badge size="sm" mono>
                Guava RateLimiter
              </Badge>
            </CardHeader>
            <CardBody className="space-y-3">
              <NumericSettingField
                id="service_qps_limit"
                label="单机 QPS 上限"
                settingKey="service_qps_limit"
                value={draft?.service_qps_limit ?? null}
                onChange={(v) => updateField('service_qps_limit', v)}
                unit="req/s"
                min={1}
                disabled={loading || !draft}
                error={errors.service_qps_limit}
                hint="每个网关实例独立内存计数，最小值 1，热更新后调用 rateLimiter.setRate 立即生效。"
              />
              <div className="flex flex-wrap items-center gap-1.5 text-2xs text-ink-muted">
                <Lock className="h-3 w-3 shrink-0" aria-hidden="true" />
                <span>安全约束：禁止「不限」开关，不提供无上限语义。</span>
              </div>
            </CardBody>
          </div>
          <div className="mx-4 mb-4 flex items-start gap-2.5 rounded-md border border-border-subtle bg-subtle p-3 text-xs leading-relaxed text-ink-secondary">
            <Info className="mt-0.5 h-3.5 w-3.5 shrink-0 text-queued" aria-hidden="true" />
            <p>
              位于 12 步判定第 <strong className="font-semibold text-ink">1 顺位</strong>（先于 API
              Key 鉴权，未访问 Redis），基于 Guava RateLimiter 单机限流；超限直接返回 HTTP{' '}
              <strong className="sb-tabular-mono font-semibold text-danger-text">429</strong>{' '}
              {codeChip('#200001')} <code className="sb-tabular-mono text-2xs">service_rate_limit</code>
              ，<strong className="font-semibold text-ink">不排队</strong>。
            </p>
          </div>
        </Card>

        <Card className="flex flex-col justify-between">
          <div>
            <CardHeader>
              <CardTitle>Grafana 监控嵌入配置</CardTitle>
              <Badge size="sm" mono>
                Kiosk Iframe
              </Badge>
            </CardHeader>
            <CardBody className="space-y-3">
              <div className="space-y-1.5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <label htmlFor="grafana_embed_url" className="text-sm font-medium text-ink">
                    Grafana 面板嵌入 URL
                  </label>
                  <code className="sb-tabular-mono rounded-xs bg-subtle px-1.5 py-0.5 text-2xs text-ink-secondary">
                    grafana_embed_url
                  </code>
                </div>
                <Input
                  id="grafana_embed_url"
                  type="url"
                  mono
                  placeholder="http://grafana.internal:3000/d/shoebill-mvp?kiosk"
                  value={draft?.grafana_embed_url ?? ''}
                  disabled={loading || !draft}
                  invalid={Boolean(errors.grafana_embed_url)}
                  onChange={(e) => updateField('grafana_embed_url', e.target.value)}
                />
                {errors.grafana_embed_url ? (
                  <p className="text-2xs font-medium text-danger-text">{errors.grafana_embed_url}</p>
                ) : (
                  <p className="text-2xs text-ink-muted">
                    保存后供「限流大盘」iframe 只读嵌入；留空时大盘展示本地 PromQL 序列预览。
                  </p>
                )}
              </div>

              <div className="space-y-1.5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <label htmlFor="grafana_quota_embed_url" className="text-sm font-medium text-ink">
                    账号额度监控大盘 URL
                  </label>
                  <code className="sb-tabular-mono rounded-xs bg-subtle px-1.5 py-0.5 text-2xs text-ink-secondary">
                    grafana_quota_embed_url
                  </code>
                </div>
                <Input
                  id="grafana_quota_embed_url"
                  type="url"
                  mono
                  placeholder="http://grafana.internal:3000/d/shoebill-account-quota?kiosk"
                  value={draft?.grafana_quota_embed_url ?? ''}
                  disabled={loading || !draft}
                  invalid={Boolean(errors.grafana_quota_embed_url)}
                  onChange={(e) => updateField('grafana_quota_embed_url', e.target.value)}
                />
                {errors.grafana_quota_embed_url ? (
                  <p className="text-2xs font-medium text-danger-text">
                    {errors.grafana_quota_embed_url}
                  </p>
                ) : (
                  <p className="text-2xs text-ink-muted">
                    保存后供「额度监控」iframe 只读嵌入（对应{' '}
                    <code className="sb-tabular-mono text-ink">docs/grafana-shoebill-quota-dashboard.json</code>
                    ）；留空时展示内置 MySQL 聚合大盘。
                  </p>
                )}
              </div>

              <div className="space-y-2 rounded-md border border-border-subtle bg-subtle p-3">
                <div className="text-xs font-medium text-ink">必需环境变量核对</div>
                <ul className="sb-tabular-mono space-y-1 text-2xs text-success-text">
                  <li className="flex items-center gap-1.5">
                    <Check className="h-3 w-3 shrink-0" aria-hidden="true" />
                    <span>GF_AUTH_ANONYMOUS_ENABLED=true</span>
                  </li>
                  <li className="flex items-center gap-1.5">
                    <Check className="h-3 w-3 shrink-0" aria-hidden="true" />
                    <span>GF_AUTH_ANONYMOUS_ORG_ROLE=Viewer</span>
                  </li>
                  <li className="flex items-center gap-1.5">
                    <Check className="h-3 w-3 shrink-0" aria-hidden="true" />
                    <span>GF_SECURITY_ALLOW_EMBEDDING=true</span>
                  </li>
                </ul>
                <p className="border-t border-border-subtle pt-2 text-2xs text-ink-secondary">
                  大盘切换浅色 / 深色主题时自动同步{' '}
                  <code className="sb-tabular-mono font-medium text-ink">?theme=light|dark</code>
                </p>
              </div>
            </CardBody>
          </div>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle>模型与排队全局默认值</CardTitle>
            <Badge size="sm" mono>
              Fallback Defaults
            </Badge>
          </CardHeader>
          <CardBody className="space-y-4">
            <NumericSettingField
              id="default_max_exec_seconds"
              label="默认最长执行时长"
              settingKey="default_max_exec_seconds"
              value={draft?.default_max_exec_seconds ?? null}
              onChange={(v) => updateField('default_max_exec_seconds', v)}
              unit="秒"
              min={1}
              disabled={loading || !draft}
              error={errors.default_max_exec_seconds}
              hint="新建模型或未显式覆盖时的默认执行超时阈值（默认 600 秒），超时映射 504 #300003。"
            />
            <NumericSettingField
              id="default_max_wait_seconds"
              label="默认最长排队等待"
              settingKey="default_max_wait_seconds"
              value={draft?.default_max_wait_seconds ?? null}
              onChange={(v) => updateField('default_max_wait_seconds', v)}
              unit="秒"
              min={1}
              max={600}
              disabled={loading || !draft}
              error={errors.default_max_wait_seconds}
              hint="范围 1 ~ 600 秒；排队超时返回 HTTP 429 #200004（流式已发头时发流内错误帧）。"
            />
            <NumericSettingField
              id="default_user_queue_limit"
              label="默认单用户排队上限"
              settingKey="default_user_queue_limit"
              value={draft?.default_user_queue_limit ?? null}
              onChange={(v) => updateField('default_user_queue_limit', v)}
              unit="条"
              min={1}
              disabled={loading || !draft}
              error={errors.default_user_queue_limit}
              hint="新建组或组模型挂载时的默认排队上限，超出直接拒绝 HTTP 429 #200003（queue_full）。"
            />
          </CardBody>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle>公平出队与超时兜底策略</CardTitle>
            <Badge size="sm" mono>
              Queue &amp; Detach
            </Badge>
          </CardHeader>
          <CardBody className="space-y-4">
            <NumericSettingField
              id="starvation_protect_seconds"
              label="饥饿保护预留锁阈值"
              settingKey="starvation_protect_seconds"
              value={draft?.starvation_protect_seconds ?? null}
              onChange={(v) => updateField('starvation_protect_seconds', v)}
              unit="秒"
              min={1}
              disabled={loading || !draft}
              error={errors.starvation_protect_seconds}
              hint="策略 A：队首等待达阈值时预留锁定组公共容量给队头，防止长尾请求饿死（传 Lua 前乘 1000 转毫秒，默认 10 秒）。"
            />
            <NumericSettingField
              id="non_cancellable_hard_cap_seconds"
              label="不可取消上游后台续读硬上限"
              settingKey="non_cancellable_hard_cap_seconds"
              value={draft?.non_cancellable_hard_cap_seconds ?? null}
              onChange={(v) => updateField('non_cancellable_hard_cap_seconds', v)}
              unit="秒"
              min={1}
              disabled={loading || !draft}
              error={errors.non_cancellable_hard_cap_seconds}
              hint="supports_cancel=false（默认硬上限 600 秒）：上游在客户端断开/超时后最多再等待此时长即强制掐断并释放并发租约。"
            />
          </CardBody>
        </Card>

        <Card className="lg:col-span-2">
          <CardHeader>
            <div className="flex items-center gap-2">
              <ShieldCheck className="h-4 w-4 text-ink-secondary" aria-hidden="true" />
              <CardTitle>路由调度与账号容错（SUB-001）</CardTitle>
            </div>
            <Badge size="sm" mono>
              Routing &amp; Failover
            </Badge>
          </CardHeader>
          <CardBody className="space-y-4">
            <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
              <NumericSettingField
                id="max_attempts"
                label="单请求最大尝试次数"
                settingKey="max_attempts"
                value={draft?.max_attempts ?? null}
                onChange={(v) => updateField('max_attempts', v)}
                unit="次"
                min={1}
                max={10}
                disabled={loading || !draft}
                error={errors.max_attempts}
                hint="单个请求跨账号/供应商允许的最大尝试总次数（含首次），整数范围 1 ~ 10（默认 3 次）。"
              />
              <NumericSettingField
                id="affinity_ttl_seconds"
                label="负载亲和 TTL"
                settingKey="affinity_ttl_seconds"
                value={draft?.affinity_ttl_seconds ?? null}
                onChange={(v) => updateField('affinity_ttl_seconds', v)}
                unit="秒"
                min={1}
                disabled={loading || !draft}
                error={errors.affinity_ttl_seconds}
                hint="同一会话/缓存亲和键优先粘滞至同一上游账号的保留时长，整数 ≥ 1 秒（默认 300 秒）。"
              />
              <NumericSettingField
                id="account_429_cooldown_seconds"
                label="账号级 429 冷却时长"
                settingKey="account_429_cooldown_seconds"
                value={draft?.account_429_cooldown_seconds ?? null}
                onChange={(v) => updateField('account_429_cooldown_seconds', v)}
                unit="秒"
                min={1}
                disabled={loading || !draft}
                error={errors.account_429_cooldown_seconds}
                hint="上游账号触发 429 后进入 COOLDOWN 的冷却窗口时长，整数 ≥ 1 秒（默认 60 秒）。"
              />
              <NumericSettingField
                id="account_unhealthy_threshold"
                label="连续失败不健康阈值"
                settingKey="account_unhealthy_threshold"
                value={draft?.account_unhealthy_threshold ?? null}
                onChange={(v) => updateField('account_unhealthy_threshold', v)}
                unit="次"
                min={1}
                disabled={loading || !draft}
                error={errors.account_unhealthy_threshold}
                hint="账号连续请求失败达到该次数后标记为 UNHEALTHY 并暂停调度，整数 ≥ 1 次（默认 3 次）。"
              />
              <NumericSettingField
                id="account_probe_interval_seconds"
                label="健康恢复探测间隔"
                settingKey="account_probe_interval_seconds"
                value={draft?.account_probe_interval_seconds ?? null}
                onChange={(v) => updateField('account_probe_interval_seconds', v)}
                unit="秒"
                min={1}
                disabled={loading || !draft}
                error={errors.account_probe_interval_seconds}
                hint="UNHEALTHY / 冷却账号进行后台健康恢复探测（PROBING）的时间间隔，整数 ≥ 1 秒（默认 30 秒）。"
              />
            </div>
          </CardBody>
        </Card>
      </section>

      <Card>
        <CardHeader>
          <div className="flex items-center gap-2">
            <ShieldAlert className="h-4 w-4 text-ink-secondary" aria-hidden="true" />
            <CardTitle>管理接口鉴权与基础设施契约 (只读)</CardTitle>
          </div>
          <Badge size="sm" mono variant="outline">
            Read-Only Contract
          </Badge>
        </CardHeader>
        <CardBody className="py-2">
          <dl className="divide-y divide-border-subtle text-sm">
            <div className="grid grid-cols-1 items-center gap-3 py-3.5 md:grid-cols-12">
              <dt className="text-xs font-medium text-ink-secondary md:col-span-3">管理接口鉴权</dt>
              <dd className="flex flex-wrap items-center justify-between gap-3 md:col-span-9">
                <div className="flex flex-wrap items-center gap-x-2 gap-y-1.5 text-xs text-ink">
                  {codeChip('X-Admin-Token')}
                  <span className="text-ink-muted">或</span>
                  {codeChip('Authorization: Bearer <token>')}
                  <span className="text-ink-secondary">
                    （未配置则内网免登；无效返回 HTTP 401{' '}
                    <strong className="sb-tabular-mono text-danger-text">#100002</strong>）
                  </span>
                  <Badge variant={settings?.adminTokenConfigured ? 'success' : 'neutral'} size="sm">
                    {settings?.adminTokenConfigured ? '后端已配置 Token' : '内网免登模式'}
                  </Badge>
                </div>
                <Button
                  variant="secondary"
                  size="sm"
                  onClick={onOpenTokenModal}
                  className="shrink-0"
                >
                  <KeyRound className="h-3.5 w-3.5" aria-hidden="true" />
                  配置 ADMIN_TOKEN
                </Button>
              </dd>
            </div>

            <div className="grid grid-cols-1 items-center gap-2 py-3.5 md:grid-cols-12">
              <dt className="text-xs font-medium text-ink-secondary md:col-span-3">当前网关实例</dt>
              <dd className="flex flex-wrap items-center gap-2 md:col-span-9">
                <span className="sb-tabular-mono rounded-xs bg-subtle px-2 py-1 text-xs font-semibold text-ink">
                  {settings?.instanceId ?? (loading ? '加载中…' : '—')}
                </span>
                <span className="text-xs text-ink-muted">
                  单机 QPS 与本地内存快照按实例隔离，通过 Redis 频道广播并配合 30s 指纹核对保持一致
                </span>
              </dd>
            </div>

            <div className="grid grid-cols-1 gap-2 py-3.5 md:grid-cols-12">
              <dt className="pt-0.5 text-xs font-medium text-ink-secondary md:col-span-3">
                基础设施故障策略
              </dt>
              <dd className="space-y-2 text-xs text-ink md:col-span-9">
                <div className="flex flex-wrap items-center gap-2">
                  <span className="text-ink-secondary">Redisson Lua</span>
                  <span className="sb-tabular-mono font-medium">500ms</span>
                  <span className="text-ink-secondary">超时 Fail-Closed →</span>
                  <HttpCodeBadge status={503} />
                  <code className="sb-tabular-mono font-semibold text-danger-text">#500001</code>
                  <Badge variant="danger" size="sm">
                    对外统一脱敏 JSON，不含 type 字段
                  </Badge>
                </div>
                <pre className="sb-tabular-mono overflow-x-auto rounded-md border border-border-subtle bg-subtle px-3 py-2 text-2xs text-ink-secondary">
                  {'{"error":{"code":"500001","message":"Service temporarily unavailable, please try again later."}}'}
                </pre>
                <p className="text-2xs text-ink-muted">
                  严禁向调用方暴露 Redis / MySQL / RocketMQ 产品名、地址端口、SQL、异常类名或堆栈；已发
                  200 SSE 头时改发流内 500001 错误帧后关流。
                </p>
              </dd>
            </div>

            <div className="grid grid-cols-1 gap-2.5 py-3.5 md:grid-cols-12">
              <dt className="pt-0.5 text-xs font-medium text-ink-secondary md:col-span-3">分布式通道</dt>
              <dd className="space-y-2 text-xs md:col-span-9">
                <div className="flex flex-wrap items-center gap-2">
                  <Radio className="h-3.5 w-3.5 shrink-0 text-queued" aria-hidden="true" />
                  {codeChip('topic_ratelimit_wait')}
                  <span className="text-ink-secondary">
                    LITE 排号：LiteTopic{' '}
                    <code className="sb-tabular-mono font-medium text-ink">
                      q:{'{groupId}'}:{'{modelId}'}:{'{userId}'}
                    </code>{' '}
                    （不含实例 ID）+ 内网 HTTP 放行回程，多实例共享消费者组构成漏桶矩阵
                  </span>
                </div>
                <div className="flex flex-wrap items-center gap-2">
                  <Radio className="h-3.5 w-3.5 shrink-0 text-success" aria-hidden="true" />
                  {codeChip('topic_user_quota')}
                  <span className="text-ink-secondary">
                    FIFO 顺序消息：按{' '}
                    <code className="sb-tabular-mono font-medium text-ink">userId</code> 作为{' '}
                    <code className="sb-tabular-mono font-medium text-ink">messageGroup</code>{' '}
                    局部有序，异步幂等回写 MySQL 额度进度
                  </span>
                </div>
              </dd>
            </div>

            <div className="grid grid-cols-1 gap-2 py-3.5 md:grid-cols-12">
              <dt className="pt-0.5 text-xs font-medium text-ink-secondary md:col-span-3">
                Prometheus 指标白名单
              </dt>
              <dd className="space-y-2 md:col-span-9">
                <div className="flex flex-wrap items-center gap-1.5">
                  {PROMETHEUS_LABELS.map((label) => (
                    <code
                      key={label}
                      className="sb-tabular-mono rounded-xs border border-success-border bg-success-soft px-1.5 py-0.5 text-2xs font-medium text-success-text"
                    >
                      {label}
                    </code>
                  ))}
                </div>
                <p className="text-2xs text-ink-muted">
                  仅允许上述低基数标签；<strong className="font-semibold text-danger-text">严禁</strong>
                  写入高基数的{' '}
                  <code className="sb-tabular-mono rounded-xs bg-danger-soft px-1 py-0.5 text-danger-text">
                    user_id
                  </code>{' '}
                  或{' '}
                  <code className="sb-tabular-mono rounded-xs bg-danger-soft px-1 py-0.5 text-danger-text">
                    request_id
                  </code>
                  ，避免时序基数爆炸。
                </p>
              </dd>
            </div>
          </dl>
        </CardBody>
      </Card>
    </div>
  );
}
