package com.shoebill.gateway.snapshot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.mapper.ApiKeyMapper;
import com.shoebill.gateway.mapper.GatewaySettingMapper;
import com.shoebill.gateway.mapper.GroupModelMapper;
import com.shoebill.gateway.mapper.ModelMapper;
import com.shoebill.gateway.mapper.ProviderKeyMapper;
import com.shoebill.gateway.mapper.ProviderMapper;
import com.shoebill.gateway.mapper.UserGroupMapper;
import com.shoebill.gateway.mapper.UserMapper;
import com.shoebill.gateway.mapper.entity.ApiKeyRow;
import com.shoebill.gateway.mapper.entity.GatewaySettingRow;
import com.shoebill.gateway.mapper.entity.GroupModelRow;
import com.shoebill.gateway.mapper.entity.ModelRow;
import com.shoebill.gateway.mapper.entity.ProviderKeyRow;
import com.shoebill.gateway.mapper.entity.ProviderRow;
import com.shoebill.gateway.mapper.entity.UserGroupRow;
import com.shoebill.gateway.mapper.entity.UserRow;
import com.shoebill.gateway.proxy.TokenSettlementMath;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.GroupModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.GroupPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.KeyIdentity;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ProviderKeyMeta;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.UpstreamKeyCredential;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.UserIdentity;
import com.shoebill.ratelimiter.CapacityMath;
import com.shoebill.ratelimiter.PolicyParams;
import com.shoebill.ratelimiter.ServiceQpsGuard;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ConfigSnapshotStore implements SmartInitializingSingleton, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ConfigSnapshotStore.class);

    private final DataInitializer dataInitializer;
    private final UserGroupMapper userGroupMapper;
    private final UserMapper userMapper;
    private final ApiKeyMapper apiKeyMapper;
    private final ProviderMapper providerMapper;
    private final ProviderKeyMapper providerKeyMapper;
    private final ModelMapper modelMapper;
    private final GroupModelMapper groupModelMapper;
    private final GatewaySettingMapper gatewaySettingMapper;
    private final ServiceQpsGuard serviceQpsGuard;
    private final RedissonClient redissonClient;
    private final ShoebillProperties properties;
    private final ObjectMapper objectMapper;

    private final AtomicReference<GatewayConfigSnapshot> current = new AtomicReference<>();
    private final AtomicLong versionGen = new AtomicLong(0L);
    private final ExecutorService reloadExecutor = Executors.newSingleThreadExecutor(r ->
            Thread.ofPlatform().daemon(true).name("shoebill-snapshot-reload").unstarted(r));
    private final Object rebuildLock = new Object();
    private volatile int topicListenerId = -1;

    public ConfigSnapshotStore(
            DataInitializer dataInitializer,
            UserGroupMapper userGroupMapper,
            UserMapper userMapper,
            ApiKeyMapper apiKeyMapper,
            ProviderMapper providerMapper,
            ProviderKeyMapper providerKeyMapper,
            ModelMapper modelMapper,
            GroupModelMapper groupModelMapper,
            GatewaySettingMapper gatewaySettingMapper,
            ServiceQpsGuard serviceQpsGuard,
            RedissonClient redissonClient,
            ShoebillProperties properties,
            ObjectMapper objectMapper
    ) {
        this.dataInitializer = dataInitializer;
        this.userGroupMapper = userGroupMapper;
        this.userMapper = userMapper;
        this.apiKeyMapper = apiKeyMapper;
        this.providerMapper = providerMapper;
        this.providerKeyMapper = providerKeyMapper;
        this.modelMapper = modelMapper;
        this.groupModelMapper = groupModelMapper;
        this.gatewaySettingMapper = gatewaySettingMapper;
        this.serviceQpsGuard = serviceQpsGuard;
        this.redissonClient = redissonClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterSingletonsInstantiated() {
        dataInitializer.ensureSeedData();
        reloadNow();
        subscribeReloadTopic();
    }

    private void subscribeReloadTopic() {
        try {
            RTopic topic = redissonClient.getTopic(properties.pubsub().configReloadChannel(), StringCodec.INSTANCE);
            this.topicListenerId = topic.addListener(String.class, (ch, msg) ->
                    reloadExecutor.execute(() -> {
                        try {
                            reloadNow();
                        } catch (Exception ex) {
                            log.error("Async config_reload snapshot refresh failed", ex);
                        }
                    }));
        } catch (Exception ex) {
            log.warn("Failed subscribing config_reload RTopic, relying on 30s fallback", ex);
        }
    }

    public GatewayConfigSnapshot get() {
        GatewayConfigSnapshot snap = current.get();
        if (snap == null) {
            throw new IllegalStateException("GatewayConfigSnapshot has not been initialized yet");
        }
        return snap;
    }

    public void reloadNow() {
        synchronized (rebuildLock) {
            SnapshotBuildResult built = buildSnapshot();
            long ver = versionGen.incrementAndGet();
            GatewayConfigSnapshot next = built.snapshotWithVersion(ver);
            GatewayConfigSnapshot prev = current.getAndSet(next);
            if (prev == null || prev.serviceQpsLimit().compareTo(next.serviceQpsLimit()) != 0) {
                serviceQpsGuard.updateQps(next.serviceQpsLimit());
                log.info("Updated ServiceQpsGuard rate to {} req/s (version={})", next.serviceQpsLimit(), ver);
            }
        }
    }

    public void publishConfigReload(String changedKeys, long targetId) {
        try {
            GatewayConfigSnapshot snap = current.get();
            String json = objectMapper.writeValueAsString(Map.of(
                    "event", "config_reload",
                    "changedKeys", changedKeys == null ? "" : changedKeys,
                    "targetId", targetId,
                    "sourceInstance", properties.instance().id(),
                    "fingerprint", snap == null ? "" : snap.fingerprint(),
                    "occurredAtEpochMs", System.currentTimeMillis()
            ));
            redissonClient.getTopic(properties.pubsub().configReloadChannel(), StringCodec.INSTANCE)
                    .publish(json);
        } catch (Exception ex) {
            log.warn("Failed publishing config_reload RTopic message; 30s fallback will converge", ex);
        }
    }

    @Scheduled(fixedDelayString = "${shoebill.pubsub.fingerprint-fallback-seconds:30}000")
    public void verifyFingerprintAndFallbackReload() {
        try {
            synchronized (rebuildLock) {
                GatewayConfigSnapshot existing = current.get();
                SnapshotBuildResult built = buildSnapshot();
                if (existing == null || !existing.fingerprint().equals(built.fingerprint())) {
                    long ver = versionGen.incrementAndGet();
                    GatewayConfigSnapshot next = built.snapshotWithVersion(ver);
                    current.set(next);
                    if (existing == null || existing.serviceQpsLimit().compareTo(next.serviceQpsLimit()) != 0) {
                        serviceQpsGuard.updateQps(next.serviceQpsLimit());
                    }
                    log.info("30s fingerprint fallback detected config diff and reloaded snapshot version={}", ver);
                }
            }
        } catch (Exception ex) {
            log.error("30s config fingerprint check failed", ex);
        }
    }

    public PolicyParams lookupPolicy(long userId, long groupId, long modelId) {
        GatewayConfigSnapshot snap = current.get();
        if (snap == null) {
            return null;
        }
        UserIdentity user = snap.byUserId().get(userId);
        if (user == null || !"active".equals(user.status())) {
            return null;
        }
        ModelPolicy model = snap.byModelId().get(modelId);
        if (model == null || !"active".equals(model.status())) {
            return null;
        }
        GroupModelPolicy gm = snap.findGroupModel(groupId, modelId);
        if (gm == null) {
            return null;
        }
        long userConc = gm.userConcurrencyLimit() > 0L ? gm.userConcurrencyLimit() : model.defaultUserConcurrency();
        long starvationMs = Math.max(1L, snap.starvationProtectSeconds()) * 1000L;
        return new PolicyParams(
                userConc,
                model.totalConcurrency(),
                gm.capacityPercent(),
                gm.groupRpm(),
                gm.groupTpm(),
                starvationMs
        );
    }

    private SnapshotBuildResult buildSnapshot() {
        List<UserGroupRow> groups = sorted(userGroupMapper.selectAll(), Comparator.comparing(UserGroupRow::getId));
        List<UserRow> users = sorted(userMapper.selectAll(), Comparator.comparing(UserRow::getId));
        List<ApiKeyRow> keys = sorted(apiKeyMapper.selectAllNonDeleted(), Comparator.comparing(ApiKeyRow::getId));
        List<ProviderRow> providers = sorted(providerMapper.selectAll(), Comparator.comparing(ProviderRow::getId));
        List<ProviderKeyRow> providerKeys = sorted(providerKeyMapper.selectAll(), Comparator.comparing(ProviderKeyRow::getId));
        List<ModelRow> models = sorted(modelMapper.selectAll(), Comparator.comparing(ModelRow::getId));
        List<GroupModelRow> groupModels = sorted(groupModelMapper.selectAll(), Comparator.comparing(GroupModelRow::getId));
        List<GatewaySettingRow> settingsRows = sorted(gatewaySettingMapper.selectAllForSnapshot(), Comparator.comparing(GatewaySettingRow::getId));

        Map<Long, GroupPolicy> groupMap = new HashMap<>();
        for (UserGroupRow g : groups) {
            groupMap.put(g.getId(), new GroupPolicy(
                    g.getId(),
                    g.getName(),
                    g.getIsDefault() != null && g.getIsDefault() == 1,
                    g.getDefaultUserQueueLimit() == null ? 100L : g.getDefaultUserQueueLimit()
            ));
        }

        Map<Long, UserIdentity> userMap = new HashMap<>();
        for (UserRow u : users) {
            GroupPolicy gp = groupMap.get(u.getGroupId());
            userMap.put(u.getId(), new UserIdentity(
                    u.getId(),
                    u.getName(),
                    u.getGroupId(),
                    gp == null ? "未知组" : gp.name(),
                    u.getStatus(),
                    u.getQuotaLimit(),
                    u.getQuotaPeriod(),
                    u.getQuotaWindowStartTime(),
                    u.getQuotaUsed() == null ? TokenSettlementMath.ZERO_USD : u.getQuotaUsed()
            ));
        }

        Map<String, KeyIdentity> keyMap = new HashMap<>();
        for (ApiKeyRow k : keys) {
            if (!"active".equals(k.getStatus())) {
                continue;
            }
            UserIdentity owner = userMap.get(k.getUserId());
            if (owner == null) {
                continue;
            }
            keyMap.put(k.getKeyHash(), new KeyIdentity(
                    k.getId(),
                    owner.userId(),
                    owner.groupId(),
                    k.getKeyPrefix(),
                    k.getStatus(),
                    owner.status()
            ));
        }

        Map<Long, ProviderRow> providerMap = new HashMap<>();
        for (ProviderRow p : providers) {
            providerMap.put(p.getId(), p);
        }
        Map<Long, List<String>> activeKeysByProvider = new HashMap<>();
        Map<Long, List<UpstreamKeyCredential>> activeKeyCredsByProvider = new HashMap<>();
        Map<Long, ProviderKeyMeta> byProviderKeyId = new HashMap<>();
        for (ProviderKeyRow pk : providerKeys) {
            String rawKey = pk.getApiKey() == null ? "" : pk.getApiKey();
            String keyMask = rawKey.length() >= 4 ? "****" + rawKey.substring(rawKey.length() - 4) : "****";
            String keyName = (pk.getName() == null || pk.getName().isBlank())
                    ? "key-" + pk.getId()
                    : pk.getName();
            byProviderKeyId.put(pk.getId(), new ProviderKeyMeta(
                    pk.getId(),
                    pk.getProviderId(),
                    keyName,
                    keyMask,
                    pk.getStatus()
            ));
            if ("active".equals(pk.getStatus())) {
                activeKeysByProvider.computeIfAbsent(pk.getProviderId(), id -> new ArrayList<>())
                        .add(rawKey);
                activeKeyCredsByProvider.computeIfAbsent(pk.getProviderId(), id -> new ArrayList<>())
                        .add(new UpstreamKeyCredential(pk.getId(), keyName, rawKey));
            }
        }

        Map<String, ModelPolicy> modelByCode = new HashMap<>();
        Map<Long, ModelPolicy> modelById = new HashMap<>();
        for (ModelRow m : models) {
            ProviderRow p = providerMap.get(m.getProviderId());
            boolean providerActive = p != null && "active".equals(p.getStatus());
            String effectiveStatus = ("active".equals(m.getStatus()) && providerActive) ? "active" : "disabled";
            List<String> upstreamKeys = activeKeysByProvider.getOrDefault(m.getProviderId(), List.of());
            List<UpstreamKeyCredential> upstreamCreds = activeKeyCredsByProvider.getOrDefault(m.getProviderId(), List.of());
            ModelPolicy mp = new ModelPolicy(
                    m.getId(),
                    m.getModelCode(),
                    m.getProviderId(),
                    p == null ? "unknown" : p.getName(),
                    p == null ? "" : p.getBaseUrl(),
                    p != null && p.getSupportsCancel() != null && p.getSupportsCancel() == 1,
                    m.getUpstreamModel(),
                    m.getTotalConcurrency(),
                    m.getTotalRpm(),
                    m.getTotalTpm(),
                    m.getMaxOutputTokens(),
                    m.getMaxExecSeconds(),
                    m.getDefaultUserConcurrency(),
                    m.getMaxWaitSeconds(),
                    m.getInputPricePerMillion() == null ? TokenSettlementMath.ZERO_USD : m.getInputPricePerMillion(),
                    m.getCachedInputPricePerMillion() == null
                            ? (m.getInputPricePerMillion() == null ? TokenSettlementMath.ZERO_USD : m.getInputPricePerMillion())
                            : m.getCachedInputPricePerMillion(),
                    m.getOutputPricePerMillion() == null ? TokenSettlementMath.ZERO_USD : m.getOutputPricePerMillion(),
                    effectiveStatus,
                    upstreamKeys,
                    upstreamCreds
            );
            modelByCode.put(mp.modelCode(), mp);
            modelById.put(mp.modelId(), mp);
        }

        Map<String, GroupModelPolicy> gmMap = new HashMap<>();
        List<GroupModelPolicy> gmList = new ArrayList<>();
        for (GroupModelRow gm : groupModels) {
            GroupPolicy gp = groupMap.get(gm.getGroupId());
            ModelPolicy mp = modelById.get(gm.getModelId());
            if (gp == null || mp == null) {
                continue;
            }
            BigDecimal pct = BigDecimal.valueOf(gm.getCapacityPercent());
            long confConc = CapacityMath.groupConfiguredConcurrency(mp.totalConcurrency(), pct);
            long gRpm = CapacityMath.groupRate(mp.totalRpm(), pct);
            long gTpm = CapacityMath.groupRate(mp.totalTpm(), pct);
            GroupModelPolicy policy = new GroupModelPolicy(
                    gm.getId(),
                    gm.getGroupId(),
                    gp.name(),
                    gm.getModelId(),
                    mp.modelCode(),
                    pct,
                    gm.getUserConcurrencyLimit(),
                    gm.getUserQueueLimit(),
                    confConc,
                    gRpm,
                    gTpm
            );
            gmMap.put(gm.getGroupId() + ":" + gm.getModelId(), policy);
            gmList.add(policy);
        }

        Map<String, String> settingsMap = new LinkedHashMap<>();
        for (GatewaySettingRow s : settingsRows) {
            settingsMap.put(s.getSettingKey(), s.getSettingValue() == null ? "" : s.getSettingValue());
        }

        BigDecimal qps = parsePositiveDecimal(settingsMap.get("service_qps_limit"),
                properties.ratelimiter().defaultServiceQps(), "service_qps_limit");
        String grafanaUrl = settingsMap.getOrDefault("grafana_embed_url", properties.grafana().embedUrl());
        String grafanaQuotaUrl = settingsMap.getOrDefault("grafana_quota_embed_url", properties.grafana().quotaEmbedUrl());
        long defMaxExec = parsePositiveLong(settingsMap.get("default_max_exec_seconds"),
                properties.ratelimiter().defaultMaxExecSeconds(), "default_max_exec_seconds");
        long defMaxWait = parsePositiveLong(settingsMap.get("default_max_wait_seconds"),
                properties.ratelimiter().defaultMaxWaitSeconds(), "default_max_wait_seconds");
        if (defMaxWait > 600L) {
            throw new IllegalStateException("default_max_wait_seconds must be <= 600");
        }
        long defQueueLimit = parsePositiveLong(settingsMap.get("default_user_queue_limit"),
                properties.ratelimiter().defaultUserQueueLimit(), "default_user_queue_limit");
        long hardCap = parsePositiveLong(settingsMap.get("non_cancellable_hard_cap_seconds"),
                properties.ratelimiter().nonCancellableHardCapSeconds(), "non_cancellable_hard_cap_seconds");
        long starvationSec = parsePositiveLong(settingsMap.get("starvation_protect_seconds"),
                properties.ratelimiter().starvationProtectSeconds(), "starvation_protect_seconds");

        String fp = computeFingerprint(groups, users, keys, providers, providerKeys, models, groupModels, settingsRows);
        return new SnapshotBuildResult(
                keyMap, userMap, groupMap, modelByCode, modelById, gmMap, gmList, byProviderKeyId, settingsMap,
                qps, grafanaUrl, grafanaQuotaUrl, defMaxExec, defMaxWait, defQueueLimit, hardCap, starvationSec, fp
        );
    }

    private static <T> List<T> sorted(List<T> input, Comparator<T> comparator) {
        List<T> copy = new ArrayList<>(input);
        copy.sort(comparator);
        return copy;
    }

    private static BigDecimal parsePositiveDecimal(String raw, BigDecimal fallback, String key) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        BigDecimal v = new BigDecimal(raw.trim());
        if (v.compareTo(BigDecimal.ONE) < 0) {
            throw new IllegalStateException(key + " must be >= 1, got " + raw);
        }
        return v;
    }

    private static long parsePositiveLong(String raw, long fallback, String key) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        long v = Long.parseLong(raw.trim());
        if (v < 1L) {
            throw new IllegalStateException(key + " must be >= 1, got " + raw);
        }
        return v;
    }

    private static String computeFingerprint(
            List<UserGroupRow> groups,
            List<UserRow> users,
            List<ApiKeyRow> keys,
            List<ProviderRow> providers,
            List<ProviderKeyRow> providerKeys,
            List<ModelRow> models,
            List<GroupModelRow> groupModels,
            List<GatewaySettingRow> settings
    ) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("[G]");
        for (UserGroupRow g : groups) {
            sb.append(g.getId()).append('|').append(n(g.getName())).append('|').append(n(g.getIsDefault()))
                    .append('|').append(n(g.getDefaultUserQueueLimit())).append(';');
        }
        sb.append("[U]");
        for (UserRow u : users) {
            sb.append(u.getId()).append('|').append(n(u.getName())).append('|').append(n(u.getGroupId()))
                    .append('|').append(n(u.getStatus())).append('|').append(n(u.getQuotaLimit()))
                    .append('|').append(n(u.getQuotaPeriod())).append('|').append(n(u.getQuotaUsed())).append(';');
        }
        sb.append("[K]");
        for (ApiKeyRow k : keys) {
            sb.append(k.getId()).append('|').append(n(k.getUserId())).append('|').append(n(k.getKeyHash()))
                    .append('|').append(n(k.getStatus())).append(';');
        }
        sb.append("[P]");
        for (ProviderRow p : providers) {
            sb.append(p.getId()).append('|').append(n(p.getName())).append('|').append(n(p.getBaseUrl()))
                    .append('|').append(n(p.getSupportsCancel())).append('|').append(n(p.getStatus())).append(';');
        }
        sb.append("[PK]");
        for (ProviderKeyRow pk : providerKeys) {
            sb.append(pk.getId()).append('|').append(n(pk.getProviderId())).append('|').append(n(pk.getName()))
                    .append('|').append(n(pk.getApiKey())).append('|').append(n(pk.getStatus())).append(';');
        }
        sb.append("[M]");
        for (ModelRow m : models) {
            sb.append(m.getId()).append('|').append(n(m.getModelCode())).append('|').append(n(m.getProviderId()))
                    .append('|').append(n(m.getUpstreamModel())).append('|').append(n(m.getTotalConcurrency()))
                    .append('|').append(n(m.getTotalRpm())).append('|').append(n(m.getTotalTpm()))
                    .append('|').append(n(m.getMaxOutputTokens())).append('|').append(n(m.getMaxExecSeconds()))
                    .append('|').append(n(m.getDefaultUserConcurrency())).append('|').append(n(m.getMaxWaitSeconds()))
                    .append('|').append(n(m.getInputPricePerMillion()))
                    .append('|').append(n(m.getCachedInputPricePerMillion()))
                    .append('|').append(n(m.getOutputPricePerMillion()))
                    .append('|').append(n(m.getStatus())).append(';');
        }
        sb.append("[GM]");
        for (GroupModelRow gm : groupModels) {
            sb.append(gm.getId()).append('|').append(n(gm.getGroupId())).append('|').append(n(gm.getModelId()))
                    .append('|').append(n(gm.getCapacityPercent())).append('|').append(n(gm.getUserConcurrencyLimit()))
                    .append('|').append(n(gm.getUserQueueLimit())).append(';');
        }
        sb.append("[S]");
        for (GatewaySettingRow s : settings) {
            sb.append(s.getId()).append('|').append(n(s.getSettingKey())).append('|').append(n(s.getSettingValue()))
                    .append('|').append(n(s.getValueType())).append(';');
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String n(Object val) {
        return val == null ? "<NULL>" : String.valueOf(val);
    }

    @Override
    public void destroy() {
        reloadExecutor.shutdownNow();
        if (topicListenerId != -1) {
            try {
                redissonClient.getTopic(properties.pubsub().configReloadChannel(), StringCodec.INSTANCE)
                        .removeListener(topicListenerId);
            } catch (Exception ignored) {
            }
        }
    }

    private record SnapshotBuildResult(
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
            String fingerprint
    ) {
        GatewayConfigSnapshot snapshotWithVersion(long ver) {
            return new GatewayConfigSnapshot(
                    byKeyHash, byUserId, byGroupId, byModelCode, byModelId, byGroupModel, allGroupModels,
                    byProviderKeyId, settings, serviceQpsLimit, grafanaEmbedUrl, grafanaQuotaEmbedUrl,
                    defaultMaxExecSeconds, defaultMaxWaitSeconds, defaultUserQueueLimit,
                    nonCancellableHardCapSeconds, starvationProtectSeconds, fingerprint, ver
            );
        }
    }
}
