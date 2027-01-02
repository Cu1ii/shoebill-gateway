package com.shoebill.supplier.internal.service;

import com.shoebill.common.util.TimeFormats;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.supplier.dto.AccountHealthStatus;
import com.shoebill.supplier.api.UpstreamEntitlementSyncAdapter;
import com.shoebill.supplier.api.UpstreamEntitlementSyncAdapter.EntitlementObservation;
import com.shoebill.supplier.internal.crypto.CredentialCipher;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.ProviderMapper;
import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.UpstreamEntitlementWindowMapper;
import com.shoebill.supplier.internal.mapper.entity.ProviderKeyRow;
import com.shoebill.supplier.internal.mapper.entity.ProviderRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamEntitlementWindowRow;
import com.shoebill.supplier.internal.refresh.CredentialRefreshService;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 供应商池与账务定时维护任务，按固定间隔（15 秒 fixedDelay，上一轮结束后计时）串行执行后台维护。
 * 每轮依次执行：刷写余额变更日志、对账供应商余额、探测并恢复冷却到期的账号、运行凭证刷新补偿扫描。
 * 冷却/异常/额度耗尽账号到期后被置为 {@code PROBING}，若存在匹配上游协议的权益同步适配器则受控拉取并落库权益窗口
 * （单个适配器异常仅告警不中断恢复），随后清除作用域异常状态并恢复为 {@code AVAILABLE}；人工停用账号不参与自动恢复。
 * 整轮异常在顶层捕获并记录告警，避免单次维护失败中断后续调度。
 */
@Component
public class SupplierPoolMaintenanceTask {

    private static final Logger log = LoggerFactory.getLogger(SupplierPoolMaintenanceTask.class);

    private final ProviderMapper providerMapper;
    private final ProviderKeyMapper providerKeyMapper;
    private final UpstreamCredentialMapper credentialMapper;
    private final CredentialCipher credentialCipher;
    private final UpstreamEntitlementWindowMapper entitlementMapper;
    private final SupplierHealthStore healthStore;
    private final SupplierBalanceService balanceService;
    private final CredentialRefreshService credentialRefreshService;
    private final SettingsApi settingsApi;
    private final List<UpstreamEntitlementSyncAdapter> entitlementAdapters;

    public SupplierPoolMaintenanceTask(
            ProviderMapper providerMapper,
            ProviderKeyMapper providerKeyMapper,
            UpstreamCredentialMapper credentialMapper,
            CredentialCipher credentialCipher,
            UpstreamEntitlementWindowMapper entitlementMapper,
            SupplierHealthStore healthStore,
            SupplierBalanceService balanceService,
            CredentialRefreshService credentialRefreshService,
            SettingsApi settingsApi,
            List<UpstreamEntitlementSyncAdapter> entitlementAdapters
    ) {
        this.providerMapper = providerMapper;
        this.providerKeyMapper = providerKeyMapper;
        this.credentialMapper = credentialMapper;
        this.credentialCipher = credentialCipher;
        this.entitlementMapper = entitlementMapper;
        this.healthStore = healthStore;
        this.balanceService = balanceService;
        this.credentialRefreshService = credentialRefreshService;
        this.settingsApi = settingsApi;
        this.entitlementAdapters = entitlementAdapters == null ? List.of() : entitlementAdapters;
    }

    @Scheduled(fixedDelay = 15_000L)
    public void maintainPoolAndLedger() {
        try {
            balanceService.flushChangelogQuietly();
            List<ProviderRow> providers = providerMapper.selectAll();
            balanceService.reconcileBalances(providers);
            probeAndRecoverAccounts();
            credentialRefreshService.runCompensationScan();
        } catch (Exception ex) {
            log.warn("Supplier pool maintenance tick encountered error: {}", ex.getMessage());
        }
    }

    private void probeAndRecoverAccounts() {
        LocalDateTime now = TimeFormats.now();
        for (ProviderKeyRow pk : providerKeyMapper.selectAll()) {
            if (!"active".equals(pk.getStatus()) || AccountHealthStatus.DISABLED.name().equals(pk.getHealthStatus())) {
                continue;
            }
            if ((AccountHealthStatus.COOLDOWN.name().equals(pk.getHealthStatus())
                    || AccountHealthStatus.UNHEALTHY.name().equals(pk.getHealthStatus())
                    || AccountHealthStatus.QUOTA_EXHAUSTED.name().equals(pk.getHealthStatus()))
                    && pk.getCooldownUntilTime() != null
                    && !pk.getCooldownUntilTime().isAfter(now)) {
                healthStore.markAccountHealth(
                        pk.getId(), pk.getAccountCode(), AccountHealthStatus.PROBING, null, 0, System.currentTimeMillis());
                // 若有匹配协议的外部权益扩展适配器，则触发受控同步；否则到期后恢复 AVAILABLE
                ProviderRow provider = providerMapper.selectById(pk.getProviderId());
                if (provider != null) {
                    syncEntitlementsIfSupported(provider, pk);
                }
                healthStore.clearScopeStatus(pk.getBalanceScopeCode());
                healthStore.markAccountHealth(
                        pk.getId(), pk.getAccountCode(), AccountHealthStatus.AVAILABLE, null, 0, System.currentTimeMillis());
            }
        }
    }

    private void syncEntitlementsIfSupported(ProviderRow provider, ProviderKeyRow account) {
        UpstreamCredentialRow cred = credentialMapper.selectActiveByAccountCode(account.getAccountCode());
        if (cred == null || cred.getSecretCiphertext() == null || cred.getSecretCiphertext().isBlank()) {
            return;
        }
        String secret = credentialCipher.decrypt(cred.getSecretCiphertext());
        for (UpstreamEntitlementSyncAdapter adapter : entitlementAdapters) {
            if (provider.getUpstreamProtocol() != null
                    && provider.getUpstreamProtocol().equalsIgnoreCase(adapter.supportedProtocol())) {
                try {
                    List<EntitlementObservation> obs = adapter.fetchEntitlements(
                            provider.getProviderCode(), account.getAccountCode(), provider.getBaseUrl(), secret);
                    for (EntitlementObservation item : obs) {
                        UpstreamEntitlementWindowRow row = new UpstreamEntitlementWindowRow();
                        row.setBalanceScopeCode(account.getBalanceScopeCode());
                        row.setAccountId(account.getId());
                        row.setResourceCode(item.resourceCode());
                        row.setWindowCode(item.windowCode());
                        row.setUnit(item.unit());
                        row.setUsedValue(item.usedValue());
                        row.setLimitValue(item.limitValue());
                        row.setUsedPercent(item.usedPercent());
                        row.setResetTime(item.resetTime());
                        row.setObservedTime(TimeFormats.now());
                        row.setSourceType(item.sourceType());
                        row.setStatus(item.status());
                        entitlementMapper.upsert(row);
                    }
                } catch (Exception ex) {
                    log.warn("Entitlement sync adapter failed for account={}: {}", account.getAccountCode(), ex.getMessage());
                }
            }
        }
    }
}
