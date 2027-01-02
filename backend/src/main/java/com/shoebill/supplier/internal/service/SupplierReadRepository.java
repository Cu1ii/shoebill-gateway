package com.shoebill.supplier.internal.service;

import com.shoebill.common.util.CodeGenerator;
import com.shoebill.supplier.dto.AccountHealthStatus;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.dto.CredentialStatus;
import com.shoebill.supplier.dto.ProviderAccountSummary;
import com.shoebill.supplier.dto.SupplierModelView;
import com.shoebill.supplier.dto.UpstreamProtocol;
import com.shoebill.supplier.internal.crypto.CredentialCipher;
import com.shoebill.supplier.internal.mapper.ModelMapper;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.ProviderMapper;
import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.UpstreamEntitlementWindowMapper;
import com.shoebill.supplier.internal.mapper.entity.ModelRow;
import com.shoebill.supplier.internal.mapper.entity.ProviderKeyRow;
import com.shoebill.supplier.internal.mapper.entity.ProviderRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamEntitlementWindowRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

/**
 * 供应商领域按需 MySQL 读取仓库（替代 SUB-001 内存快照）。
 * 模型/供应商/账号查询结果绝不含凭证密文或明文；仅 {@link #findActiveCredential(String)} 在 supplier 内部按需解密。
 */
@Repository
public class SupplierReadRepository {

    private static final Logger log = LoggerFactory.getLogger(SupplierReadRepository.class);
    private static final BigDecimal ZERO_USD = BigDecimal.ZERO.setScale(6);

    private final ProviderMapper providerMapper;
    private final ProviderKeyMapper providerKeyMapper;
    private final UpstreamCredentialMapper credentialMapper;
    private final UpstreamEntitlementWindowMapper entitlementMapper;
    private final ModelMapper modelMapper;
    private final CredentialCipher credentialCipher;

    public SupplierReadRepository(
            ProviderMapper providerMapper,
            ProviderKeyMapper providerKeyMapper,
            UpstreamCredentialMapper credentialMapper,
            UpstreamEntitlementWindowMapper entitlementMapper,
            ModelMapper modelMapper,
            CredentialCipher credentialCipher
    ) {
        this.providerMapper = providerMapper;
        this.providerKeyMapper = providerKeyMapper;
        this.credentialMapper = credentialMapper;
        this.entitlementMapper = entitlementMapper;
        this.modelMapper = modelMapper;
        this.credentialCipher = credentialCipher;
    }

    public Optional<ProviderRecord> findProvider(long providerId) {
        ProviderRow row = providerMapper.selectById(providerId);
        return row == null ? Optional.empty() : Optional.of(toProviderRecord(row));
    }

    public Optional<ProviderRecord> findProviderByCode(String providerCode) {
        if (providerCode == null || providerCode.isBlank()) {
            return Optional.empty();
        }
        ProviderRow row = providerMapper.selectByCode(providerCode.trim());
        return row == null ? Optional.empty() : Optional.of(toProviderRecord(row));
    }

    public Optional<SupplierModelView> findModelById(long modelId) {
        ModelRow model = modelMapper.selectById(modelId);
        if (model == null) {
            return Optional.empty();
        }
        ProviderRow provider = providerMapper.selectById(model.getProviderId());
        return provider == null ? Optional.empty() : Optional.of(toModelView(model, toProviderRecord(provider)));
    }

    public Optional<SupplierModelView> findModelBySupplierModelCode(String supplierModelCode) {
        if (supplierModelCode == null || supplierModelCode.isBlank()) {
            return Optional.empty();
        }
        String trimmed = supplierModelCode.trim();
        ModelRow direct = modelMapper.selectBySupplierModelCode(trimmed);
        if (direct != null) {
            ProviderRow provider = providerMapper.selectById(direct.getProviderId());
            if (provider != null) {
                return Optional.of(toModelView(direct, toProviderRecord(provider)));
            }
        }
        // 兼容 "providerName/modelCode" 形式
        int slash = trimmed.indexOf('/');
        if (slash > 0 && slash < trimmed.length() - 1) {
            String provName = trimmed.substring(0, slash);
            String mCode = trimmed.substring(slash + 1);
            ProviderRow byName = providerMapper.selectByName(provName);
            if (byName != null) {
                ModelRow m = modelMapper.selectByProviderAndCode(byName.getId(), mCode);
                if (m != null) {
                    return Optional.of(toModelView(m, toProviderRecord(byName)));
                }
            }
        }
        return Optional.empty();
    }

    public List<SupplierModelView> findActiveModelsByCode(String modelCode) {
        if (modelCode == null || modelCode.isBlank()) {
            return List.of();
        }
        List<ModelRow> rows = modelMapper.selectByModelCode(modelCode.trim());
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, ProviderRecord> providers = loadProvidersMap();
        List<SupplierModelView> result = new ArrayList<>();
        for (ModelRow m : rows) {
            ProviderRecord prov = providers.get(m.getProviderId());
            if (prov != null && "active".equals(m.getStatus()) && "active".equals(prov.status())) {
                result.add(toModelView(m, prov));
            }
        }
        result.sort(Comparator.comparingInt(SupplierModelView::priority).thenComparingLong(SupplierModelView::id));
        return result;
    }

    public List<SupplierModelView> listAllModels() {
        Map<Long, ProviderRecord> providers = loadProvidersMap();
        List<SupplierModelView> result = new ArrayList<>();
        for (ModelRow m : modelMapper.selectAll()) {
            ProviderRecord prov = providers.get(m.getProviderId());
            if (prov != null) {
                result.add(toModelView(m, prov));
            }
        }
        result.sort(Comparator.comparingInt(SupplierModelView::priority).thenComparingLong(SupplierModelView::id));
        return result;
    }

    public boolean existsModelCode(String requestedModel) {
        if (requestedModel == null || requestedModel.isBlank()) {
            return false;
        }
        String trimmed = requestedModel.trim();
        if (findModelBySupplierModelCode(trimmed).isPresent()) {
            return true;
        }
        return !modelMapper.selectByModelCode(trimmed).isEmpty();
    }

    public List<AccountRecord> findSchedulableAccounts(long providerId, long modelId) {
        ProviderRecord provider = findProvider(providerId).orElse(null);
        if (provider == null) {
            return List.of();
        }
        List<ProviderKeyRow> rows = providerKeyMapper.selectByProviderId(providerId);
        List<AccountRecord> accounts = new ArrayList<>(rows.size());
        for (ProviderKeyRow row : rows) {
            accounts.add(toAccountRecord(row, provider));
        }
        accounts.sort(Comparator.comparingInt(AccountRecord::priority).thenComparingLong(AccountRecord::id));
        return accounts;
    }

    public Optional<AccountRecord> findAccountByCode(String accountCode) {
        if (accountCode == null || accountCode.isBlank()) {
            return Optional.empty();
        }
        ProviderKeyRow row = providerKeyMapper.selectByAccountCode(accountCode.trim());
        if (row == null) {
            return Optional.empty();
        }
        ProviderRecord provider = findProvider(row.getProviderId()).orElse(null);
        return provider == null ? Optional.empty() : Optional.of(toAccountRecord(row, provider));
    }

    public Optional<CredentialMeta> findActiveCredentialMeta(String accountCode) {
        if (accountCode == null || accountCode.isBlank()) {
            return Optional.empty();
        }
        UpstreamCredentialRow row = credentialMapper.selectActiveByAccountCode(accountCode.trim());
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(new CredentialMeta(
                row.getCredentialCode(),
                row.getAccountCode(),
                AuthType.fromRaw(row.getAuthType()),
                row.getExpiresTime(),
                row.getVersion() == null ? 1L : row.getVersion(),
                CredentialStatus.fromRaw(row.getCredentialStatus()),
                computeMaskSafe(row.getSecretCiphertext())
        ));
    }

    /**
     * 仅限 supplier 域内部 HTTP 调用器、刷新执行器和权益采集使用；严禁返回给外部领域、日志或事件。
     */
    public Optional<CredentialMaterial> findActiveCredential(String accountCode) {
        if (accountCode == null || accountCode.isBlank()) {
            return Optional.empty();
        }
        UpstreamCredentialRow row = credentialMapper.selectActiveByAccountCode(accountCode.trim());
        if (row == null) {
            return Optional.empty();
        }
        String secret = decryptQuietly(row.getSecretCiphertext(), accountCode);
        if (secret == null || secret.isBlank()) {
            return Optional.empty();
        }
        String refresh = decryptQuietly(row.getRefreshTokenCiphertext(), accountCode);
        String idToken = decryptQuietly(row.getIdTokenCiphertext(), accountCode);
        return Optional.of(new CredentialMaterial(
                row.getCredentialCode(),
                row.getAccountCode(),
                AuthType.fromRaw(row.getAuthType()),
                secret,
                refresh,
                idToken,
                row.getExpiresTime(),
                row.getVersion() == null ? 1L : row.getVersion(),
                CredentialStatus.fromRaw(row.getCredentialStatus())
        ));
    }

    public boolean isEntitlementExhausted(String balanceScopeCode) {
        if (balanceScopeCode == null || balanceScopeCode.isBlank()) {
            return false;
        }
        List<UpstreamEntitlementWindowRow> windows = entitlementMapper.selectByScopeCode(balanceScopeCode);
        if (windows == null || windows.isEmpty()) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        for (UpstreamEntitlementWindowRow w : windows) {
            if ("EXHAUSTED".equalsIgnoreCase(w.getStatus())) {
                if (w.getResetTime() == null || w.getResetTime().isAfter(now)) {
                    return true;
                }
            }
        }
        return false;
    }

    public List<ProviderAccountSummary> listAccountSummaries() {
        Map<Long, ProviderRecord> providers = loadProvidersMap();
        List<ProviderKeyRow> rows = providerKeyMapper.selectAll();
        Map<String, UpstreamCredentialRow> credsByAccount = new HashMap<>();
        for (UpstreamCredentialRow c : credentialMapper.selectAllActive()) {
            credsByAccount.put(c.getAccountCode(), c);
        }
        List<ProviderAccountSummary> summaries = new ArrayList<>(rows.size());
        for (ProviderKeyRow pk : rows) {
            ProviderRecord prov = providers.get(pk.getProviderId());
            if (prov == null) {
                continue;
            }
            String accCode = (pk.getAccountCode() == null || pk.getAccountCode().isBlank())
                    ? "acc_" + pk.getId()
                    : pk.getAccountCode();
            UpstreamCredentialRow cred = credsByAccount.get(accCode);
            AuthType authType = cred == null ? prov.authType() : AuthType.fromRaw(cred.getAuthType());
            String mask = cred == null ? "" : computeMaskSafe(cred.getSecretCiphertext());
            summaries.add(new ProviderAccountSummary(
                    pk.getId(),
                    accCode,
                    pk.getName() == null || pk.getName().isBlank() ? "key-" + pk.getId() : pk.getName(),
                    prov.id(),
                    prov.providerCode(),
                    prov.name(),
                    prov.billingMode(),
                    authType,
                    mask,
                    pk.getBalanceScopeCode() == null || pk.getBalanceScopeCode().isBlank()
                            ? prov.balanceScopeCode() : pk.getBalanceScopeCode(),
                    parseHealthStatus(pk.getHealthStatus()),
                    pk.getStatus(),
                    pk.getLocalSpentUsd() == null ? ZERO_USD : pk.getLocalSpentUsd()
            ));
        }
        return summaries;
    }

    private Map<Long, ProviderRecord> loadProvidersMap() {
        Map<Long, ProviderRecord> map = new HashMap<>();
        for (ProviderRow p : providerMapper.selectAll()) {
            map.put(p.getId(), toProviderRecord(p));
        }
        return map;
    }

    private String computeMaskSafe(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return "";
        }
        try {
            String plain = credentialCipher.decrypt(ciphertext);
            return plain == null || plain.isBlank() ? "" : CodeGenerator.maskSecret(plain);
        } catch (Exception ex) {
            return "****";
        }
    }

    private String decryptQuietly(String ciphertext, String accountCode) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return null;
        }
        try {
            return credentialCipher.decrypt(ciphertext);
        } catch (Exception ex) {
            log.warn("Failed decrypting credential for account={}", accountCode);
            return null;
        }
    }

    static ProviderRecord toProviderRecord(ProviderRow p) {
        String code = (p.getProviderCode() == null || p.getProviderCode().isBlank())
                ? "sup_" + p.getId()
                : p.getProviderCode();
        String scopeCode = (p.getBalanceScopeCode() == null || p.getBalanceScopeCode().isBlank())
                ? code
                : p.getBalanceScopeCode();
        return new ProviderRecord(
                p.getId(),
                code,
                p.getName(),
                BillingMode.fromRaw(p.getBillingMode()),
                AuthType.fromRaw(p.getAuthType()),
                UpstreamProtocol.fromRaw(p.getUpstreamProtocol()),
                p.getBaseUrl(),
                p.getSupportsCancel() != null && p.getSupportsCancel() == 1,
                p.getPriceMultiplier() == null ? BigDecimal.ONE.setScale(6) : p.getPriceMultiplier(),
                scopeCode,
                p.getBalanceUsd(),
                p.getOverageUsd() == null ? ZERO_USD : p.getOverageUsd(),
                p.getBalanceSeq() == null ? 0L : p.getBalanceSeq(),
                p.getBalancePaused() != null && p.getBalancePaused() == 1,
                p.getStatus()
        );
    }

    static AccountRecord toAccountRecord(ProviderKeyRow pk, ProviderRecord prov) {
        String accCode = (pk.getAccountCode() == null || pk.getAccountCode().isBlank())
                ? "acc_" + pk.getId()
                : pk.getAccountCode();
        String scopeCode = (pk.getBalanceScopeCode() == null || pk.getBalanceScopeCode().isBlank())
                ? prov.balanceScopeCode()
                : pk.getBalanceScopeCode();
        return new AccountRecord(
                pk.getId(),
                accCode,
                pk.getProviderId(),
                prov.providerCode(),
                prov.billingMode(),
                prov.upstreamProtocol(),
                pk.getName() == null || pk.getName().isBlank() ? "key-" + pk.getId() : pk.getName(),
                pk.getExternalIdentity(),
                prov.authType(),
                scopeCode,
                pk.getPriority() == null ? 100 : pk.getPriority(),
                pk.getWeight() == null ? 100 : pk.getWeight(),
                pk.getMaxConcurrency(),
                parseHealthStatus(pk.getHealthStatus()),
                pk.getCooldownUntilTime(),
                pk.getConsecutiveFailures() == null ? 0 : pk.getConsecutiveFailures(),
                pk.getLocalSpentUsd() == null ? ZERO_USD : pk.getLocalSpentUsd(),
                pk.getStatus()
        );
    }

    static SupplierModelView toModelView(ModelRow m, ProviderRecord prov) {
        boolean provActive = "active".equals(prov.status());
        String effectiveStatus = ("active".equals(m.getStatus()) && provActive) ? "active" : "disabled";
        String smCode = (m.getSupplierModelCode() == null || m.getSupplierModelCode().isBlank())
                ? prov.providerCode() + "/" + m.getModelCode()
                : m.getSupplierModelCode();
        return new SupplierModelView(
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
    }

    static AccountHealthStatus parseHealthStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return AccountHealthStatus.AVAILABLE;
        }
        try {
            return AccountHealthStatus.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ignored) {
            return AccountHealthStatus.AVAILABLE;
        }
    }

    public record ProviderRecord(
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

    public record AccountRecord(
            long id,
            String accountCode,
            long providerId,
            String supplierCode,
            BillingMode billingMode,
            UpstreamProtocol upstreamProtocol,
            String name,
            String externalIdentity,
            AuthType authType,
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

    public record CredentialMeta(
            String credentialCode,
            String accountCode,
            AuthType authType,
            LocalDateTime expiresTime,
            long version,
            CredentialStatus credentialStatus,
            String keyMask
    ) {}

    public record CredentialMaterial(
            String credentialCode,
            String accountCode,
            AuthType authType,
            String secret,
            String refreshToken,
            String idToken,
            LocalDateTime expiresTime,
            long version,
            CredentialStatus credentialStatus
    ) {}
}
