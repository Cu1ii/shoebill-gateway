package com.shoebill.supplier.internal.service;

import com.shoebill.common.util.CodeGenerator;
import com.shoebill.supplier.dto.AccountHealthStatus;
import com.shoebill.supplier.dto.AcquiredResourceHandle;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.dto.ProviderAccountSummary;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.dto.SupplierModelView;
import com.shoebill.supplier.api.SupplierPoolApi;
import com.shoebill.supplier.dto.SupplierPricing;
import com.shoebill.supplier.dto.UpstreamAccountCandidate;
import com.shoebill.supplier.internal.service.SupplierBalanceService.BalanceOpResult;
import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMeta;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * 供应商目录查询与资源池调度实现，对外提供模型/价格查询、候选账号筛选、预估费用计算以及资源的获取与释放。
 * 候选筛选与资源获取均按需读取仓储数据（{@link #reloadNow()} 为兼容保留的空操作），并依次复核人工启停、凭证有效性、
 * 共享健康/冷却状态、权益或余额作用域耗尽状态、实时账号并发上限及按量付费余额可用性。
 * 并发与幂等：获取资源先通过 {@link SupplierHealthStore#tryIncrementAccountConcurrency} 原子占用并发，再按预估 API 成本预留余额；
 * 预留失败会回滚并发计数，余额不足或暂停时同步标记作用域状态。reservationId 与作用域/属主的映射保存在进程内
 * {@link ConcurrentHashMap} 中（非分布式共享）；释放时减少并发计数，仅在 {@code confirmNoCost=true} 时释放余额预留。
 */
@Service
public class SupplierPoolAndCatalogService implements SupplierCatalogApi, SupplierPoolApi {

    private static final BigDecimal MILLION = new BigDecimal("1000000");

    private final SupplierReadRepository readRepository;
    private final SupplierHealthStore healthStore;
    private final SupplierBalanceService balanceService;

    private final ConcurrentHashMap<String, String> reservationScopes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> reservationOwners = new ConcurrentHashMap<>();

    public SupplierPoolAndCatalogService(
            SupplierReadRepository readRepository,
            SupplierHealthStore healthStore,
            SupplierBalanceService balanceService
    ) {
        this.readRepository = readRepository;
        this.healthStore = healthStore;
        this.balanceService = balanceService;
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

    /**
     * 为单次上游尝试占用指定账号资源：复核可用性后原子增加账号并发，并在按量付费场景预留预估 API 费用。
     * 任一步骤失败均返回带原因码的失败句柄且不遗留并发占用；成功返回的 reservationId 用于后续归属校验与结算/释放。
     */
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

    /**
     * 释放账号并发并清理本地预留映射；仅当确认未产生费用（{@code confirmNoCost=true}）时才释放余额预留，避免误退已消费金额。
     */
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
}
