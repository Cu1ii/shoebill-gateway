package com.shoebill.gateway.snapshot;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public record GatewayConfigSnapshot(
        Map<String, KeyIdentity> byKeyHash,
        Map<Long, UserIdentity> byUserId,
        Map<Long, GroupPolicy> byGroupId,
        Map<String, ModelPolicy> byModelCode,
        Map<Long, ModelPolicy> byModelId,
        Map<String, GroupModelPolicy> byGroupModel,
        List<GroupModelPolicy> allGroupModels,
        Map<Long, ProviderKeyMeta> byProviderKeyId,
        Map<String, String> settings,
        BigDecimal serviceQpsLimit,
        String grafanaEmbedUrl,
        String grafanaQuotaEmbedUrl,
        long defaultMaxExecSeconds,
        long defaultMaxWaitSeconds,
        long defaultUserQueueLimit,
        long nonCancellableHardCapSeconds,
        long starvationProtectSeconds,
        String fingerprint,
        long version
) {
    public GatewayConfigSnapshot(
            Map<String, KeyIdentity> byKeyHash,
            Map<Long, UserIdentity> byUserId,
            Map<Long, GroupPolicy> byGroupId,
            Map<String, ModelPolicy> byModelCode,
            Map<Long, ModelPolicy> byModelId,
            Map<String, GroupModelPolicy> byGroupModel,
            List<GroupModelPolicy> allGroupModels,
            Map<String, String> settings,
            BigDecimal serviceQpsLimit,
            String grafanaEmbedUrl,
            long defaultMaxExecSeconds,
            long defaultMaxWaitSeconds,
            long defaultUserQueueLimit,
            long nonCancellableHardCapSeconds,
            long starvationProtectSeconds,
            String fingerprint,
            long version
    ) {
        this(byKeyHash, byUserId, byGroupId, byModelCode, byModelId, byGroupModel, allGroupModels,
                Map.of(), settings, serviceQpsLimit, grafanaEmbedUrl, "",
                defaultMaxExecSeconds, defaultMaxWaitSeconds, defaultUserQueueLimit,
                nonCancellableHardCapSeconds, starvationProtectSeconds, fingerprint, version);
    }

    public GatewayConfigSnapshot {
        byKeyHash = Map.copyOf(byKeyHash);
        byUserId = Map.copyOf(byUserId);
        byGroupId = Map.copyOf(byGroupId);
        byModelCode = Map.copyOf(byModelCode);
        byModelId = Map.copyOf(byModelId);
        byGroupModel = Map.copyOf(byGroupModel);
        allGroupModels = List.copyOf(allGroupModels);
        byProviderKeyId = byProviderKeyId == null ? Map.of() : Map.copyOf(byProviderKeyId);
        settings = Map.copyOf(settings);
        grafanaQuotaEmbedUrl = grafanaQuotaEmbedUrl == null ? "" : grafanaQuotaEmbedUrl;
    }

    public GroupModelPolicy findGroupModel(long groupId, long modelId) {
        return byGroupModel.get(groupId + ":" + modelId);
    }

    public record KeyIdentity(
            long apiKeyId,
            long userId,
            long groupId,
            String keyPrefix,
            String keyStatus,
            String userStatus
    ) {}

    public record UserIdentity(
            long userId,
            String username,
            long groupId,
            String groupName,
            String status,
            BigDecimal quotaLimit,
            String quotaPeriod,
            LocalDateTime quotaWindowStartTime,
            BigDecimal quotaUsed
    ) {
        public UserIdentity {
            quotaUsed = quotaUsed == null ? BigDecimal.ZERO.setScale(6) : quotaUsed;
        }
    }

    public record GroupPolicy(
            long groupId,
            String name,
            boolean isDefault,
            long defaultUserQueueLimit
    ) {}

    public record UpstreamKeyCredential(
            long keyId,
            String name,
            String apiKey
    ) {}

    public record ProviderKeyMeta(
            long keyId,
            long providerId,
            String name,
            String keyMask,
            String status
    ) {}

    public record ModelPolicy(
            long modelId,
            String modelCode,
            long providerId,
            String providerName,
            String baseUrl,
            boolean supportsCancel,
            String upstreamModel,
            long totalConcurrency,
            Long totalRpm,
            Long totalTpm,
            long maxOutputTokens,
            long maxExecSeconds,
            long defaultUserConcurrency,
            long maxWaitSeconds,
            BigDecimal inputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            BigDecimal outputPricePerMillion,
            String status,
            List<String> activeUpstreamKeys,
            List<UpstreamKeyCredential> activeUpstreamKeyCredentials
    ) {
        public ModelPolicy(
                long modelId,
                String modelCode,
                long providerId,
                String providerName,
                String baseUrl,
                boolean supportsCancel,
                String upstreamModel,
                long totalConcurrency,
                Long totalRpm,
                Long totalTpm,
                long maxOutputTokens,
                long maxExecSeconds,
                long defaultUserConcurrency,
                long maxWaitSeconds,
                BigDecimal inputPricePerMillion,
                BigDecimal cachedInputPricePerMillion,
                BigDecimal outputPricePerMillion,
                String status,
                List<String> activeUpstreamKeys
        ) {
            this(modelId, modelCode, providerId, providerName, baseUrl, supportsCancel, upstreamModel,
                    totalConcurrency, totalRpm, totalTpm, maxOutputTokens, maxExecSeconds,
                    defaultUserConcurrency, maxWaitSeconds, inputPricePerMillion,
                    cachedInputPricePerMillion, outputPricePerMillion, status,
                    activeUpstreamKeys, synthesizeCredentials(activeUpstreamKeys));
        }

        public ModelPolicy {
            inputPricePerMillion = inputPricePerMillion == null ? BigDecimal.ZERO : inputPricePerMillion;
            cachedInputPricePerMillion = cachedInputPricePerMillion == null ? inputPricePerMillion : cachedInputPricePerMillion;
            outputPricePerMillion = outputPricePerMillion == null ? BigDecimal.ZERO : outputPricePerMillion;
            activeUpstreamKeys = activeUpstreamKeys == null ? List.of() : List.copyOf(activeUpstreamKeys);
            activeUpstreamKeyCredentials = activeUpstreamKeyCredentials == null
                    ? synthesizeCredentials(activeUpstreamKeys)
                    : List.copyOf(activeUpstreamKeyCredentials);
        }

        private static List<UpstreamKeyCredential> synthesizeCredentials(List<String> rawKeys) {
            if (rawKeys == null || rawKeys.isEmpty()) {
                return List.of();
            }
            List<UpstreamKeyCredential> list = new ArrayList<>(rawKeys.size());
            for (int i = 0; i < rawKeys.size(); i++) {
                list.add(new UpstreamKeyCredential(0L, "key-" + (i + 1), rawKeys.get(i)));
            }
            return List.copyOf(list);
        }
    }

    public record GroupModelPolicy(
            long id,
            long groupId,
            String groupName,
            long modelId,
            String modelCode,
            BigDecimal capacityPercent,
            long userConcurrencyLimit,
            long userQueueLimit,
            long groupConfiguredConc,
            long groupRpm,
            long groupTpm
    ) {}
}
