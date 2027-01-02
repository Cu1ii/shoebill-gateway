package com.shoebill.supplier.internal.service;

import com.shoebill.common.pubsub.ConfigReloadBroadcaster;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.supplier.AccountHealthStatus;
import com.shoebill.supplier.AuthType;
import com.shoebill.supplier.BillingMode;
import com.shoebill.supplier.CredentialStatus;
import com.shoebill.supplier.ProviderAccountSummary;
import com.shoebill.supplier.SupplierModelView;
import com.shoebill.supplier.UpstreamProtocol;
import com.shoebill.supplier.internal.crypto.CredentialCipher;
import com.shoebill.supplier.internal.mapper.ModelMapper;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.ProviderMapper;
import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.entity.ModelRow;
import com.shoebill.supplier.internal.mapper.entity.ProviderKeyRow;
import com.shoebill.supplier.internal.mapper.entity.ProviderRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 供应商静态配置快照：保存供应商、模型和账号元数据；真实凭证仅在 supplier 内部读取，严禁向外部领域暴露。
 */
@Component
public class SupplierSnapshotStore implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(SupplierSnapshotStore.class);
    private static final BigDecimal ZERO_USD = BigDecimal.ZERO.setScale(6);

    private final ProviderMapper providerMapper;
    private final ProviderKeyMapper providerKeyMapper;
    private final UpstreamCredentialMapper credentialMapper;
    private final CredentialCipher credentialCipher;
    private final ModelMapper modelMapper;
    private final ConfigReloadBroadcaster reloadBroadcaster;

    private final AtomicReference<Snapshot> current = new AtomicReference<>();
    private final AtomicLong versionGen = new AtomicLong(0L);
    private final Object rebuildLock = new Object();

    public SupplierSnapshotStore(
            ProviderMapper providerMapper,
            ProviderKeyMapper providerKeyMapper,
            UpstreamCredentialMapper credentialMapper,
            CredentialCipher credentialCipher,
            ModelMapper modelMapper,
            ConfigReloadBroadcaster reloadBroadcaster
    ) {
        this.providerMapper = providerMapper;
        this.providerKeyMapper = providerKeyMapper;
        this.credentialMapper = credentialMapper;
        this.credentialCipher = credentialCipher;
        this.modelMapper = modelMapper;
        this.reloadBroadcaster = reloadBroadcaster;
    }

    @Override
    public void afterSingletonsInstantiated() {
        reloadNow();
        reloadBroadcaster.registerListener(msg -> reloadNow());
    }

    public Snapshot get() {
        Snapshot snap = current.get();
        if (snap == null) {
            throw new IllegalStateException("SupplierSnapshot not initialized yet");
        }
        return snap;
    }

    public void reloadNow() {
        synchronized (rebuildLock) {
            Snapshot next = buildSnapshot(versionGen.incrementAndGet());
            current.set(next);
        }
    }

    public void publishReload(String changedKeys, long targetId) {
        reloadNow();
        Snapshot snap = current.get();
        reloadBroadcaster.publish(changedKeys, targetId, snap == null ? "" : snap.fingerprint());
    }

    @Scheduled(fixedDelayString = "${shoebill.pubsub.fingerprint-fallback-seconds:30}000")
    public void verifyFingerprintAndFallbackReload() {
        try {
            synchronized (rebuildLock) {
                Snapshot existing = current.get();
                Snapshot candidate = buildSnapshot(0L);
                if (existing == null || !existing.fingerprint().equals(candidate.fingerprint())) {
                    Snapshot next = buildSnapshot(versionGen.incrementAndGet());
                    current.set(next);
                    log.info("30s fingerprint fallback reloaded supplier snapshot version={}", next.version());
                }
            }
        } catch (Exception ex) {
            log.error("30s supplier snapshot fingerprint check failed", ex);
        }
    }

    private Snapshot buildSnapshot(long version) {
        List<ProviderRow> providers = providerMapper.selectAll().stream()
                .sorted(Comparator.comparing(ProviderRow::getId))
                .toList();
        List<ProviderKeyRow> keys = providerKeyMapper.selectAll().stream()
                .sorted(Comparator.comparing(ProviderKeyRow::getPriority, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(ProviderKeyRow::getId))
                .toList();
        List<ModelRow> models = modelMapper.selectAll().stream()
                .sorted(Comparator.comparing(ModelRow::getPriority, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(ModelRow::getId))
                .toList();

        Map<Long, ProviderInternal> providersById = new HashMap<>();
        for (ProviderRow p : providers) {
            BillingMode bm = BillingMode.fromRaw(p.getBillingMode());
            AuthType at = AuthType.fromRaw(p.getAuthType());
            UpstreamProtocol up = UpstreamProtocol.fromRaw(p.getUpstreamProtocol());
            String code = (p.getProviderCode() == null || p.getProviderCode().isBlank())
                    ? "sup_" + p.getId()
                    : p.getProviderCode();
            String scopeCode = (p.getBalanceScopeCode() == null || p.getBalanceScopeCode().isBlank())
                    ? code
                    : p.getBalanceScopeCode();
            BigDecimal mult = p.getPriceMultiplier() == null ? BigDecimal.ONE.setScale(6) : p.getPriceMultiplier();
            providersById.put(p.getId(), new ProviderInternal(
                    p.getId(),
                    code,
                    p.getName(),
                    bm,
                    at,
                    up,
                    p.getBaseUrl(),
                    p.getSupportsCancel() != null && p.getSupportsCancel() == 1,
                    mult,
                    scopeCode,
                    p.getBalanceUsd(),
                    p.getOverageUsd() == null ? ZERO_USD : p.getOverageUsd(),
                    p.getBalanceSeq() == null ? 0L : p.getBalanceSeq(),
                    p.getBalancePaused() != null && p.getBalancePaused() == 1,
                    p.getStatus()
            ));
        }

        Map<String, UpstreamCredentialRow> credsByAccount = new HashMap<>();
        for (UpstreamCredentialRow c : credentialMapper.selectAllActive()) {
            credsByAccount.put(c.getAccountCode(), c);
        }

        Map<Long, List<AccountInternal>> accountsByProviderId = new HashMap<>();
        Map<String, AccountInternal> accountsByCode = new HashMap<>();
        Map<Long, AccountInternal> accountsById = new HashMap<>();
        List<ProviderAccountSummary> accountSummaries = new ArrayList<>();

        for (ProviderKeyRow pk : keys) {
            ProviderInternal prov = providersById.get(pk.getProviderId());
            if (prov == null) {
                continue;
            }
            String accCode = (pk.getAccountCode() == null || pk.getAccountCode().isBlank())
                    ? "acc_" + pk.getId()
                    : pk.getAccountCode();
            UpstreamCredentialRow cred = credsByAccount.get(accCode);
            AuthType authType = cred == null ? prov.authType() : AuthType.fromRaw(cred.getAuthType());
            CredentialStatus credStatus = cred == null ? CredentialStatus.REAUTH_REQUIRED : CredentialStatus.fromRaw(cred.getCredentialStatus());
            AccountHealthStatus health = parseHealthStatus(pk.getHealthStatus());
            String scopeCode = (pk.getBalanceScopeCode() == null || pk.getBalanceScopeCode().isBlank())
                    ? prov.balanceScopeCode()
                    : pk.getBalanceScopeCode();
            String rawCred = "";
            if (cred != null && cred.getSecretCiphertext() != null && !cred.getSecretCiphertext().isBlank()) {
                try {
                    rawCred = credentialCipher.decrypt(cred.getSecretCiphertext());
                } catch (Exception ex) {
                    log.warn("Failed decrypting credential for account={}", accCode);
                }
            }
            String keyMask = rawCred.isEmpty() ? "" : CodeGenerator.maskSecret(rawCred);
            AccountInternal acc = new AccountInternal(
                    pk.getId(),
                    accCode,
                    pk.getProviderId(),
                    prov.providerCode(),
                    prov.billingMode(),
                    prov.upstreamProtocol(),
                    pk.getName() == null || pk.getName().isBlank() ? "key-" + pk.getId() : pk.getName(),
                    pk.getExternalIdentity(),
                    authType,
                    rawCred,
                    keyMask,
                    credStatus,
                    cred == null ? null : cred.getExpiresTime(),
                    scopeCode,
                    pk.getPriority() == null ? 100 : pk.getPriority(),
                    pk.getWeight() == null ? 100 : pk.getWeight(),
                    pk.getMaxConcurrency(),
                    health,
                    pk.getCooldownUntilTime(),
                    pk.getConsecutiveFailures() == null ? 0 : pk.getConsecutiveFailures(),
                    pk.getLocalSpentUsd() == null ? ZERO_USD : pk.getLocalSpentUsd(),
                    pk.getStatus()
            );
            accountsByProviderId.computeIfAbsent(pk.getProviderId(), id -> new ArrayList<>()).add(acc);
            accountsByCode.put(accCode, acc);
            accountsById.put(pk.getId(), acc);
            accountSummaries.add(new ProviderAccountSummary(
                    acc.id(),
                    acc.accountCode(),
                    acc.name(),
                    prov.id(),
                    prov.providerCode(),
                    prov.name(),
                    prov.billingMode(),
                    acc.authType(),
                    acc.keyMask(),
                    acc.balanceScopeCode(),
                    acc.healthStatus(),
                    acc.status(),
                    acc.localSpentUsd()
            ));
        }

        Map<Long, SupplierModelView> modelsById = new HashMap<>();
        Map<String, SupplierModelView> bySupplierModelCode = new HashMap<>();
        Map<String, List<SupplierModelView>> byModelCode = new HashMap<>();
        List<SupplierModelView> allModels = new ArrayList<>();

        for (ModelRow m : models) {
            ProviderInternal prov = providersById.get(m.getProviderId());
            if (prov == null) {
                continue;
            }
            boolean provActive = "active".equals(prov.status());
            String effectiveStatus = ("active".equals(m.getStatus()) && provActive) ? "active" : "disabled";
            String smCode = (m.getSupplierModelCode() == null || m.getSupplierModelCode().isBlank())
                    ? prov.providerCode() + "/" + m.getModelCode()
                    : m.getSupplierModelCode();
            SupplierModelView view = new SupplierModelView(
                    m.getId(),
                    smCode,
                    m.getModelCode(),
                    prov.id(),
                    prov.providerCode(),
                    prov.name(),
                    prov.billingMode(),
                    prov.authType(),
                    prov.upstreamProtocol(),
                    m.getUpstreamModel(),
                    prov.supportsCancel(),
                    m.getPriority() == null ? 100 : m.getPriority(),
                    m.getTotalConcurrency(),
                    m.getTotalRpm(),
                    m.getTotalTpm(),
                    m.getMaxOutputTokens(),
                    m.getMaxExecSeconds(),
                    m.getDefaultUserConcurrency(),
                    m.getMaxWaitSeconds(),
                    m.getInputPricePerMillion() == null ? ZERO_USD : m.getInputPricePerMillion(),
                    m.getCachedInputPricePerMillion() == null ? ZERO_USD : m.getCachedInputPricePerMillion(),
                    m.getOutputPricePerMillion() == null ? ZERO_USD : m.getOutputPricePerMillion(),
                    prov.priceMultiplier(),
                    effectiveStatus
            );
            allModels.add(view);
            modelsById.put(view.id(), view);
            bySupplierModelCode.put(smCode, view);
            // 也支持按 "providerName/modelCode" 直观调用
            bySupplierModelCode.putIfAbsent(prov.name() + "/" + m.getModelCode(), view);
            byModelCode.computeIfAbsent(view.modelCode(), k -> new ArrayList<>()).add(view);
        }

        StringBuilder fp = new StringBuilder();
        providers.forEach(p -> fp.append("p:").append(p.getId()).append(':')
                .append(p.getStatus()).append(':').append(p.getBaseUrl()).append(':')
                .append(p.getPriceMultiplier()).append(':').append(p.getBalancePaused()).append(';'));
        keys.forEach(k -> fp.append("k:").append(k.getId()).append(':')
                .append(k.getStatus()).append(':').append(k.getHealthStatus()).append(':')
                .append(k.getPriority()).append(';'));
        models.forEach(m -> fp.append("m:").append(m.getId()).append(':')
                .append(m.getModelCode()).append(':').append(m.getStatus()).append(':')
                .append(m.getInputPricePerMillion()).append(':').append(m.getOutputPricePerMillion()).append(';'));

        return new Snapshot(
                providersById,
                accountsByProviderId,
                accountsByCode,
                accountsById,
                accountSummaries,
                modelsById,
                bySupplierModelCode,
                byModelCode,
                allModels,
                CodeGenerator.sha256Hex(fp.toString()),
                version
        );
    }

    private static AccountHealthStatus parseHealthStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return AccountHealthStatus.AVAILABLE;
        }
        try {
            return AccountHealthStatus.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ignored) {
            return AccountHealthStatus.AVAILABLE;
        }
    }

    public record ProviderInternal(
            long id,
            String providerCode,
            String name,
            BillingMode billingMode,
            AuthType authType,
            UpstreamProtocol upstreamProtocol,
            String baseUrl,
            boolean supportsCancel,
            BigDecimal priceMultiplier,
            String balanceScopeCode,
            BigDecimal balanceUsd,
            BigDecimal overageUsd,
            long balanceSeq,
            boolean balancePaused,
            String status
    ) {}

    public record AccountInternal(
            long id,
            String accountCode,
            long providerId,
            String supplierCode,
            BillingMode billingMode,
            UpstreamProtocol upstreamProtocol,
            String name,
            String externalIdentity,
            AuthType authType,
            String credentialSecret,
            String keyMask,
            CredentialStatus credentialStatus,
            LocalDateTime credentialExpiresTime,
            String balanceScopeCode,
            int priority,
            int weight,
            Long maxConcurrency,
            AccountHealthStatus healthStatus,
            LocalDateTime cooldownUntilTime,
            int consecutiveFailures,
            BigDecimal localSpentUsd,
            String status
    ) {}

    public record Snapshot(
            Map<Long, ProviderInternal> providersById,
            Map<Long, List<AccountInternal>> accountsByProviderId,
            Map<String, AccountInternal> accountsByCode,
            Map<Long, AccountInternal> accountsById,
            List<ProviderAccountSummary> accountSummaries,
            Map<Long, SupplierModelView> modelsById,
            Map<String, SupplierModelView> bySupplierModelCode,
            Map<String, List<SupplierModelView>> byModelCode,
            List<SupplierModelView> allModels,
            String fingerprint,
            long version
    ) {
        public Snapshot {
            providersById = Map.copyOf(providersById);
            accountsByProviderId = accountsByProviderId.entrySet().stream()
                    .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
            accountsByCode = Map.copyOf(accountsByCode);
            accountsById = Map.copyOf(accountsById);
            accountSummaries = List.copyOf(accountSummaries);
            modelsById = Map.copyOf(modelsById);
            bySupplierModelCode = Map.copyOf(bySupplierModelCode);
            byModelCode = byModelCode.entrySet().stream()
                    .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())));
            allModels = List.copyOf(allModels);
        }

        public Optional<ProviderInternal> provider(long id) {
            return Optional.ofNullable(providersById.get(id));
        }

        public List<AccountInternal> accountsOfProvider(long providerId) {
            return accountsByProviderId.getOrDefault(providerId, List.of());
        }
    }
}
