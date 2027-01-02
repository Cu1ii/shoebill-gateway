package com.shoebill.supplier.internal.refresh;

/**
 * OAuth 凭证刷新延时任务消息（JSON 序列化，严禁包含任何明文或密文凭证）。
 */
public record CredentialRefreshRequested(
        String taskId,
        String credentialCode,
        long expectedVersion,
        String triggerType,
        int retryCount,
        long createdAtEpochMs,
        String operator
) {
    public static final String TRIGGER_AUTO = "AUTO";
    public static final String TRIGGER_MANUAL = "MANUAL";
    public static final String TRIGGER_COMPENSATE = "COMPENSATE";
}
