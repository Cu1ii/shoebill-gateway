package com.shoebill.supplier.internal.service;

import com.shoebill.common.util.CodeGenerator;
import com.shoebill.supplier.AccountHealthStatus;
import com.shoebill.supplier.AcquiredResourceHandle;
import com.shoebill.supplier.BillingMode;
import com.shoebill.supplier.ProviderAccountSummary;
import com.shoebill.supplier.SupplierCatalogApi;
import com.shoebill.supplier.SupplierModelView;
import com.shoebill.supplier.SupplierPoolApi;
import com.shoebill.supplier.SupplierPricing;
import com.shoebill.supplier.UpstreamAccountCandidate;
import com.shoebill.supplier.internal.service.SupplierBalanceService.BalanceOpResult;
import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMeta;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

@Service
public class SupplierPoolAndCatalogService implements SupplierCatalogApi, SupplierPoolApi {

    private static final BigDecimal MILLION = new BigDecimal("1000000");

    private final SupplierReadRepository readRepository;
    private final SupplierHealthStore healthStore;
    private final SupplierBalanceService balanceService;
    private final SupplierControlledHttpInvoker httpInvoker;

    private final ConcurrentHashMap<String, String> reservationScopes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> reservationOwners = new ConcurrentHashMap<>();

    public SupplierPoolAndCatalogService(
            SupplierReadRepository readRepository,
            SupplierHealthStore healthStore,
            SupplierBalanceService balanceService,
            SupplierControlledHttpInvoker httpInvoker
    ) {
        this.readRepository = readRepository;
        this.healthStore = healthStore;
        this.balanceService = balanceService;
        this.httpInvoker = httpInvoker;
    }

    @Override
    public Optional<SupplierModelView> findBySupplierModelCode(String supplierModelCode) {
        return readRepository.findModelBySupplierModelCode(supplierModelCode);
    }

    @Override
    public List<SupplierModelView> findByModelCode(String modelCode) {
        return readRepository.findActiveModelsByCode(modelCode);
    }

    @Override
    public Optional<SupplierModelView> findByModelId(long modelId) {
        return readRepository.findModelById(modelId);
    }

    @Override
    public boolean existsModelCode(String requestedModel) {
        return readRepository.existsModelCode(requestedModel);
    }

    @Override
    public List<SupplierModelView> listAllModels() {
        return readRepository.listAllModels();
    }

    @Override
    public Optional<SupplierPricing> getPricing(long modelId) {
        SupplierModelView model = readRepository.findModelById(modelId).orElse(null);
        if (model == null) {
            return Optional.empty();
        }
        return Optional.of(new SupplierPricing(
                model.providerId(),
                model.supplierCode(),
                model.id(),
                model.modelCode(),
                model.billingMode(),
                model.inputPricePerMillion(),
                model.cachedInputPricePerMillion(),
                model.outputPricePerMillion(),
                model.priceMultiplier()
        ));
    }

    @Override
    public List<ProviderAccountSummary> listAccountSummaries() {
        return readRepository.listAccountSummaries();
    }

    @Override
    public void reloadNow() {
        // SUB-002：配置与凭证改为按需查 MySQL，不再维护供应商快照，保留空操作兼容其他领域调用
    }

    @Override
    public List<UpstreamAccountCandidate> getCandidates(long modelId, Set<String> excludedAccountCodes) {
        SupplierModelView model = readRepository.findModelById(modelId).orElse(null);
        if (model == null || !"active".equals(model.status())) {
            return List.of();
        }
        ProviderRecord provider = readRepository.findProvider(model.providerId()).orElse(null);
        if (provider == null || !"active".equals(provider.status())) {
            return List.of();
        }
        if (provider.billingMode() == BillingMode.PAY_AS_YOU_GO && provider.balanceUsd() != null && provider.balancePaused()) {
            return List.of();
        }
        List<AccountRecord> accounts = readRepository.findSchedulableAccounts(provider.id(), modelId);
        if (accounts.isEmpty()) {
            return List.of();
        }
        List<UpstreamAccountCandidate> result = new ArrayList<>();
        for (AccountRecord acc : accounts) {
            if (excludedAccountCodes != null && excludedAccountCodes.contains(acc.accountCode())) {
                continue;
            }
            if (!isAccountEligible(acc, provider)) {
                continue;
            }
            long conc = healthStore.currentAccountConcurrency(acc.accountCode());
            if (acc.maxConcurrency() != null && acc.maxConcurrency() > 0L && conc >= acc.maxConcurrency()) {
                continue;
            }
            if (provider.billingMode() == BillingMode.PAY_AS_YOU_GO && provider.balanceUsd() != null) {
                BalanceOpResult bal = balanceService.check(provider, acc.balanceScopeCode(), BigDecimal.ZERO);
                if (!bal.ok()) {
                    continue;
                }
            }
            result.add(new UpstreamAccountCandidate(
                    acc.id(),
                    acc.accountCode(),
                    acc.name(),
                    provider.id(),
                    provider.providerCode(),
                    provider.billingMode(),
                    acc.authType(),
                    provider.upstreamProtocol(),
                    acc.balanceScopeCode(),
                    acc.priority(),
                    acc.weight(),
                    acc.maxConcurrency(),
                    AccountHealthStatus.AVAILABLE,
                    conc
            ));
        }
        return result;
    }

    private boolean isAccountEligible(AccountRecord acc, ProviderRecord provider) {
        // 维度 1：人工启停
        if (!"active".equals(acc.status()) || acc.healthStatus() == AccountHealthStatus.DISABLED) {
            return false;
        }
        // 维度 2：凭证有效性
        CredentialMeta credMeta = readRepository.findActiveCredentialMeta(acc.accountCode()).orElse(null);
        // 维度 3：健康与冷却（包含凭证状态判定）
        AccountHealthStatus effective = healthStore.resolveEffectiveStatus(acc, credMeta);
        if (effective != AccountHealthStatus.AVAILABLE) {
            return false;
        }
        // 维度 4：订阅权益或余额作用域状态
        if (healthStore.isScopeExhausted(acc.balanceScopeCode())) {
            return false;
        }
        if (provider.billingMode() == BillingMode.SUBSCRIPTION
                && readRepository.isEntitlementExhausted(acc.balanceScopeCode())) {
            return false;
        }
        return true;
    }

    @Override
    public boolean hasAnySchedulableCandidate(long modelId, Set<String> excludedAccountCodes) {
        return !getCandidates(modelId, excludedAccountCodes).isEmpty();
    }

    @Override
    public BigDecimal estimateApiCostUsd(long modelId, long estInputTokens, long estMaxOutputTokens) {
        SupplierModelView m = readRepository.findModelById(modelId).orElse(null);
        if (m == null) {
            return BigDecimal.ZERO.setScale(6);
        }
        BigDecimal inCost = BigDecimal.valueOf(Math.max(0L, estInputTokens)).multiply(m.inputPricePerMillion());
        BigDecimal outCost = BigDecimal.valueOf(Math.max(0L, estMaxOutputTokens)).multiply(m.outputPricePerMillion());
        return inCost.add(outCost).divide(MILLION, 6, RoundingMode.CEILING);
    }

    @Override
    public BigDecimal estimateUserCostUsd(long modelId, long estInputTokens, long estMaxOutputTokens) {
        SupplierModelView m = readRepository.findModelById(modelId).orElse(null);
        if (m == null) {
            return BigDecimal.ZERO.setScale(6);
        }
        BigDecimal apiCost = estimateApiCostUsd(modelId, estInputTokens, estMaxOutputTokens);
        BigDecimal mult = m.priceMultiplier() == null ? BigDecimal.ONE : m.priceMultiplier();
        return apiCost.multiply(mult).setScale(6, RoundingMode.CEILING);
    }

    @Override
    public AcquiredResourceHandle acquireResource(
            long modelId,
            String accountCode,
            String attemptId,
            long estInputTokens,
            long estMaxOutputTokens
    ) {
        SupplierModelView model = readRepository.findModelById(modelId).orElse(null);
        if (model == null || !"active".equals(model.status())) {
            return AcquiredResourceHandle.failed("MODEL_INACTIVE", 0L, 0L, accountCode);
        }
        ProviderRecord provider = readRepository.findProvider(model.providerId()).orElse(null);
        AccountRecord account = readRepository.findAccountByCode(accountCode).orElse(null);
        if (provider == null || account == null || account.providerId() != provider.id()) {
            return AcquiredResourceHandle.failed("ACCOUNT_NOT_FOUND", provider == null ? 0L : provider.id(),
                    account == null ? 0L : account.id(), accountCode);
        }

        // 真正获取资源前再次按独立维度复核共享健康状态、凭证有效性和权益
        CredentialMeta credMeta = readRepository.findActiveCredentialMeta(accountCode).orElse(null);
        AccountHealthStatus effective = healthStore.resolveEffectiveStatus(account, credMeta);
        if (effective != AccountHealthStatus.AVAILABLE) {
            return AcquiredResourceHandle.failed("ACCOUNT_UNAVAILABLE_" + effective.name(),
                    provider.id(), account.id(), accountCode);
        }
        if (healthStore.isScopeExhausted(account.balanceScopeCode())
                || (provider.billingMode() == BillingMode.SUBSCRIPTION
                    && readRepository.isEntitlementExhausted(account.balanceScopeCode()))) {
            return AcquiredResourceHandle.failed("SCOPE_EXHAUSTED",
                    provider.id(), account.id(), accountCode);
        }
        if (!healthStore.tryIncrementAccountConcurrency(accountCode, account.maxConcurrency())) {
            return AcquiredResourceHandle.failed("ACCOUNT_CONCURRENCY_FULL",
                    provider.id(), account.id(), accountCode);
        }

        BigDecimal estApiCost = estimateApiCostUsd(modelId, estInputTokens, estMaxOutputTokens);
        BigDecimal estUserCost = estimateUserCostUsd(modelId, estInputTokens, estMaxOutputTokens);
        String reservationId = CodeGenerator.newCode("sres");

        if (provider.billingMode() == BillingMode.PAY_AS_YOU_GO && provider.balanceUsd() != null) {
            BalanceOpResult res = balanceService.reserve(provider, account.balanceScopeCode(), reservationId, estApiCost);
            if (!res.ok()) {
                healthStore.decrementAccountConcurrency(accountCode);
                if (res.statusCode() == 4) {
                    healthStore.markScopeStatus(account.balanceScopeCode(), AccountHealthStatus.INSUFFICIENT_BALANCE, 0L);
                    return AcquiredResourceHandle.failed("SUPPLIER_BALANCE_EXHAUSTED",
                            provider.id(), account.id(), accountCode);
                }
                if (res.statusCode() == 3) {
                    return AcquiredResourceHandle.failed("SUPPLIER_BALANCE_PAUSED",
                            provider.id(), account.id(), accountCode);
                }
                return AcquiredResourceHandle.failed("SUPPLIER_ESTIMATE_EXCEEDS_AVAILABLE",
                        provider.id(), account.id(), accountCode);
            }
            reservationScopes.put(reservationId, account.balanceScopeCode());
        }
        reservationOwners.put(reservationId, account.accountCode());

        return new AcquiredResourceHandle(
                true,
                null,
                reservationId,
                provider.id(),
                provider.providerCode(),
                provider.billingMode(),
                model.id(),
                model.modelCode(),
                account.id(),
                account.accountCode(),
                account.name(),
                account.balanceScopeCode(),
                provider.supportsCancel(),
                estApiCost,
                estUserCost
        );
    }

    @Override
    public void releaseResource(String reservationId, String accountCode, boolean confirmNoCost) {
        healthStore.decrementAccountConcurrency(accountCode);
        if (reservationId != null && !reservationId.isBlank()) {
            reservationOwners.remove(reservationId);
        }
        if (confirmNoCost && reservationId != null && !reservationId.isBlank()) {
            String scope = reservationScopes.remove(reservationId);
            if (scope != null) {
                balanceService.releaseReservation(scope, reservationId);
            }
        } else if (reservationId != null) {
            reservationScopes.remove(reservationId);
        }
    }

    @Override
    public boolean verifyReservationOwner(String reservationId, String accountCode) {
        if (reservationId == null || reservationId.isBlank() || accountCode == null || accountCode.isBlank()) {
            return false;
        }
        return accountCode.equals(reservationOwners.get(reservationId));
    }

    @Override
    public CompletableFuture<HttpResponse<Void>> sendStream(
            long modelId,
            String accountCode,
            String rawBodyJson,
            HttpResponse.BodyHandler<Void> bodyHandler
    ) {
        SupplierModelView model = readRepository.findModelById(modelId).orElse(null);
        AccountRecord account = readRepository.findAccountByCode(accountCode).orElse(null);
        if (model == null || account == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Supplier model/account missing"));
        }
        ProviderRecord provider = readRepository.findProvider(model.providerId()).orElse(null);
        CredentialMaterial credential = readRepository.findActiveCredential(accountCode).orElse(null);
        if (provider == null || credential == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Supplier provider/credential missing"));
        }
        return httpInvoker.sendStream(provider, model, account, credential, rawBodyJson, bodyHandler);
    }

    @Override
    public CompletableFuture<HttpResponse<String>> sendNonStream(
            long modelId,
            String accountCode,
            String rawBodyJson
    ) {
        SupplierModelView model = readRepository.findModelById(modelId).orElse(null);
        AccountRecord account = readRepository.findAccountByCode(accountCode).orElse(null);
        if (model == null || account == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Supplier model/account missing"));
        }
        ProviderRecord provider = readRepository.findProvider(model.providerId()).orElse(null);
        CredentialMaterial credential = readRepository.findActiveCredential(accountCode).orElse(null);
        if (provider == null || credential == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Supplier provider/credential missing"));
        }
        return httpInvoker.sendNonStream(provider, model, account, credential, rawBodyJson);
    }
}
