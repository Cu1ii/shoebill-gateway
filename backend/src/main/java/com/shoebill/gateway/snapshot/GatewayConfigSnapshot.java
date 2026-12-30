package com.shoebill.gateway.snapshot;

import java.math.BigDecimal;
import java.time.LocalDateTime;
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
    public GatewayConfigSnapshot {
        byKeyHash = Map.copyOf(byKeyHash);
        byUserId = Map.copyOf(byUserId);
        byGroupId = Map.copyOf(byGroupId);
        byModelCode = Map.copyOf(byModelCode);
        byModelId = Map.copyOf(byModelId);
        byGroupModel = Map.copyOf(byGroupModel);
        allGroupModels = List.copyOf(allGroupModels);
        settings = Map.copyOf(settings);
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
            List<String> activeUpstreamKeys
    ) {
        public ModelPolicy {
            inputPricePerMillion = inputPricePerMillion == null ? BigDecimal.ZERO : inputPricePerMillion;
            cachedInputPricePerMillion = cachedInputPricePerMillion == null ? inputPricePerMillion : cachedInputPricePerMillion;
            outputPricePerMillion = outputPricePerMillion == null ? BigDecimal.ZERO : outputPricePerMillion;
            activeUpstreamKeys = activeUpstreamKeys == null ? List.of() : List.copyOf(activeUpstreamKeys);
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
