package com.shoebill.settings.internal.admin;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.LinkedHashMap;
import java.util.Map;

public final class SettingsDtos {
    private SettingsDtos() {}

    public record GatewaySettingsDto(
            @JsonProperty("service_qps_limit") Long serviceQpsLimit,
            @JsonProperty("grafana_embed_url") String grafanaEmbedUrl,
            @JsonProperty("grafana_quota_embed_url") String grafanaQuotaEmbedUrl,
            @JsonProperty("default_max_exec_seconds") Long defaultMaxExecSeconds,
            @JsonProperty("default_max_wait_seconds") Long defaultMaxWaitSeconds,
            @JsonProperty("default_user_queue_limit") Long defaultUserQueueLimit,
            @JsonProperty("non_cancellable_hard_cap_seconds") Long nonCancellableHardCapSeconds,
            @JsonProperty("starvation_protect_seconds") Long starvationProtectSeconds,
            @JsonProperty("max_attempts") Integer maxAttempts,
            @JsonProperty("affinity_ttl_seconds") Long affinityTtlSeconds,
            @JsonProperty("account_429_cooldown_seconds") Long account429CooldownSeconds,
            @JsonProperty("account_unhealthy_threshold") Integer accountUnhealthyThreshold,
            @JsonProperty("account_probe_interval_seconds") Long accountProbeIntervalSeconds,
            String instanceId,
            boolean adminTokenConfigured
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SettingsUpdateReq(
            @JsonProperty("service_qps_limit") Long serviceQpsLimit,
            @JsonProperty("grafana_embed_url") String grafanaEmbedUrl,
            @JsonProperty("grafana_quota_embed_url") String grafanaQuotaEmbedUrl,
            @JsonProperty("default_max_exec_seconds") Long defaultMaxExecSeconds,
            @JsonProperty("default_max_wait_seconds") Long defaultMaxWaitSeconds,
            @JsonProperty("default_user_queue_limit") Long defaultUserQueueLimit,
            @JsonProperty("non_cancellable_hard_cap_seconds") Long nonCancellableHardCapSeconds,
            @JsonProperty("starvation_protect_seconds") Long starvationProtectSeconds,
            @JsonProperty("max_attempts") Integer maxAttempts,
            @JsonProperty("affinity_ttl_seconds") Long affinityTtlSeconds,
            @JsonProperty("account_429_cooldown_seconds") Long account429CooldownSeconds,
            @JsonProperty("account_unhealthy_threshold") Integer accountUnhealthyThreshold,
            @JsonProperty("account_probe_interval_seconds") Long accountProbeIntervalSeconds
    ) {
        public SettingsUpdateReq(
                Long serviceQpsLimit,
                String grafanaEmbedUrl,
                String grafanaQuotaEmbedUrl,
                Long defaultMaxExecSeconds,
                Long defaultMaxWaitSeconds,
                Long defaultUserQueueLimit,
                Long nonCancellableHardCapSeconds,
                Long starvationProtectSeconds
        ) {
            this(serviceQpsLimit, grafanaEmbedUrl, grafanaQuotaEmbedUrl,
                    defaultMaxExecSeconds, defaultMaxWaitSeconds, defaultUserQueueLimit,
                    nonCancellableHardCapSeconds, starvationProtectSeconds,
                    null, null, null, null, null);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> values = new LinkedHashMap<>();
            if (serviceQpsLimit != null) values.put("service_qps_limit", serviceQpsLimit);
            if (grafanaEmbedUrl != null) values.put("grafana_embed_url", grafanaEmbedUrl);
            if (grafanaQuotaEmbedUrl != null) values.put("grafana_quota_embed_url", grafanaQuotaEmbedUrl);
            if (defaultMaxExecSeconds != null) values.put("default_max_exec_seconds", defaultMaxExecSeconds);
            if (defaultMaxWaitSeconds != null) values.put("default_max_wait_seconds", defaultMaxWaitSeconds);
            if (defaultUserQueueLimit != null) values.put("default_user_queue_limit", defaultUserQueueLimit);
            if (nonCancellableHardCapSeconds != null) values.put("non_cancellable_hard_cap_seconds", nonCancellableHardCapSeconds);
            if (starvationProtectSeconds != null) values.put("starvation_protect_seconds", starvationProtectSeconds);
            if (maxAttempts != null) values.put("max_attempts", maxAttempts);
            if (affinityTtlSeconds != null) values.put("affinity_ttl_seconds", affinityTtlSeconds);
            if (account429CooldownSeconds != null) values.put("account_429_cooldown_seconds", account429CooldownSeconds);
            if (accountUnhealthyThreshold != null) values.put("account_unhealthy_threshold", accountUnhealthyThreshold);
            if (accountProbeIntervalSeconds != null) values.put("account_probe_interval_seconds", accountProbeIntervalSeconds);
            return values;
        }
    }
}
