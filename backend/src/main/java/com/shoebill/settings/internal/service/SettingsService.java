package com.shoebill.settings.internal.service;

import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.pubsub.ConfigReloadBroadcaster;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.web.BizException;
import com.shoebill.settings.dto.GatewaySettingsSnapshot;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.settings.dto.SettingsUpdatedEvent;
import com.shoebill.settings.internal.admin.SettingsDtos.GatewaySettingsDto;
import com.shoebill.settings.internal.admin.SettingsDtos.SettingsUpdateReq;
import com.shoebill.settings.internal.mapper.GatewaySettingMapper;
import com.shoebill.settings.internal.mapper.entity.GatewaySettingRow;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 网关全局 KV 配置核心服务：负责配置种子初始化、强类型快照构建、更新参数合法性校验、
 * 本地热更新事件发布（{@link SettingsUpdatedEvent}）与基于 Pub/Sub 的多实例广播通知，
 * 并通过定时指纹比对兜底同步，保证多实例配置最终一致。
 */
@Service
public class SettingsService implements SettingsApi, SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(SettingsService.class);
    private static final Set<String> VALID_KEYS = Set.of(
            "service_qps_limit",
            "grafana_embed_url",
            "grafana_quota_embed_url",
            "default_max_exec_seconds",
            "default_max_wait_seconds",
            "default_user_queue_limit",
            "non_cancellable_hard_cap_seconds",
            "starvation_protect_seconds",
            "max_attempts",
            "affinity_ttl_seconds",
            "account_429_cooldown_seconds",
            "account_unhealthy_threshold",
            "account_probe_interval_seconds"
    );

    private final GatewaySettingMapper settingMapper;
    private final ShoebillProperties properties;
    private final ConfigReloadBroadcaster reloadBroadcaster;
    private final ApplicationEventPublisher eventPublisher;

    private final AtomicReference<GatewaySettingsSnapshot> current = new AtomicReference<>();
    private final AtomicLong versionGen = new AtomicLong(0L);
    private final Object rebuildLock = new Object();

    public SettingsService(
            GatewaySettingMapper settingMapper,
            ShoebillProperties properties,
            ConfigReloadBroadcaster reloadBroadcaster,
            ApplicationEventPublisher eventPublisher
    ) {
        this.settingMapper = settingMapper;
        this.properties = properties;
        this.reloadBroadcaster = reloadBroadcaster;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public void afterSingletonsInstantiated() {
        ensureSeedSettings();
        reloadNow();
        reloadBroadcaster.registerListener(msg -> reloadNow());
    }

    @Override
    public GatewaySettingsSnapshot current() {
        GatewaySettingsSnapshot snap = current.get();
        if (snap == null) {
            throw new IllegalStateException("Settings snapshot not initialized yet");
        }
        return snap;
    }

    /**
     * 立即重建配置快照；当内容指纹变化时发布本地 {@link SettingsUpdatedEvent}。
     */
    @Override
    public void reloadNow() {
        synchronized (rebuildLock) {
            GatewaySettingsSnapshot prev = current.get();
            GatewaySettingsSnapshot next = buildSnapshot(versionGen.incrementAndGet());
            current.set(next);
            if (prev == null || !prev.fingerprint().equals(next.fingerprint())) {
                eventPublisher.publishEvent(new SettingsUpdatedEvent(next));
            }
        }
    }

    /**
     * 定时比对数据库与内存快照指纹，作为 Pub/Sub 通知丢失时的多实例兜底同步机制。
     */
    @Scheduled(fixedDelayString = "${shoebill.pubsub.fingerprint-fallback-seconds:30}000")
    public void verifyFingerprintAndFallbackReload() {
        try {
            synchronized (rebuildLock) {
                GatewaySettingsSnapshot prev = current.get();
                GatewaySettingsSnapshot candidate = buildSnapshot(0L);
                if (prev == null || !prev.fingerprint().equals(candidate.fingerprint())) {
                    GatewaySettingsSnapshot next = buildSnapshot(versionGen.incrementAndGet());
                    current.set(next);
                    eventPublisher.publishEvent(new SettingsUpdatedEvent(next));
                    log.info("30s fingerprint fallback reloaded settings snapshot version={}", next.version());
                }
            }
        } catch (Exception ex) {
            log.error("30s settings fingerprint check failed", ex);
        }
    }

    public GatewaySettingsDto getSettingsDto() {
        GatewaySettingsSnapshot s = current();
        boolean tokenConfigured = properties.security() != null
                && properties.security().adminToken() != null
                && !properties.security().adminToken().isBlank();
        return new GatewaySettingsDto(
                s.serviceQpsLimit().longValue(),
                s.grafanaEmbedUrl(),
                s.grafanaQuotaEmbedUrl(),
                s.defaultMaxExecSeconds(),
                s.defaultMaxWaitSeconds(),
                s.defaultUserQueueLimit(),
                s.nonCancellableHardCapSeconds(),
                s.starvationProtectSeconds(),
                s.maxAttempts(),
                s.affinityTtlSeconds(),
                s.account429CooldownSeconds(),
                s.accountUnhealthyThreshold(),
                s.accountProbeIntervalSeconds(),
                properties.instance().id(),
                tokenConfigured
        );
    }

    /**
     * 校验并持久化配置变更，随后刷新本地快照并向其他实例发送 Pub/Sub 重载广播。
     */
    public GatewaySettingsDto updateSettings(SettingsUpdateReq req) {
        if (req == null) {
            throw invalid("设置参数不能为空");
        }
        Map<String, Object> patch = req.toMap();
        validatePatch(patch);
        for (Map.Entry<String, Object> entry : patch.entrySet()) {
            String key = entry.getKey();
            String value = String.valueOf(entry.getValue());
            GatewaySettingRow existing = settingMapper.selectByKey(key);
            if (existing == null) {
                GatewaySettingRow row = new GatewaySettingRow();
                row.setSettingKey(key);
                row.setSettingValue(value);
                row.setValueType((key.contains("url")) ? "string" : "number");
                row.setDescription("");
                settingMapper.insert(row);
            } else {
                settingMapper.updateValueByKey(key, value);
            }
        }
        reloadNow();
        reloadBroadcaster.publish("settings", 0L, current().fingerprint());
        return getSettingsDto();
    }

    /**
     * 校验配置键白名单、数值类型与取值范围（如等待时长 1~600 秒、最大尝试次数 1~10 次）及 Grafana URL 格式。
     */
    public void validatePatch(Map<String, Object> patch) {
        if (patch == null) {
            throw invalid("设置参数不能为空");
        }
        for (Map.Entry<String, Object> entry : patch.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (key == null || !VALID_KEYS.contains(key)) {
                throw invalid("不支持的设置项: " + key);
            }
            if (value == null) {
                throw invalid("设置值不能为空: " + key);
            }
            if ("grafana_embed_url".equals(key) || "grafana_quota_embed_url".equals(key)) {
                if (!(value instanceof String url) || !isHttpUrl(url)) {
                    throw invalid(key + " 须为空串或以 http://、https:// 开头");
                }
            } else {
                if (!(value instanceof Number number)) {
                    throw invalid("设置项须为数字: " + key);
                }
                long longValue = number.longValue();
                if (longValue < 1L) {
                    throw invalid("设置项须 >= 1: " + key);
                }
                if ("default_max_wait_seconds".equals(key) && longValue > 600L) {
                    throw invalid("default_max_wait_seconds 须在 1~600 之间");
                }
                if ("max_attempts".equals(key) && longValue > 10L) {
                    throw invalid("max_attempts 须在 1~10 之间");
                }
            }
        }
    }

    private void ensureSeedSettings() {
        ShoebillProperties.Routing routing = properties.routing();
        ShoebillProperties.Supplier supplier = properties.supplier();
        List<SeedSetting> seeds = List.of(
                new SeedSetting("service_qps_limit",
                        properties.ratelimiter().defaultServiceQps().stripTrailingZeros().toPlainString(),
                        "number", "第一层单机 QPS 上限"),
                new SeedSetting("grafana_embed_url",
                        properties.grafana().embedUrl(), "string", "Grafana 匿名只读嵌入 URL"),
                new SeedSetting("grafana_quota_embed_url",
                        properties.grafana().quotaEmbedUrl(), "string", "账号额度大盘 Grafana URL"),
                new SeedSetting("default_max_exec_seconds",
                        String.valueOf(properties.ratelimiter().defaultMaxExecSeconds()),
                        "number", "默认单请求最长执行时间（秒）"),
                new SeedSetting("default_max_wait_seconds",
                        String.valueOf(properties.ratelimiter().defaultMaxWaitSeconds()),
                        "number", "默认最长排队等待时间（秒）"),
                new SeedSetting("default_user_queue_limit",
                        String.valueOf(properties.ratelimiter().defaultUserQueueLimit()),
                        "number", "默认单用户排队上限"),
                new SeedSetting("non_cancellable_hard_cap_seconds",
                        String.valueOf(properties.ratelimiter().nonCancellableHardCapSeconds()),
                        "number", "不支持取消上游的后台续读硬上限（秒）"),
                new SeedSetting("starvation_protect_seconds",
                        String.valueOf(properties.ratelimiter().starvationProtectSeconds()),
                        "number", "策略 A 饥饿保护触发等待阈值（秒）"),
                new SeedSetting("max_attempts",
                        String.valueOf(routing == null ? 3 : routing.maxAttempts()),
                        "number", "单请求最大上游尝试次数（含首次）"),
                new SeedSetting("affinity_ttl_seconds",
                        String.valueOf(routing == null ? 300L : routing.affinityTtlSeconds()),
                        "number", "会话负载亲和有效期（秒）"),
                new SeedSetting("account_429_cooldown_seconds",
                        String.valueOf(supplier == null ? 60L : supplier.account429DefaultCooldownSeconds()),
                        "number", "账号级 429 默认冷却秒数"),
                new SeedSetting("account_unhealthy_threshold",
                        String.valueOf(supplier == null ? 3 : supplier.accountUnhealthyThreshold()),
                        "number", "账号连续建连/断流异常进入 UNHEALTHY 的阈值"),
                new SeedSetting("account_probe_interval_seconds",
                        String.valueOf(supplier == null ? 30L : supplier.accountProbeIntervalSeconds()),
                        "number", "异常账号恢复探测间隔（秒）")
        );
        for (SeedSetting seed : seeds) {
            if (settingMapper.selectByKey(seed.key()) == null) {
                GatewaySettingRow row = new GatewaySettingRow();
                row.setSettingKey(seed.key());
                row.setSettingValue(seed.value());
                row.setValueType(seed.valueType());
                row.setDescription(seed.description());
                settingMapper.insert(row);
            }
        }
    }

    private GatewaySettingsSnapshot buildSnapshot(long version) {
        List<GatewaySettingRow> rows = settingMapper.selectAll().stream()
                .sorted(Comparator.comparing(GatewaySettingRow::getSettingKey))
                .toList();
        Map<String, String> map = new LinkedHashMap<>();
        StringBuilder fpSource = new StringBuilder();
        for (GatewaySettingRow row : rows) {
            String val = row.getSettingValue() == null ? "" : row.getSettingValue();
            map.put(row.getSettingKey(), val);
            fpSource.append(row.getSettingKey()).append('=').append(val).append(';');
        }
        ShoebillProperties.Routing routing = properties.routing();
        ShoebillProperties.Supplier supplier = properties.supplier();
        return new GatewaySettingsSnapshot(
                parseDecimal(map.get("service_qps_limit"), properties.ratelimiter().defaultServiceQps()),
                map.getOrDefault("grafana_embed_url", properties.grafana().embedUrl()),
                map.getOrDefault("grafana_quota_embed_url", properties.grafana().quotaEmbedUrl()),
                parseLong(map.get("default_max_exec_seconds"), properties.ratelimiter().defaultMaxExecSeconds()),
                parseLong(map.get("default_max_wait_seconds"), properties.ratelimiter().defaultMaxWaitSeconds()),
                parseLong(map.get("default_user_queue_limit"), properties.ratelimiter().defaultUserQueueLimit()),
                parseLong(map.get("non_cancellable_hard_cap_seconds"), properties.ratelimiter().nonCancellableHardCapSeconds()),
                parseLong(map.get("starvation_protect_seconds"), properties.ratelimiter().starvationProtectSeconds()),
                (int) parseLong(map.get("max_attempts"), routing == null ? 3L : routing.maxAttempts()),
                parseLong(map.get("affinity_ttl_seconds"), routing == null ? 300L : routing.affinityTtlSeconds()),
                parseLong(map.get("account_429_cooldown_seconds"), supplier == null ? 60L : supplier.account429DefaultCooldownSeconds()),
                (int) parseLong(map.get("account_unhealthy_threshold"), supplier == null ? 3L : supplier.accountUnhealthyThreshold()),
                parseLong(map.get("account_probe_interval_seconds"), supplier == null ? 30L : supplier.accountProbeIntervalSeconds()),
                map,
                CodeGenerator.sha256Hex(fpSource.toString()),
                version
        );
    }

    private static BigDecimal parseDecimal(String raw, BigDecimal fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return new BigDecimal(raw.trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static long parseLong(String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static boolean isHttpUrl(String value) {
        String trimmed = value.trim();
        return trimmed.isEmpty() || trimmed.startsWith("http://") || trimmed.startsWith("https://");
    }

    private static BizException invalid(String message) {
        return new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, message);
    }

    private record SeedSetting(String key, String value, String valueType, String description) {}
}
