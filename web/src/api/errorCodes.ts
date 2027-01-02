import type { Disposition, RejectReason, TriggerCondition } from './types';

export interface ErrorDictionaryEntry {
  code: string;
  httpStatus: number;
  label: string;
  defaultMessage: string;
  tone: 'danger' | 'warning' | 'quota' | 'neutral';
}

export const ERROR_CODE_DICTIONARY: ErrorDictionaryEntry[] = [
  { code: '100001', httpStatus: 401, label: 'API Key 无效或停用', defaultMessage: 'Invalid or disabled API key.', tone: 'danger' },
  { code: '100002', httpStatus: 401, label: '管理令牌未授权', defaultMessage: 'Unauthorized', tone: 'danger' },
  { code: '100003', httpStatus: 404, label: '模型不存在或停用', defaultMessage: 'Model not found or disabled.', tone: 'danger' },
  { code: '100004', httpStatus: 403, label: '所属组无权使用该模型', defaultMessage: 'Model access forbidden for your group.', tone: 'danger' },
  { code: '100005', httpStatus: 403, label: '美元花费额度不足（独立紫色）', defaultMessage: 'User spending quota exceeded.', tone: 'quota' },
  { code: '100006', httpStatus: 400, label: '请求体参数非法', defaultMessage: 'Invalid request payload.', tone: 'danger' },
  { code: '200001', httpStatus: 429, label: '服务层单机 QPS 限流', defaultMessage: 'Service rate limit exceeded.', tone: 'danger' },
  { code: '200002', httpStatus: 429, label: '单请求超组 TPM 容量', defaultMessage: 'Estimated tokens exceed group TPM limit.', tone: 'danger' },
  { code: '200003', httpStatus: 429, label: '单用户排队队列已满', defaultMessage: 'User queue capacity is full.', tone: 'danger' },
  { code: '200004', httpStatus: 429, label: '排队等待超时', defaultMessage: 'Queue wait timeout exceeded.', tone: 'danger' },
  { code: '300001', httpStatus: 429, label: '上游返回 429 限流', defaultMessage: 'Upstream rate limit exceeded.', tone: 'warning' },
  { code: '300002', httpStatus: 502, label: '上游错误或网络中断', defaultMessage: 'Upstream service error.', tone: 'danger' },
  { code: '300003', httpStatus: 504, label: '模型执行超时', defaultMessage: 'Upstream execution timeout exceeded.', tone: 'warning' },
  { code: '300004', httpStatus: 502, label: 'OAuth 授权码换取或刷新失败', defaultMessage: 'OAuth token exchange failed.', tone: 'danger' },
  { code: '400001', httpStatus: 400, label: '管理端参数校验失败', defaultMessage: 'Invalid admin request parameter.', tone: 'danger' },
  { code: '400002', httpStatus: 400, label: '模型组占比总和超过 100%', defaultMessage: 'Model capacity allocation exceeds 100%.', tone: 'danger' },
  { code: '400003', httpStatus: 409, label: '名称或挂载记录重复', defaultMessage: 'Resource already exists.', tone: 'warning' },
  { code: '400004', httpStatus: 404, label: '管理操作目标不存在', defaultMessage: 'Target resource not found.', tone: 'danger' },
  { code: '400005', httpStatus: 400, label: '受保护资源禁止删除', defaultMessage: 'Protected resource cannot be deleted.', tone: 'danger' },
  { code: '400006', httpStatus: 409, label: '管理员并发修改锁冲突', defaultMessage: 'Configuration busy, please retry.', tone: 'warning' },
  { code: '400007', httpStatus: 400, label: '客户端协议与模型上游不兼容', defaultMessage: 'Client protocol not supported by target model.', tone: 'danger' },
  { code: '400008', httpStatus: 400, label: 'OAuth state 无效或已过期', defaultMessage: 'OAuth state is invalid or expired.', tone: 'danger' },
  { code: '400009', httpStatus: 409, label: 'OAuth 重新授权身份不一致', defaultMessage: 'OAuth account identity mismatch.', tone: 'warning' },
  { code: '500001', httpStatus: 503, label: '基础设施依赖故障 Fail-Closed', defaultMessage: 'Service temporarily unavailable, please try again later.', tone: 'danger' },
  { code: '500002', httpStatus: 500, label: '未分类内部服务异常', defaultMessage: 'Internal server error.', tone: 'danger' },
  { code: '500003', httpStatus: 503, label: '无可用上游候选来源', defaultMessage: 'No available upstream source for model.', tone: 'warning' },
];

export const DISPOSITION_META: Record<
  Disposition,
  { label: string; tone: 'success' | 'queued' | 'danger' | 'warning' | 'neutral' }
> = {
  direct_allow: { label: '直接放行', tone: 'success' },
  queued_allow: { label: '排队放行', tone: 'queued' },
  rejected: { label: '请求拒绝', tone: 'danger' },
  exec_timeout: { label: '执行超时', tone: 'warning' },
  caller_cancelled: { label: '调用方取消', tone: 'neutral' },
};

export const REJECT_REASON_LABEL: Record<Exclude<RejectReason, null>, string> = {
  service_rate_limit: '单机 QPS 超限',
  invalid_api_key: 'API Key 无效',
  model_not_found: '模型不存在',
  model_forbidden: '模型未挂载授权',
  insufficient_quota: '用户额度不足',
  invalid_request: '请求体校验失败',
  single_request_over_tpm: '单次超组 TPM 上限',
  queue_full: '单用户排队已满',
  queue_timeout: '排队等待超时',
  upstream_429: '上游返回 429',
  upstream_error: '上游 5xx/断连',
  exec_timeout: '执行时长超上限',
  dependency_unavailable: '服务依赖暂不可用',
};

export const TRIGGER_CONDITION_LABEL: Record<Exclude<TriggerCondition, null>, string> = {
  user_concurrency_limit: '触 · 单用户并发上限',
  group_concurrency_full: '触 · 组并发容量满',
  group_rpm_full: '触 · 组 RPM 耗尽',
  group_tpm_full: '触 · 组 TPM 耗尽',
  starvation_reserved: '触 · 10s 饥饿保护预留',
  instance_public_queued: '触 · 公共排队防插队',
};
