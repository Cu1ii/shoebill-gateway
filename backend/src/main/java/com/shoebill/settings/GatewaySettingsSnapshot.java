package com.shoebill.settings;

import java.math.BigDecimal;
import java.util.Map;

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
