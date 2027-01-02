package com.shoebill.supplier.internal.service;

import com.shoebill.common.util.CodeGenerator;
import com.shoebill.supplier.AccountHealthStatus;
import com.shoebill.supplier.AcquiredResourceHandle;
import com.shoebill.supplier.ProviderAccountSummary;
import com.shoebill.supplier.SupplierCatalogApi;
import com.shoebill.supplier.SupplierModelView;
import com.shoebill.supplier.SupplierPoolApi;
import com.shoebill.supplier.SupplierPricing;
import com.shoebill.supplier.BillingMode;
import com.shoebill.supplier.UpstreamAccountCandidate;
import com.shoebill.supplier.internal.service.SupplierBalanceService.BalanceOpResult;
import com.shoebill.supplier.internal.service.SupplierSnapshotStore.AccountInternal;
import com.shoebill.supplier.internal.service.SupplierSnapshotStore.ProviderInternal;
import com.shoebill.supplier.internal.service.SupplierSnapshotStore.Snapshot;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

@Service
public class SupplierPoolAndCatalogService implements SupplierCatalogApi, SupplierPoolApi {

    private static final BigDecimal MILLION = new BigDecimal("1000000");

    private final SupplierSnapshotStore snapshotStore;
    private final SupplierHealthStore healthStore;
    private final SupplierBalanceService balanceService;
    private final SupplierControlledHttpInvoker httpInvoker;

    private final ConcurrentHashMap<String, String> reservationScopes = new ConcurrentHashMap<>();

    public SupplierPoolAndCatalogService(
            SupplierSnapshotStore snapshotStore,
            SupplierHealthStore healthStore,
            SupplierBalanceService balanceService,
            SupplierControlledHttpInvoker httpInvoker
    ) {
        this.snapshotStore = snapshotStore;
        this.healthStore = healthStore;
        this.balanceService = balanceService;
        this.httpInvoker = httpInvoker;
    }

    @Override
    public Optional<SupplierModelView> findBySupplierModelCode(String supplierModelCode) {
        if (supplierModelCode == null || supplierModelCode.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(snapshotStore.get().bySupplierModelCode().get(supplierModelCode.trim()));
    }

    @Override
    public List<SupplierModelView> findByModelCode(String modelCode) {
        if (modelCode == null || modelCode.isBlank()) {
            return List.of();
        }
        return snapshotStore.get().byModelCode().getOrDefault(modelCode.trim(), List.of());
    }

    @Override
    public Optional<SupplierModelView> findByModelId(long modelId) {
        return Optional.ofNullable(snapshotStore.get().modelsById().get(modelId));
    }

    @Override
    public boolean existsModelCode(String requestedModel) {
        if (requestedModel == null || requestedModel.isBlank()) {
            return false;
        }
        String trimmed = requestedModel.trim();
        Snapshot snap = snapshotStore.get();
        return snap.bySupplierModelCode().containsKey(trimmed) || snap.byModelCode().containsKey(trimmed);
    }

    @Override
    public List<SupplierModelView> listAllModels() {
        return snapshotStore.get().allModels();
    }

    @Override
    public Optional<SupplierPricing> getPricing(long modelId) {
        SupplierModelView model = snapshotStore.get().modelsById().get(modelId);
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
        return snapshotStore.get().accountSummaries();
    }

    @Override
    public void reloadNow() {
        snapshotStore.reloadNow();
    }

    @Override
    public List<UpstreamAccountCandidate> getCandidates(long modelId, Set<String> excludedAccountCodes) {
        Snapshot snap = snapshotStore.get();
        SupplierModelView model = snap.modelsById().get(modelId);
        if (model == null || !"active".equals(model.status())) {
            return List.of();
        }
        ProviderInternal provider = snap.providersById().get(model.providerId());
        if (provider == null || !"active".equals(provider.status())) {
            return List.of();
        }
        if (provider.billingMode() == BillingMode.PAY_AS_YOU_GO && provider.balanceUsd() != null && provider.balancePaused()) {
            return List.of();
        }
        List<AccountInternal> accounts = snap.accountsOfProvider(provider.id());
        if (accounts.isEmpty()) {
            return List.of();
        }
        List<UpstreamAccountCandidate> result = new ArrayList<>();
        for (AccountInternal acc : accounts) {
            if (excludedAccountCodes != null && excludedAccountCodes.contains(acc.accountCode())) {
                continue;
            }
            AccountHealthStatus effective = healthStore.resolveEffectiveStatus(acc);
            if (effective != AccountHealthStatus.AVAILABLE) {
                continue;
            }
            if (healthStore.isScopeExhausted(acc.balanceScopeCode())) {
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
                    effective,
                    conc
            ));
        }
        return result;
    }

    @Override
    public boolean hasAnySchedulableCandidate(long modelId, Set<String> excludedAccountCodes) {
        return !getCandidates(modelId, excludedAccountCodes).isEmpty();
    }

    @Override
    public BigDecimal estimateApiCostUsd(long modelId, long estInputTokens, long estMaxOutputTokens) {
        SupplierModelView m = snapshotStore.get().modelsById().get(modelId);
        if (m == null) {
            return BigDecimal.ZERO.setScale(6);
        }
        BigDecimal inCost = BigDecimal.valueOf(Math.max(0L, estInputTokens)).multiply(m.inputPricePerMillion());
        BigDecimal outCost = BigDecimal.valueOf(Math.max(0L, estMaxOutputTokens)).multiply(m.outputPricePerMillion());
        return inCost.add(outCost).divide(MILLION, 6, RoundingMode.CEILING);
    }

    @Override
    public BigDecimal estimateUserCostUsd(long modelId, long estInputTokens, long estMaxOutputTokens) {
        SupplierModelView m = snapshotStore.get().modelsById().get(modelId);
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
        Snapshot snap = snapshotStore.get();
        SupplierModelView model = snap.modelsById().get(modelId);
        if (model == null || !"active".equals(model.status())) {
            return AcquiredResourceHandle.failed("MODEL_INACTIVE", 0L, 0L, accountCode);
        }
        ProviderInternal provider = snap.providersById().get(model.providerId());
        AccountInternal account = snap.accountsByCode().get(accountCode);
        if (provider == null || account == null || account.providerId() != provider.id()) {
            return AcquiredResourceHandle.failed("ACCOUNT_NOT_FOUND", provider == null ? 0L : provider.id(),
                    account == null ? 0L : account.id(), accountCode);
        }

        // 真正获取资源前再次复核共享健康状态和凭证有效期
        AccountHealthStatus effective = healthStore.resolveEffectiveStatus(account);
        if (effective != AccountHealthStatus.AVAILABLE) {
            return AcquiredResourceHandle.failed("ACCOUNT_UNAVAILABLE_" + effective.name(),
                    provider.id(), account.id(), accountCode);
        }
        if (healthStore.isScopeExhausted(account.balanceScopeCode())) {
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
                    // 余额确实为 0：同步暂停作用域，避免后续重复命中
                    healthStore.markScopeStatus(account.balanceScopeCode(), AccountHealthStatus.INSUFFICIENT_BALANCE, 0L);
                    return AcquiredResourceHandle.failed("SUPPLIER_BALANCE_EXHAUSTED",
                            provider.id(), account.id(), accountCode);
                }
                if (res.statusCode() == 3) {
                    return AcquiredResourceHandle.failed("SUPPLIER_BALANCE_PAUSED",
                            provider.id(), account.id(), accountCode);
                }
                // 单次预估过大但仍有余额：不得停用账号，仅拒绝本次尝试
                return AcquiredResourceHandle.failed("SUPPLIER_ESTIMATE_EXCEEDS_AVAILABLE",
                        provider.id(), account.id(), accountCode);
            }
            reservationScopes.put(reservationId, account.balanceScopeCode());
        }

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
    public CompletableFuture<HttpResponse<Void>> sendStream(
            long modelId,
            String accountCode,
            String rawBodyJson,
            HttpResponse.BodyHandler<Void> bodyHandler
    ) {
        Snapshot snap = snapshotStore.get();
        SupplierModelView model = snap.modelsById().get(modelId);
        AccountInternal account = snap.accountsByCode().get(accountCode);
        if (model == null || account == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Supplier model/account missing"));
        }
        ProviderInternal provider = snap.providersById().get(model.providerId());
        return httpInvoker.sendStream(provider, model, account, rawBodyJson, bodyHandler);
    }

    @Override
    public CompletableFuture<HttpResponse<String>> sendNonStream(
            long modelId,
            String accountCode,
            String rawBodyJson
    ) {
        Snapshot snap = snapshotStore.get();
        SupplierModelView model = snap.modelsById().get(modelId);
        AccountInternal account = snap.accountsByCode().get(accountCode);
        if (model == null || account == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Supplier model/account missing"));
        }
        ProviderInternal provider = snap.providersById().get(model.providerId());
        return httpInvoker.sendNonStream(provider, model, account, rawBodyJson);
    }
}
