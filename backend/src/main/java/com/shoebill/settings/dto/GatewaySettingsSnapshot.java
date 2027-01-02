package com.shoebill.settings.dto;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 网关全局 KV 配置的不可变快照，包含解析后的强类型配置项、原始键值对、内容指纹与版本号。
 */
public record GatewaySettingsSnapshot(
        BigDecimal serviceQpsLimit,
        String grafanaEmbedUrl,
        String grafanaQuotaEmbedUrl,
        long defaultMaxExecSeconds,
        long defaultMaxWaitSeconds,
        long defaultUserQueueLimit,
        long nonCancellableHardCapSeconds,
        long starvationProtectSeconds,
        int maxAttempts,
        long affinityTtlSeconds,
        long account429CooldownSeconds,
        int accountUnhealthyThreshold,
        long accountProbeIntervalSeconds,
        Map<String, String> rawSettings,
        String fingerprint,
        long version
) {
    public GatewaySettingsSnapshot {
        rawSettings = rawSettings == null ? Map.of() : Map.copyOf(rawSettings);
    }
}
