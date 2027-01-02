package com.shoebill.supplier.internal.service;

import com.shoebill.common.util.TimeFormats;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.supplier.dto.AccountHealthStatus;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.CredentialStatus;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.entity.ProviderKeyRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMeta;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 供应商账号跨实例共享运行态存储（Redis 主视图 + 失败计数 + 并发槽位 + 冷却/恢复版本保护）。
 * 规则：管理员 DISABLED 优先于任何自动恢复；过期事件（ts < state_ts）不得覆盖已确认的较新状态。
 */
@Component
public class SupplierHealthStore {

    private static final Logger log = LoggerFactory.getLogger(SupplierHealthStore.class);

    private final RedissonClient redissonClient;
    private final ProviderKeyMapper providerKeyMapper;
    private final UpstreamCredentialMapper credentialMapper;
    private final SettingsApi settingsApi;

    public SupplierHealthStore(
            RedissonClient redissonClient,
            ProviderKeyMapper providerKeyMapper,
            UpstreamCredentialMapper credentialMapper,
            SettingsApi settingsApi
    ) {
        this.redissonClient = redissonClient;
        this.providerKeyMapper = providerKeyMapper;
        this.credentialMapper = credentialMapper;
        this.settingsApi = settingsApi;
    }

    /**
     * 按独立维度判定账号当前有效状态：人工启停 > 凭证有效性 > 共享健康与冷却。
     * （权益状态通过 {@link SupplierReadRepository#isEntitlementExhausted(String)} 单独核验。）
     */
    public AccountHealthStatus resolveEffectiveStatus(AccountRecord account, CredentialMeta credential) {
        if (account == null || !"active".equals(account.status())) {
            return AccountHealthStatus.DISABLED;
        }
        if (account.healthStatus() == AccountHealthStatus.DISABLED) {
            return AccountHealthStatus.DISABLED;
        }
        LocalDateTime now = TimeFormats.now();
        if (credential == null
                || credential.credentialStatus() == CredentialStatus.REAUTH_REQUIRED
                || (credential.expiresTime() != null && !credential.expiresTime().isAfter(now))) {
            return AccountHealthStatus.TOKEN_EXPIRED;
        }
        try {
            RMap<String, String> map = redissonClient.getMap(accountHealthKey(account.accountCode()), StringCodec.INSTANCE);
            Map<String, String> state = map.getAll(java.util.Set.of("status", "cooldown_until_ms"));
            if (state != null && !state.isEmpty()) {
                String stRaw = state.get("status");
                if (stRaw != null && !stRaw.isBlank()) {
                    AccountHealthStatus st = AccountHealthStatus.valueOf(stRaw);
                    if (st == AccountHealthStatus.DISABLED) {
                        return AccountHealthStatus.DISABLED;
                    }
                    if (st == AccountHealthStatus.COOLDOWN) {
                        long until = parseLong(state.get("cooldown_until_ms"), 0L);
                        if (until > 0L && System.currentTimeMillis() >= until) {
                            return AccountHealthStatus.PROBING;
                        }
                    }
                    return st;
                }
            }
        } catch (Exception ex) {
            log.debug("Fallback to database health status for account={}: {}", account.accountCode(), ex.getMessage());
        }
        if (account.healthStatus() == AccountHealthStatus.COOLDOWN
                && account.cooldownUntilTime() != null
                && !account.cooldownUntilTime().isAfter(now)) {
            return AccountHealthStatus.PROBING;
        }
        return account.healthStatus();
    }

    public boolean isScopeExhausted(String balanceScopeCode) {
        if (balanceScopeCode == null || balanceScopeCode.isBlank()) {
            return false;
        }
        try {
            RMap<String, String> map = redissonClient.getMap(scopeHealthKey(balanceScopeCode), StringCodec.INSTANCE);
            String st = map.get("status");
            if (AccountHealthStatus.QUOTA_EXHAUSTED.name().equals(st)
                    || AccountHealthStatus.INSUFFICIENT_BALANCE.name().equals(st)) {
                long until = parseLong(map.get("until_ms"), 0L);
                if (until == 0L || System.currentTimeMillis() < until) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public long currentAccountConcurrency(String accountCode) {
        try {
            RAtomicLong counter = redissonClient.getAtomicLong(accountConcKey(accountCode));
            long v = counter.get();
            return Math.max(0L, v);
        } catch (Exception ex) {
            return 0L;
        }
    }

    public boolean tryIncrementAccountConcurrency(String accountCode, Long maxConcurrency) {
        if (maxConcurrency == null || maxConcurrency <= 0L) {
            try {
                RAtomicLong counter = redissonClient.getAtomicLong(accountConcKey(accountCode));
                counter.incrementAndGet();
                counter.expire(Duration.ofMinutes(30));
            } catch (Exception ignored) {
            }
            return true;
        }
        RAtomicLong counter = redissonClient.getAtomicLong(accountConcKey(accountCode));
        long next = counter.incrementAndGet();
        counter.expire(Duration.ofMinutes(30));
        if (next > maxConcurrency) {
            counter.decrementAndGet();
            return false;
        }
        return true;
    }

    public void decrementAccountConcurrency(String accountCode) {
        if (accountCode == null || accountCode.isBlank()) {
            return;
        }
        try {
            RAtomicLong counter = redissonClient.getAtomicLong(accountConcKey(accountCode));
            long after = counter.decrementAndGet();
            if (after < 0L) {
                counter.set(0L);
            }
        } catch (Exception ignored) {
        }
    }

    public void applyFeedback(
            long accountId,
            String accountCode,
            String balanceScopeCode,
            String category,
            Long retryAfterSeconds,
            long eventTsMs
    ) {
        ProviderKeyRow row = providerKeyMapper.selectById(accountId);
        if (row == null) {
            return;
        }
        // 管理员显式停用优先于任何自动状态变更
        if (!"active".equals(row.getStatus()) || AccountHealthStatus.DISABLED.name().equals(row.getHealthStatus())) {
            return;
        }
        RMap<String, String> redisState = redissonClient.getMap(accountHealthKey(accountCode), StringCodec.INSTANCE);
        long prevTs = parseLong(redisState.get("state_ts_ms"), 0L);
        if (eventTsMs > 0L && eventTsMs < prevTs) {
            return;
        }

        long cooldownSec = (retryAfterSeconds != null && retryAfterSeconds > 0L)
                ? retryAfterSeconds
                : settingsApi.current().account429CooldownSeconds();
        int unhealthyThreshold = Math.max(1, settingsApi.current().accountUnhealthyThreshold());

        switch (category) {
            case "SUCCESS" -> {
                markAccountHealth(accountId, accountCode, AccountHealthStatus.AVAILABLE, null, 0, eventTsMs);
            }
            case "AUTH_FAILED" -> {
                UpstreamCredentialRow cred = credentialMapper.selectActiveByAccountCode(row.getAccountCode());
                AuthType authType = cred == null ? AuthType.API_KEY : AuthType.fromRaw(cred.getAuthType());
                AccountHealthStatus next = authType == AuthType.OAUTH
                        ? AccountHealthStatus.TOKEN_EXPIRED
                        : AccountHealthStatus.DISABLED;
                markAccountHealth(accountId, accountCode, next, null, 0, eventTsMs);
            }
            case "ACCOUNT_429" -> {
                LocalDateTime until = TimeFormats.now().plusSeconds(cooldownSec);
                markAccountHealth(accountId, accountCode, AccountHealthStatus.COOLDOWN, until, 0, eventTsMs);
            }
            case "INSUFFICIENT_BALANCE" -> {
                markAccountHealth(accountId, accountCode, AccountHealthStatus.INSUFFICIENT_BALANCE, null, 0, eventTsMs);
                markScopeStatus(balanceScopeCode, AccountHealthStatus.INSUFFICIENT_BALANCE, 0L);
            }
            case "QUOTA_EXHAUSTED" -> {
                long untilMs = System.currentTimeMillis() + cooldownSec * 1000L;
                LocalDateTime until = TimeFormats.fromEpochMs(untilMs);
                markAccountHealth(accountId, accountCode, AccountHealthStatus.QUOTA_EXHAUSTED, until, 0, eventTsMs);
                markScopeStatus(balanceScopeCode, AccountHealthStatus.QUOTA_EXHAUSTED, untilMs);
            }
            case "CONNECT_OR_STREAM_ABORT" -> {
                int failures = (row.getConsecutiveFailures() == null ? 0 : row.getConsecutiveFailures()) + 1;
                if (failures >= unhealthyThreshold) {
                    long probeInterval = Math.max(5L, settingsApi.current().accountProbeIntervalSeconds());
                    LocalDateTime until = TimeFormats.now().plusSeconds(probeInterval);
                    markAccountHealth(accountId, accountCode, AccountHealthStatus.UNHEALTHY, until, failures, eventTsMs);
                } else {
                    providerKeyMapper.updateHealthState(accountId, row.getHealthStatus(), row.getCooldownUntilTime(), failures);
                }
            }
            default -> {
                // MODEL_OR_UNKNOWN_429 或不可分类错误不直接封禁单账号
            }
        }
    }

    public void markAccountHealth(
            long accountId,
            String accountCode,
            AccountHealthStatus status,
            LocalDateTime cooldownUntil,
            int consecutiveFailures,
            long stateTsMs
    ) {
        providerKeyMapper.updateHealthState(accountId, status.name(), cooldownUntil, consecutiveFailures);
        try {
            RMap<String, String> redisState = redissonClient.getMap(accountHealthKey(accountCode), StringCodec.INSTANCE);
            long ts = stateTsMs > 0L ? stateTsMs : System.currentTimeMillis();
            long untilMs = cooldownUntil == null ? 0L : TimeFormats.toEpochMs(cooldownUntil);
            redisState.putAll(Map.of(
                    "status", status.name(),
                    "cooldown_until_ms", String.valueOf(untilMs),
                    "state_ts_ms", String.valueOf(ts)
            ));
            redisState.expire(Duration.ofDays(7));
        } catch (Exception ex) {
            log.warn("Failed updating Redis health state for account={}", accountCode, ex);
        }
    }

    public void clearScopeStatus(String balanceScopeCode) {
        if (balanceScopeCode == null || balanceScopeCode.isBlank()) {
            return;
        }
        try {
            redissonClient.getMap(scopeHealthKey(balanceScopeCode), StringCodec.INSTANCE).delete();
        } catch (Exception ignored) {
        }
    }

    public void markScopeStatus(String balanceScopeCode, AccountHealthStatus status, long untilMs) {
        if (balanceScopeCode == null || balanceScopeCode.isBlank()) {
            return;
        }
        try {
            RMap<String, String> map = redissonClient.getMap(scopeHealthKey(balanceScopeCode), StringCodec.INSTANCE);
            map.putAll(Map.of(
                    "status", status.name(),
                    "until_ms", String.valueOf(untilMs),
                    "state_ts_ms", String.valueOf(System.currentTimeMillis())
            ));
            map.expire(Duration.ofDays(7));
        } catch (Exception ignored) {
        }
    }

    static String accountHealthKey(String accountCode) {
        return "shoebill:supplier:health:acc:" + accountCode;
    }

    static String scopeHealthKey(String balanceScopeCode) {
        return "shoebill:supplier:health:scope:" + balanceScopeCode;
    }

    static String accountConcKey(String accountCode) {
        return "shoebill:supplier:acc_conc:" + accountCode;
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
}
