-- Shoebill Gateway MySQL 8.0 Schema (SUB-001 6-Domain Modular Monolith)
-- 规范：BIGINT 主键、DECIMAL(24, 6)、*_time (yyyy-MM-dd HH:mm:ss)、零外键、零 ENUM

CREATE DATABASE IF NOT EXISTS shoebill_gateway
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE shoebill_gateway;

-- =========================================================================
-- 1. identity 领域：用户、网关 Key
-- =========================================================================

CREATE TABLE IF NOT EXISTS users (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  user_code VARCHAR(64) NOT NULL COMMENT '稳定业务标识，不暴露自增主键',
  name VARCHAR(64) NOT NULL COMMENT '用户名称或业务标识',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 正常，disabled 停用',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_code (user_code),
  KEY idx_name (name),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户表（identity 领域）';

CREATE TABLE IF NOT EXISTS api_keys (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  api_key_code VARCHAR(64) NOT NULL COMMENT '网关 Key 稳定业务标识',
  user_id BIGINT NOT NULL COMMENT '所属用户 ID，由 identity 维护',
  name VARCHAR(64) NOT NULL COMMENT 'Key 备注名称',
  key_prefix VARCHAR(32) NOT NULL COMMENT 'Key 前缀，用于界面展示辨识',
  key_hash CHAR(64) NOT NULL COMMENT '网关 Key 的 SHA-256 十六进制哈希，不存明文',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active、disabled、deleted',
  last_used_time DATETIME NULL COMMENT '最近使用时间 yyyy-MM-dd HH:mm:ss',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_api_key_code (api_key_code),
  KEY idx_key_hash (key_hash),
  KEY idx_user_status (user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='网关 Key 表（identity 领域）：仅存哈希与前缀';

-- =========================================================================
-- 2. resourcegroup 领域：资源组、用户归组、模型权限与容量占比
-- =========================================================================

CREATE TABLE IF NOT EXISTS user_groups (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  group_code VARCHAR(64) NOT NULL COMMENT '资源组稳定业务标识',
  name VARCHAR(64) NOT NULL COMMENT '用户组名称，业务层查重',
  is_default TINYINT NOT NULL DEFAULT 0 COMMENT '是否内置默认组：1 是 0 否，业务层防删',
  default_user_queue_limit BIGINT NOT NULL DEFAULT 100 COMMENT '组默认单用户排队上限',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_group_code (group_code),
  KEY idx_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='资源组表（resourcegroup 领域）';

CREATE TABLE IF NOT EXISTS user_group_memberships (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  user_id BIGINT NOT NULL COMMENT '用户 ID',
  user_code VARCHAR(64) NOT NULL COMMENT '用户业务标识',
  group_id BIGINT NOT NULL COMMENT '所属资源组 ID',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_id (user_id),
  KEY idx_group_id (group_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户归组关系表（resourcegroup 领域）';

CREATE TABLE IF NOT EXISTS group_models (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  group_id BIGINT NOT NULL COMMENT '用户组 ID',
  model_id BIGINT NOT NULL COMMENT '供应商模型 ID',
  capacity_percent INT NOT NULL COMMENT '占模型总容量百分比（1~100），业务层校验总和不超过 100',
  user_concurrency_limit BIGINT NOT NULL COMMENT '单用户并发上限，最小为 1',
  user_queue_limit BIGINT NOT NULL DEFAULT 100 COMMENT '单用户排队上限，默认 100',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_group_model (group_id, model_id),
  KEY idx_model_id (model_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='资源组模型挂载表（resourcegroup 领域）';

-- =========================================================================
-- 3. supplier 领域：供应商、上游账号凭证、供应商模型、余额账本、订阅权益窗口
-- =========================================================================

CREATE TABLE IF NOT EXISTS providers (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  provider_code VARCHAR(64) NOT NULL COMMENT '供应商稳定业务标识',
  name VARCHAR(64) NOT NULL COMMENT '供应商名称，业务层查重',
  billing_mode VARCHAR(32) NOT NULL DEFAULT 'PAY_AS_YOU_GO' COMMENT '消费模式：PAY_AS_YOU_GO 或 SUBSCRIPTION',
  auth_type VARCHAR(32) NOT NULL DEFAULT 'API_KEY' COMMENT '鉴权方式：API_KEY 或 OAUTH',
  upstream_protocol VARCHAR(32) NOT NULL DEFAULT 'OPENAI_CHAT' COMMENT '上游协议：OPENAI_CHAT/OPENAI_RESPONSES/CODEX_RESPONSES/SYSTEM_ONE',
  base_url VARCHAR(255) NOT NULL COMMENT '上游基础 URL',
  supports_cancel TINYINT NOT NULL DEFAULT 1 COMMENT '是否支持中途取消：1 支持 0 不支持',
  price_multiplier DECIMAL(24, 6) NOT NULL DEFAULT 1.000000 COMMENT '供应商倍率，默认 1.000000',
  balance_scope_code VARCHAR(64) NOT NULL COMMENT '共享余额或权益主体标识',
  balance_usd DECIMAL(24, 6) NULL COMMENT '按量模式已结算可用余额快照（NULL 表示不限余额兼容存量）',
  overage_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '累计超额未覆盖金额（USD）',
  balance_seq BIGINT NOT NULL DEFAULT 0 COMMENT '单调递增账本序号，防止旧消息覆盖新余额',
  balance_paused TINYINT NOT NULL DEFAULT 0 COMMENT '是否因超额或对账异常暂停新预留：1 是 0 否',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 启用，disabled 停用',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_provider_code (provider_code),
  KEY idx_status (status),
  KEY idx_balance_scope (balance_scope_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='供应商表（supplier 领域）';

CREATE TABLE IF NOT EXISTS provider_keys (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  account_code VARCHAR(64) NOT NULL COMMENT '上游账号稳定业务标识',
  provider_id BIGINT NOT NULL COMMENT '所属供应商 ID',
  name VARCHAR(64) NOT NULL COMMENT '上游账号备注名',
  external_identity VARCHAR(128) NULL COMMENT '厂商账号唯一身份（OAuth 账号必填，API Key 为 NULL）',
  balance_scope_code VARCHAR(64) NOT NULL COMMENT '该账号所属余额或订阅权益共享主体标识',
  priority INT NOT NULL DEFAULT 100 COMMENT '调度优先级（数值越小优先级越高）',
  weight INT NOT NULL DEFAULT 100 COMMENT '同级负载均衡权重',
  max_concurrency BIGINT NULL COMMENT '单账号最大并发（NULL 表示不单设）',
  health_status VARCHAR(32) NOT NULL DEFAULT 'AVAILABLE' COMMENT '运行态：AVAILABLE/COOLDOWN/UNHEALTHY/INSUFFICIENT_BALANCE/QUOTA_EXHAUSTED/TOKEN_EXPIRED/DISABLED/PROBING',
  cooldown_until_time DATETIME NULL COMMENT '冷却截止时间 yyyy-MM-dd HH:mm:ss',
  consecutive_failures INT NOT NULL DEFAULT 0 COMMENT '连续建连/断流异常次数',
  local_spent_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '订阅账号本地累计折算消费金额（USD）',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '管理开关状态：active 启用，disabled 停用',
  deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0 有效 1 已删除',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_account_code (account_code),
  UNIQUE KEY uk_provider_identity (provider_id, external_identity),
  KEY idx_provider_status (provider_id, status),
  KEY idx_balance_scope (balance_scope_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='上游账号表（supplier 领域）';

CREATE TABLE IF NOT EXISTS upstream_credentials (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  credential_code VARCHAR(64) NOT NULL COMMENT '凭证稳定业务标识',
  account_code VARCHAR(64) NOT NULL COMMENT '所属账号业务标识（未删除凭证 1:1）',
  auth_type VARCHAR(32) NOT NULL DEFAULT 'API_KEY' COMMENT '鉴权类型：API_KEY 或 OAUTH',
  secret_ciphertext VARCHAR(4096) NOT NULL COMMENT '加密后的 API Key 或 Access Token',
  refresh_token_ciphertext VARCHAR(4096) NULL COMMENT '加密后的 OAuth Refresh Token',
  id_token_ciphertext VARCHAR(4096) NULL COMMENT '加密后的 OAuth ID Token',
  expires_time DATETIME NULL COMMENT '凭证过期时间 yyyy-MM-dd HH:mm:ss',
  version BIGINT NOT NULL DEFAULT 1 COMMENT '乐观锁版本号',
  credential_status VARCHAR(32) NOT NULL DEFAULT 'VALID' COMMENT '凭证状态：VALID/REFRESHING_FAILED/REAUTH_REQUIRED',
  last_refresh_time DATETIME NULL COMMENT '最近成功刷新时间 yyyy-MM-dd HH:mm:ss',
  last_refresh_error VARCHAR(255) NOT NULL DEFAULT '' COMMENT '最近刷新失败摘要（禁止含凭证）',
  deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0 有效 1 已删除',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_credential_code (credential_code),
  KEY idx_account_deleted (account_code, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='上游凭证独立表（supplier 领域）';

CREATE TABLE IF NOT EXISTS models (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  supplier_model_code VARCHAR(128) NOT NULL COMMENT '供应商模型唯一业务标识，格式建议 supplierCode/modelCode',
  model_code VARCHAR(128) NOT NULL COMMENT '对外模型标识（供应商内唯一）',
  provider_id BIGINT NOT NULL COMMENT '所属供应商 ID',
  upstream_model VARCHAR(128) NOT NULL COMMENT '转发给上游时的真实模型名称',
  priority INT NOT NULL DEFAULT 100 COMMENT '同模型跨供应商选择优先级（越小越优先）',
  total_concurrency BIGINT NOT NULL COMMENT '模型配置总并发阈值，最小为 1',
  total_rpm BIGINT NULL COMMENT '模型总 RPM 上限，NULL 表示不限',
  total_tpm BIGINT NULL COMMENT '模型总 TPM 上限，NULL 表示不限',
  max_output_tokens BIGINT NOT NULL COMMENT '默认最大输出 Token 数，用于未传 max_tokens 时估算',
  max_exec_seconds BIGINT NOT NULL DEFAULT 600 COMMENT '单请求最长执行秒数，默认 600 秒',
  default_user_concurrency BIGINT NOT NULL DEFAULT 50 COMMENT '默认组使用的单用户并发上限，最小 1',
  max_wait_seconds BIGINT NOT NULL DEFAULT 60 COMMENT '最长排队等待秒数，默认 60，最大 600',
  input_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '未命中缓存输入单价（USD/1M Tokens）',
  cached_input_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '缓存命中输入单价（USD/1M Tokens）',
  output_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '输出单价（USD/1M Tokens）',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 启用，disabled 停用',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_supplier_model_code (supplier_model_code),
  UNIQUE KEY uk_provider_model (provider_id, model_code),
  KEY idx_model_code (model_code),
  KEY idx_provider_id (provider_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='供应商模型表（supplier 领域）';

CREATE TABLE IF NOT EXISTS supplier_balance_ledger (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  settlement_key VARCHAR(128) NOT NULL COMMENT '幂等结算键',
  request_id VARCHAR(36) NULL COMMENT '关联客户端请求 UUID',
  attempt_id VARCHAR(64) NULL COMMENT '关联尝试 ID',
  provider_id BIGINT NOT NULL COMMENT '供应商 ID',
  account_id BIGINT NULL COMMENT '上游账号 ID',
  balance_scope_code VARCHAR(64) NOT NULL COMMENT '余额/权益主体标识',
  ledger_type VARCHAR(32) NOT NULL COMMENT '流水类型：TOPUP/API_SETTLE/SUBSCRIPTION_USAGE/RECONCILE_ADJUST/RESET',
  delta_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '余额变化金额（正加负减）',
  api_cost_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '按 API 价格计算的实际成本',
  user_cost_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '关联折算的用户花费金额',
  balance_after_usd DECIMAL(24, 6) NULL COMMENT '变动后剩余余额快照',
  overage_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '本次产生的超额未覆盖金额',
  ledger_seq BIGINT NOT NULL DEFAULT 0 COMMENT '主余额主体变动序号',
  remark VARCHAR(255) NOT NULL DEFAULT '' COMMENT '备注',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_settlement_key (settlement_key),
  KEY idx_scope_seq (balance_scope_code, ledger_seq),
  KEY idx_provider_time (provider_id, create_time),
  KEY idx_account_time (account_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='供应商余额与订阅本地消费持久账本（supplier 领域）';

CREATE TABLE IF NOT EXISTS upstream_entitlement_windows (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  balance_scope_code VARCHAR(64) NOT NULL COMMENT '共享权益主体标识',
  account_id BIGINT NOT NULL COMMENT '关联上游账号 ID',
  resource_code VARCHAR(128) NOT NULL COMMENT '权益资源维度（如 global / model_family）',
  window_code VARCHAR(32) NOT NULL COMMENT '窗口编码（如 5h / 1w / 1m）',
  unit VARCHAR(32) NOT NULL DEFAULT 'PERCENT' COMMENT '计量单位：PERCENT/TOKENS/REQUESTS/USD',
  used_value DECIMAL(24, 6) NULL COMMENT '已用数值（允许为空仅报百分比）',
  limit_value DECIMAL(24, 6) NULL COMMENT '窗口上限（允许为空）',
  used_percent DECIMAL(10, 4) NULL COMMENT '厂商已用百分比（0~100）',
  reset_time DATETIME NULL COMMENT '厂商重置时间 yyyy-MM-dd HH:mm:ss',
  observed_time DATETIME NULL COMMENT '最近观测时间 yyyy-MM-dd HH:mm:ss',
  source_type VARCHAR(32) NOT NULL DEFAULT 'MANUAL' COMMENT '观测来源：HEADER/API_POLL/MANUAL',
  status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE' COMMENT '状态：ACTIVE/EXHAUSTED/EXPIRED',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_scope_res_win (balance_scope_code, resource_code, window_code),
  KEY idx_account_id (account_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='订阅供应商权益窗口观测表（supplier 领域）';

-- =========================================================================
-- 4. consumption 领域：用户额度、使用记录、消费结算依据
-- =========================================================================

CREATE TABLE IF NOT EXISTS user_quotas (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  user_id BIGINT NOT NULL COMMENT '用户 ID',
  user_code VARCHAR(64) NOT NULL COMMENT '用户业务标识',
  quota_limit DECIMAL(24, 6) NULL COMMENT '美元花费额度上限（USD），NULL 表示不限额度',
  quota_period VARCHAR(16) NULL COMMENT '固定窗口周期：5h / 1w / 1m（30天），NULL 表示不限',
  quota_window_start_time DATETIME NULL COMMENT '当前额度窗口起点时间 yyyy-MM-dd HH:mm:ss',
  quota_used DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '当前窗口已结算花费快照（USD）',
  quota_reserved DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '当前进行中预留金额快照（USD）',
  overage_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '当前窗口超额未覆盖金额（USD）',
  paused_for_overage TINYINT NOT NULL DEFAULT 0 COMMENT '是否因超额暂停新预留：1 是 0 否',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_id (user_id),
  KEY idx_user_code (user_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户美元额度表（consumption 领域）';

CREATE TABLE IF NOT EXISTS usage_records (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  request_id VARCHAR(36) NOT NULL COMMENT '请求 UUID，唯一标识一次客户端请求',
  event_id VARCHAR(64) NULL COMMENT '触发写入的 TokenUsageRecorded 事件 ID',
  api_key_id BIGINT NULL COMMENT '网关 Key ID',
  api_key_code VARCHAR(64) NULL COMMENT '网关 Key 业务标识快照',
  key_prefix VARCHAR(32) NULL COMMENT '网关 Key 前缀快照',
  user_id BIGINT NULL COMMENT '用户 ID',
  user_code VARCHAR(64) NULL COMMENT '用户业务标识快照',
  username VARCHAR(64) NULL COMMENT '用户名快照',
  group_id BIGINT NULL COMMENT '资源组 ID',
  group_code VARCHAR(64) NULL COMMENT '资源组业务标识快照',
  group_name VARCHAR(64) NULL COMMENT '资源组名称快照',
  provider_id BIGINT NULL COMMENT '最终供应商 ID',
  supplier_code VARCHAR(64) NULL COMMENT '最终供应商业务标识快照',
  provider_name VARCHAR(64) NULL COMMENT '最终供应商名称快照',
  supports_cancel TINYINT NULL COMMENT '最终供应商是否支持中途取消',
  provider_key_id BIGINT NULL COMMENT '最终上游账号 ID',
  account_code VARCHAR(64) NULL COMMENT '最终上游账号业务标识快照',
  provider_key_name VARCHAR(64) NULL COMMENT '最终上游账号名称快照',
  model_id BIGINT NULL COMMENT '最终供应商模型 ID',
  model_code VARCHAR(128) NOT NULL DEFAULT '' COMMENT '最终供应商模型编码',
  requested_model VARCHAR(128) NOT NULL DEFAULT '' COMMENT '客户端原始提交的请求模型参数',
  reasoning_effort VARCHAR(32) NULL COMMENT '模型推理强度',
  create_time DATETIME NOT NULL COMMENT '请求到达时间 yyyy-MM-dd HH:mm:ss',
  finish_time DATETIME NULL COMMENT '终态时间 yyyy-MM-dd HH:mm:ss',
  disposition VARCHAR(32) NOT NULL COMMENT '处置结果：direct_allow/queued_allow/rejected/caller_cancelled/exec_timeout',
  reject_reason VARCHAR(48) NULL COMMENT '拒绝或失败原因码',
  trigger_condition VARCHAR(48) NULL COMMENT '触发限流排队条件码',
  http_status INT NOT NULL DEFAULT 200 COMMENT 'HTTP 响应码',
  error_code VARCHAR(16) NULL COMMENT '业务错误码（如 100005）',
  queue_wait_ms BIGINT NOT NULL DEFAULT 0 COMMENT '排队等待毫秒数',
  exec_duration_ms BIGINT NOT NULL DEFAULT 0 COMMENT '执行耗时毫秒数',
  input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '各次尝试汇总输入 Token 数（含缓存）',
  cached_input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '各次尝试汇总缓存命中输入 Token 数',
  output_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '各次尝试汇总输出 Token 数',
  api_cost_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT 'API 基础成本（USD）',
  price_multiplier DECIMAL(24, 6) NOT NULL DEFAULT 1.000000 COMMENT '最终使用的供应商倍率快照',
  cost_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '本次请求用户花费（USD）',
  settlement_status VARCHAR(32) NOT NULL DEFAULT 'SETTLED' COMMENT '结算状态：SETTLED/NO_CHARGE/PENDING_RECONCILE/OVERAGE_RECORDED',
  upstream_stopped TINYINT NULL COMMENT '取消或超时时上游是否停止：1 是 0 否 NULL 非此场景',
  attempt_count INT NOT NULL DEFAULT 0 COMMENT '上游尝试次数',
  is_success TINYINT NOT NULL DEFAULT 0 COMMENT '是否上游正常完成：1 是 0 否',
  instance_id VARCHAR(64) NOT NULL COMMENT '处理请求的网关实例 ID',
  PRIMARY KEY (id),
  UNIQUE KEY uk_request_id (request_id),
  KEY idx_create_time (create_time),
  KEY idx_user_time (user_id, create_time),
  KEY idx_group_model_time (group_id, model_id, create_time),
  KEY idx_key_time (api_key_id, create_time),
  KEY idx_provider_model_time (provider_id, model_id, create_time),
  KEY idx_disposition_time (disposition, create_time),
  KEY idx_settlement_status (settlement_status, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='请求使用记录表（consumption 领域）：含计价、结算与尝试汇总快照';

CREATE TABLE IF NOT EXISTS consumption_settlements (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  event_id VARCHAR(64) NOT NULL COMMENT '来源事件 ID',
  request_id VARCHAR(36) NOT NULL COMMENT '请求 UUID',
  attempt_id VARCHAR(64) NOT NULL COMMENT '尝试 ID',
  settlement_key VARCHAR(128) NOT NULL COMMENT '尝试级唯一结算键',
  user_id BIGINT NULL COMMENT '用户 ID',
  user_code VARCHAR(64) NULL COMMENT '用户业务标识',
  supplier_id BIGINT NULL COMMENT '供应商 ID',
  supplier_code VARCHAR(64) NULL COMMENT '供应商业务标识',
  model_id BIGINT NULL COMMENT '供应商模型 ID',
  model_code VARCHAR(128) NULL COMMENT '供应商模型编码',
  account_id BIGINT NULL COMMENT '上游账号 ID',
  account_code VARCHAR(64) NULL COMMENT '上游账号业务标识',
  supplier_type VARCHAR(32) NOT NULL DEFAULT 'API_KEY' COMMENT '供应商类型快照：API_KEY / SUBSCRIPTION',
  user_reservation_id VARCHAR(64) NULL COMMENT '用户额度预留标识',
  supplier_reservation_id VARCHAR(64) NULL COMMENT '供应商余额预留标识',
  input_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '计价锁定：输入单价',
  cached_input_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '计价锁定：缓存输入单价',
  output_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '计价锁定：输出单价',
  price_multiplier DECIMAL(24, 6) NOT NULL DEFAULT 1.000000 COMMENT '计价锁定：供应商倍率',
  input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '输入 Token',
  cached_input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '缓存命中输入 Token',
  output_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '输出 Token',
  zero_output_waived TINYINT NOT NULL DEFAULT 0 COMMENT '是否因零输出免除用户花费',
  api_cost_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT 'API 基础成本（USD）',
  user_cost_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '折算后用户花费（USD）',
  overage_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '未能覆盖的超额部分',
  fee_known TINYINT NOT NULL DEFAULT 1 COMMENT '费用是否已明确核实：1 是 0 待核算',
  settlement_status VARCHAR(32) NOT NULL COMMENT '状态：PENDING_SETTLE/PENDING_RECONCILE/SETTLED/RELEASED/OVERAGE',
  quota_window_start_time DATETIME NULL COMMENT '用户预留对应窗口起点',
  reconcile_note VARCHAR(255) NOT NULL DEFAULT '' COMMENT '核销说明',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_settlement_key (settlement_key),
  KEY idx_event_id (event_id),
  KEY idx_request_id (request_id),
  KEY idx_status_time (settlement_status, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='尝试级待结算明细与计价依据锁定表（consumption 领域）';

-- =========================================================================
-- 5. inference 领域：请求终态、上游尝试明细、Spring Modulith 事件注册表
-- =========================================================================

CREATE TABLE IF NOT EXISTS inference_requests (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  request_id VARCHAR(36) NOT NULL COMMENT '请求 UUID',
  requested_model VARCHAR(128) NOT NULL COMMENT '客户端提交的模型标识',
  scheduling_scope VARCHAR(32) NOT NULL COMMENT '调度范围：EXPLICIT_SUPPLIER_MODEL / AUTO_MODEL',
  user_id BIGINT NULL COMMENT '用户 ID',
  user_code VARCHAR(64) NULL COMMENT '用户业务标识',
  api_key_id BIGINT NULL COMMENT '网关 Key ID',
  api_key_code VARCHAR(64) NULL COMMENT '网关 Key 业务标识',
  group_id BIGINT NULL COMMENT '资源组 ID',
  group_code VARCHAR(64) NULL COMMENT '资源组业务标识',
  disposition VARCHAR(32) NOT NULL COMMENT '处置结果',
  reject_reason VARCHAR(48) NULL COMMENT '拒绝/失败原因',
  trigger_condition VARCHAR(48) NULL COMMENT '触发排队条件',
  http_status INT NOT NULL DEFAULT 200 COMMENT 'HTTP 状态码',
  error_code VARCHAR(16) NULL COMMENT '业务错误码',
  reasoning_effort VARCHAR(32) NULL COMMENT '推理强度',
  queue_wait_ms BIGINT NOT NULL DEFAULT 0 COMMENT '排队等待毫秒数',
  exec_duration_ms BIGINT NOT NULL DEFAULT 0 COMMENT '执行毫秒数',
  attempt_count INT NOT NULL DEFAULT 0 COMMENT '尝试总次数',
  first_token_received TINYINT NOT NULL DEFAULT 0 COMMENT '是否产生过首个有效 Token',
  final_supplier_code VARCHAR(64) NULL COMMENT '最终供应商编码',
  final_model_code VARCHAR(128) NULL COMMENT '最终供应商模型编码',
  final_account_code VARCHAR(64) NULL COMMENT '最终上游账号编码',
  input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '总输入 Token',
  cached_input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '总缓存输入 Token',
  output_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '总输出 Token',
  upstream_stopped TINYINT NULL COMMENT '取消或超时时上游是否停止',
  instance_id VARCHAR(64) NOT NULL COMMENT '实例 ID',
  create_time DATETIME NOT NULL COMMENT '请求到达时间 yyyy-MM-dd HH:mm:ss',
  finish_time DATETIME NULL COMMENT '终态时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_request_id (request_id),
  KEY idx_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='推理请求主状态表（inference 领域）';

CREATE TABLE IF NOT EXISTS inference_attempts (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  request_id VARCHAR(36) NOT NULL COMMENT '请求 UUID',
  attempt_id VARCHAR(64) NOT NULL COMMENT '尝试唯一标识',
  attempt_no INT NOT NULL COMMENT '第几次尝试（从 1 开始）',
  supplier_id BIGINT NULL COMMENT '供应商 ID',
  supplier_code VARCHAR(64) NULL COMMENT '供应商编码',
  model_id BIGINT NULL COMMENT '供应商模型 ID',
  model_code VARCHAR(128) NULL COMMENT '供应商模型编码',
  account_id BIGINT NULL COMMENT '上游账号 ID',
  account_code VARCHAR(64) NULL COMMENT '上游账号编码',
  first_token_received TINYINT NOT NULL DEFAULT 0 COMMENT '本次尝试是否收到首个有效 Token',
  status VARCHAR(32) NOT NULL COMMENT '尝试状态：SUCCEEDED/FAILED_PRE_FIRST_TOKEN/FAILED_POST_FIRST_TOKEN/CANCELLED/ABORTED_PRE_SEND',
  fail_reason VARCHAR(64) NULL COMMENT '失败或切换原因',
  http_status INT NULL COMMENT '上游 HTTP 状态码',
  input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '本次尝试输入 Token',
  cached_input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '本次尝试缓存输入 Token',
  output_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '本次尝试输出 Token',
  user_reservation_id VARCHAR(64) NULL COMMENT '关联用户额度预留 ID',
  supplier_reservation_id VARCHAR(64) NULL COMMENT '关联供应商余额预留 ID',
  fee_known TINYINT NOT NULL DEFAULT 1 COMMENT '本次尝试费用是否确认',
  start_time DATETIME NOT NULL COMMENT '尝试开始时间 yyyy-MM-dd HH:mm:ss',
  finish_time DATETIME NULL COMMENT '尝试结束时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_attempt_id (attempt_id),
  KEY idx_request_no (request_id, attempt_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='推理请求上游尝试明细表（inference 领域）';

CREATE TABLE IF NOT EXISTS EVENT_PUBLICATION (
  ID VARCHAR(36) NOT NULL COMMENT '事件发布 UUID',
  LISTENER_ID VARCHAR(512) NOT NULL COMMENT '监听器标识',
  EVENT_TYPE VARCHAR(512) NOT NULL COMMENT '事件类型全限定名',
  SERIALIZED_EVENT TEXT NOT NULL COMMENT '序列化事件 JSON，支持多尝试长负载',
  PUBLICATION_DATE TIMESTAMP(6) NOT NULL COMMENT '发布时间',
  COMPLETION_DATE TIMESTAMP(6) NULL DEFAULT NULL COMMENT '完成时间',
  PRIMARY KEY (ID),
  KEY EVENT_PUBLICATION_BY_COMPLETION_DATE_IDX (COMPLETION_DATE),
  KEY EVENT_PUBLICATION_SERIALIZED_PREFIX_IDX (SERIALIZED_EVENT(255))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='Spring Modulith JDBC 事务事件发布注册表';

-- =========================================================================
-- 6. settings 领域：全局运行参数 KV
-- =========================================================================

CREATE TABLE IF NOT EXISTS gateway_settings (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  setting_key VARCHAR(64) NOT NULL COMMENT '配置键名，业务层查重',
  setting_value VARCHAR(1024) NOT NULL COMMENT '配置值字符串',
  value_type VARCHAR(32) NOT NULL COMMENT '值类型：number 或 string',
  description VARCHAR(255) NOT NULL DEFAULT '' COMMENT '配置中文说明',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  UNIQUE KEY uk_setting_key (setting_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='网关全局运行参数表（settings 领域）';

-- =========================================================================
-- 幂等种子数据（仅缺失时写入，不覆盖管理员修改）
-- =========================================================================

INSERT INTO user_groups (id, group_code, name, is_default, default_user_queue_limit)
SELECT 1, 'default', '默认组', 1, 100 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM user_groups WHERE is_default = 1);

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'service_qps_limit', '500', 'number', '第一层单机 QPS 上限（每实例独立统计，超限直接 429 不排队）' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'service_qps_limit');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'grafana_embed_url', '', 'string', 'Grafana 匿名只读嵌入 URL，为空时大盘页展示配置提示' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'grafana_embed_url');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'grafana_quota_embed_url', '', 'string', '账号额度监控大盘 Grafana 匿名只读嵌入 URL，为空时展示内置聚合大盘' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'grafana_quota_embed_url');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'default_max_exec_seconds', '600', 'number', '默认单请求最长执行时间（秒），默认 600 秒' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'default_max_exec_seconds');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'default_max_wait_seconds', '60', 'number', '默认最长排队等待时间（秒），超时返回 429' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'default_max_wait_seconds');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'default_user_queue_limit', '100', 'number', '默认单用户排队上限，超出返回 429 排队已满' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'default_user_queue_limit');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'non_cancellable_hard_cap_seconds', '600', 'number', '不支持取消上游的后台续读硬上限（秒），到期强制断开释放并发' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'non_cancellable_hard_cap_seconds');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'starvation_protect_seconds', '10', 'number', '策略 A 饥饿保护触发等待阈值（秒），默认 10 秒' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'starvation_protect_seconds');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'max_attempts', '3', 'number', '单请求最大上游尝试次数（含首次），默认 3 次' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'max_attempts');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'affinity_ttl_seconds', '300', 'number', '会话负载亲和有效期（秒），默认 300 秒' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'affinity_ttl_seconds');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'account_429_cooldown_seconds', '60', 'number', '账号级 429 未携带 Retry-After 时的默认冷却秒数，默认 60 秒' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'account_429_cooldown_seconds');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'account_unhealthy_threshold', '3', 'number', '账号连续建连/首Token前断流进入 UNHEALTHY 的阈值，默认 3 次' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'account_unhealthy_threshold');

INSERT INTO gateway_settings (setting_key, setting_value, value_type, description)
SELECT 'account_probe_interval_seconds', '30', 'number', 'UNHEALTHY/冷却到期账号恢复探测间隔（秒），默认 30 秒' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM gateway_settings WHERE setting_key = 'account_probe_interval_seconds');
