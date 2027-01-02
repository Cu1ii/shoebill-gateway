-- SUB-002 存量库迁移：拆分供应商 billing_mode / auth_type / upstream_protocol，
-- 并将上游凭证从 provider_keys 迁移到独立表 upstream_credentials。
-- 迁移时明文密钥以 'plain:' 前缀暂存，应用启动后由 CredentialPlaintextMigrator 加密回写。

ALTER TABLE providers
  ADD COLUMN billing_mode VARCHAR(32) NOT NULL DEFAULT 'PAY_AS_YOU_GO' COMMENT '消费模式：PAY_AS_YOU_GO 或 SUBSCRIPTION' AFTER name,
  ADD COLUMN auth_type VARCHAR(32) NOT NULL DEFAULT 'API_KEY' COMMENT '鉴权方式：API_KEY 或 OAUTH' AFTER billing_mode,
  ADD COLUMN upstream_protocol VARCHAR(32) NOT NULL DEFAULT 'OPENAI_CHAT' COMMENT '上游协议：OPENAI_CHAT/OPENAI_RESPONSES/CODEX_RESPONSES/SYSTEM_ONE' AFTER auth_type;

UPDATE providers p
SET billing_mode = CASE
    WHEN UPPER(p.supplier_type) = 'SUBSCRIPTION' THEN 'SUBSCRIPTION'
    ELSE 'PAY_AS_YOU_GO'
  END,
  auth_type = CASE
    WHEN EXISTS (
      SELECT 1 FROM provider_keys pk
      WHERE pk.provider_id = p.id
        AND UPPER(pk.auth_type) IN ('OAUTH', 'OAUTH_TOKEN')
    ) THEN 'OAUTH'
    ELSE 'API_KEY'
  END,
  upstream_protocol = CASE
    WHEN UPPER(p.protocol) IN ('OPENAI_RESPONSES', 'RESPONSES') THEN 'OPENAI_RESPONSES'
    WHEN UPPER(p.protocol) IN ('CODEX_RESPONSES', 'CODEX') THEN 'CODEX_RESPONSES'
    WHEN UPPER(p.protocol) IN ('SYSTEM_ONE', 'SYSTEMONE') THEN 'SYSTEM_ONE'
    ELSE 'OPENAI_CHAT'
  END;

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

INSERT INTO upstream_credentials (
  credential_code, account_code, auth_type, secret_ciphertext,
  expires_time, version, credential_status, last_refresh_error, deleted, create_time, update_time
)
SELECT
  CONCAT('cred_mig_', pk.id),
  pk.account_code,
  CASE
    WHEN UPPER(pk.auth_type) IN ('OAUTH', 'OAUTH_TOKEN') THEN 'OAUTH'
    ELSE 'API_KEY'
  END,
  CONCAT('plain:', pk.api_key),
  pk.credential_expires_time,
  1,
  'VALID',
  '',
  0,
  pk.create_time,
  pk.update_time
FROM provider_keys pk
WHERE NOT EXISTS (
  SELECT 1 FROM upstream_credentials uc
  WHERE uc.account_code = pk.account_code AND uc.deleted = 0
);

ALTER TABLE provider_keys
  ADD COLUMN external_identity VARCHAR(128) NULL COMMENT '厂商账号唯一身份（OAuth 账号必填，API Key 为 NULL）' AFTER name,
  ADD COLUMN deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0 有效 1 已删除' AFTER status,
  ADD UNIQUE KEY uk_provider_identity (provider_id, external_identity);

ALTER TABLE provider_keys
  DROP COLUMN api_key,
  DROP COLUMN auth_type,
  DROP COLUMN credential_expires_time;

ALTER TABLE providers
  DROP COLUMN supplier_type,
  DROP COLUMN protocol;
