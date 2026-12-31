-- Shoebill Gateway MVP MySQL 8.0 schema
-- Source: docs/MVP-TechDesign-v0.1.md Chapter 2

CREATE DATABASE IF NOT EXISTS shoebill_gateway
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;

USE shoebill_gateway;

CREATE TABLE IF NOT EXISTS user_groups (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  name VARCHAR(64) NOT NULL COMMENT '用户组名称，由业务层查重',
  is_default TINYINT NOT NULL DEFAULT 0 COMMENT '是否内置默认组：1 是 0 否，业务层防删',
  default_user_queue_limit BIGINT NOT NULL DEFAULT 100 COMMENT '组默认单用户排队上限',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户组表：承载模型权限与容量百分比归属';

CREATE TABLE IF NOT EXISTS users (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  name VARCHAR(64) NOT NULL COMMENT '用户名称或业务标识',
  group_id BIGINT NOT NULL COMMENT '所属用户组 ID，关联 user_groups.id，由业务层维护',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 正常，disabled 停用',
  quota_limit DECIMAL(24, 6) NULL COMMENT '美元花费额度上限（USD），NULL 表示不限额度，基准 1.000000 美元',
  quota_period VARCHAR(16) NULL COMMENT '额度固定窗口周期：5h 或 1w 或 1m（30 天），NULL 表示未启用',
  quota_window_start_time DATETIME NULL COMMENT '当前额度窗口起点时间 yyyy-MM-dd HH:mm:ss',
  quota_used DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '当前窗口已花费金额快照（USD），由异步消息回写',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_group_id (group_id),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户表：保存用户分组与美元花费额度配置快照';

CREATE TABLE IF NOT EXISTS api_keys (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  user_id BIGINT NOT NULL COMMENT '所属用户 ID，关联 users.id，由业务层维护',
  name VARCHAR(64) NOT NULL COMMENT 'Key 备注名称',
  key_prefix VARCHAR(32) NOT NULL COMMENT 'Key 前缀，用于界面展示辨识',
  key_hash CHAR(64) NOT NULL COMMENT '网关 Key 的 SHA-256 十六进制哈希，不存明文',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active、disabled、deleted',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_key_hash (key_hash),
  KEY idx_user_status (user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='网关 Key 表：仅存哈希与前缀，模型权限归口用户组';

CREATE TABLE IF NOT EXISTS providers (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  name VARCHAR(64) NOT NULL COMMENT '供应商名称，业务层查重',
  protocol VARCHAR(32) NOT NULL DEFAULT 'openai_compatible' COMMENT '上游协议类型码，当前为 openai_compatible',
  base_url VARCHAR(255) NOT NULL COMMENT '上游 OpenAI 兼容接口基础 URL',
  supports_cancel TINYINT NOT NULL DEFAULT 1 COMMENT '是否支持中途取消：1 支持 0 不支持',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 启用，disabled 停用',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='上游供应商表：保存接入协议、地址与取消能力配置';

CREATE TABLE IF NOT EXISTS provider_keys (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  provider_id BIGINT NOT NULL COMMENT '所属供应商 ID，关联 providers.id，由业务层维护',
  name VARCHAR(64) NOT NULL COMMENT '上游 Key 备注名',
  api_key VARCHAR(512) NOT NULL COMMENT '上游真实密钥，管理接口严禁回显明文',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 启用，disabled 停用',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_provider_status (provider_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='上游密钥表：一个供应商可配置多把真实 Key 轮询使用';

CREATE TABLE IF NOT EXISTS models (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  model_code VARCHAR(128) NOT NULL COMMENT '网关对外模型标识，业务层查重',
  provider_id BIGINT NOT NULL COMMENT '唯一对应的上游供应商 ID，关联 providers.id',
  upstream_model VARCHAR(128) NOT NULL COMMENT '转发给上游时使用的真实模型名称',
  total_concurrency BIGINT NOT NULL COMMENT '模型配置总并发阈值，最小为 1',
  total_rpm BIGINT NULL COMMENT '模型总 RPM 上限，NULL 表示不限',
  total_tpm BIGINT NULL COMMENT '模型总 TPM 上限，NULL 表示不限',
  max_output_tokens BIGINT NOT NULL COMMENT '默认最大输出 Token 数，用于未传 max_tokens 时估算',
  max_exec_seconds BIGINT NOT NULL DEFAULT 600 COMMENT '单请求最长执行秒数，默认 600 秒',
  default_user_concurrency BIGINT NOT NULL DEFAULT 50 COMMENT '默认组使用的单用户并发上限，最小 1',
  max_wait_seconds BIGINT NOT NULL DEFAULT 60 COMMENT '最长排队等待秒数，默认 60，最大 600',
  input_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '未命中缓存输入单价（美元/1M Tokens）',
  cached_input_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '缓存命中输入单价（美元/1M Tokens）',
  output_price_per_million DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '输出单价（美元/1M Tokens）',
  status VARCHAR(32) NOT NULL DEFAULT 'active' COMMENT '状态：active 启用，disabled 停用',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_model_code (model_code),
  KEY idx_provider_id (provider_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='对外模型表：配置模型供应商映射与总并发、RPM、TPM 阈值';

CREATE TABLE IF NOT EXISTS group_models (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  group_id BIGINT NOT NULL COMMENT '用户组 ID，关联 user_groups.id，由业务层维护',
  model_id BIGINT NOT NULL COMMENT '模型 ID，关联 models.id，由业务层维护',
  capacity_percent INT NOT NULL COMMENT '占模型总容量百分比（1~100），业务层校验总和不超过 100',
  user_concurrency_limit BIGINT NOT NULL COMMENT '单用户并发上限，最小为 1',
  user_queue_limit BIGINT NOT NULL DEFAULT 100 COMMENT '单用户排队上限，默认 100',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_group_model (group_id, model_id),
  KEY idx_model_id (model_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户组模型挂载表：按百分比硬隔离模型容量并配置单用户上限';

CREATE TABLE IF NOT EXISTS gateway_settings (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  setting_key VARCHAR(64) NOT NULL COMMENT '配置键名，业务层查重',
  setting_value VARCHAR(1024) NOT NULL COMMENT '配置值字符串，按 value_type 解析',
  value_type VARCHAR(32) NOT NULL COMMENT '值类型：number 或 string',
  description VARCHAR(255) NOT NULL DEFAULT '' COMMENT '配置中文说明',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间 yyyy-MM-dd HH:mm:ss',
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间 yyyy-MM-dd HH:mm:ss',
  PRIMARY KEY (id),
  KEY idx_setting_key (setting_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='网关全局运行参数表：存储支持热更新的 KV 配置';

CREATE TABLE IF NOT EXISTS usage_records (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键 ID',
  request_id VARCHAR(36) NOT NULL COMMENT '请求 UUID，业务层保证唯一',
  api_key_id BIGINT NULL COMMENT '网关 Key ID，未识别出 Key 时为 NULL',
  user_id BIGINT NULL COMMENT '用户 ID，未识别用户时为 NULL',
  group_id BIGINT NULL COMMENT '用户组 ID，未识别用户组时为 NULL',
  provider_id BIGINT NULL COMMENT '供应商 ID，未匹配模型时为 NULL',
  provider_key_id BIGINT NULL COMMENT '上游账号 Key ID，未发起上游调用或历史记录为 NULL',
  provider_key_name VARCHAR(64) NULL COMMENT '上游账号 Key 名称快照',
  model_id BIGINT NULL COMMENT '模型 ID，未匹配模型时为 NULL',
  model_code VARCHAR(128) NOT NULL DEFAULT '' COMMENT '请求模型标识快照',
  reasoning_effort VARCHAR(32) NULL COMMENT '请求指定的模型推理强度（如 low/medium/high/xhigh），未指定为 NULL',
  create_time DATETIME NOT NULL COMMENT '请求到达时间 yyyy-MM-dd HH:mm:ss',
  finish_time DATETIME NULL COMMENT '记录终态生成时间 yyyy-MM-dd HH:mm:ss',
  disposition VARCHAR(32) NOT NULL COMMENT '处置结果：direct_allow、queued_allow、rejected、caller_cancelled、exec_timeout',
  reject_reason VARCHAR(48) NULL COMMENT '内部拒绝原因码，无则 NULL，故障统一记 dependency_unavailable',
  trigger_condition VARCHAR(48) NULL COMMENT '触发条件码（6 类之一），无则 NULL',
  queue_wait_ms BIGINT NOT NULL DEFAULT 0 COMMENT '排队等待毫秒数',
  exec_duration_ms BIGINT NOT NULL DEFAULT 0 COMMENT '放行后占用上游并发直至释放的毫秒数',
  input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '输入 Token 数',
  cached_input_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '命中上游上下文缓存的输入 Token 数（已包含在 input_tokens 内）',
  output_tokens BIGINT NOT NULL DEFAULT 0 COMMENT '输出 Token 数',
  cost_usd DECIMAL(24, 6) NOT NULL DEFAULT 0.000000 COMMENT '本次请求实际花费（USD），同时为扣减用户额度的金额',
  upstream_stopped TINYINT NULL COMMENT '取消或超时时上游是否停止：1 是 0 否 NULL 非此场景',
  is_success TINYINT NOT NULL DEFAULT 0 COMMENT '是否上游正常完成：1 是 0 否',
  instance_id VARCHAR(64) NOT NULL COMMENT '处理请求的网关实例 ID',
  PRIMARY KEY (id),
  KEY idx_request_id (request_id),
  KEY idx_create_time (create_time),
  KEY idx_user_time (user_id, create_time),
  KEY idx_group_model_time (group_id, model_id, create_time),
  KEY idx_key_time (api_key_id, create_time),
  KEY idx_provider_model_time (provider_id, model_id, create_time),
  KEY idx_disposition_time (disposition, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='使用记录表：每次请求终态异步写入，不存提示词内容';

-- Idempotent seed data: built-in default user group
INSERT INTO user_groups (id, name, is_default, default_user_queue_limit)
SELECT 1, '默认组', 1, 100 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM user_groups WHERE is_default = 1);

-- Idempotent seed data: 7 gateway settings (never overwrite admin-modified values)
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
