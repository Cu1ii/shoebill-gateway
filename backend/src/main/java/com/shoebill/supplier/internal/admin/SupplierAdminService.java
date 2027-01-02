package com.shoebill.supplier.internal.admin;

import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.BizException;
import com.shoebill.supplier.dto.AccountHealthStatus;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.dto.CredentialStatus;
import com.shoebill.supplier.dto.UpstreamProtocol;
import com.shoebill.supplier.internal.admin.SupplierDtos.BalanceAdjustReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.BalanceLedgerDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.BalanceViewDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.EntitlementUpsertReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.EntitlementWindowDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.ModelConfigDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.ModelUpsertReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.ProviderCreateReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.ProviderDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.ProviderKeyCreateReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.ProviderKeyDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.ProviderUpdateReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.StatusUpdateReq;
import com.shoebill.supplier.internal.crypto.CredentialCipher;
import com.shoebill.supplier.internal.mapper.ModelMapper;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.ProviderMapper;
import com.shoebill.supplier.internal.mapper.SupplierBalanceLedgerMapper;
import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.UpstreamEntitlementWindowMapper;
import com.shoebill.supplier.internal.mapper.entity.ModelRow;
import com.shoebill.supplier.internal.mapper.entity.ProviderKeyRow;
import com.shoebill.supplier.internal.mapper.entity.ProviderRow;
import com.shoebill.supplier.internal.mapper.entity.SupplierBalanceLedgerRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamEntitlementWindowRow;
import com.shoebill.supplier.internal.service.SupplierBalanceService;
import com.shoebill.supplier.internal.service.SupplierBalanceService.BalanceSnapshot;
import com.shoebill.supplier.internal.service.SupplierHealthStore;
import com.shoebill.supplier.internal.service.SupplierReadRepository;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 供应商后台配置与账户管理核心服务，负责供应商、上游账号凭证、模型、余额和权益窗口的读写与规则校验。
 * 关键约束：供应商名称唯一且需校验上游协议与鉴权方式组合（启用时强制校验）；模型按“供应商内 modelCode”唯一并拼接 {@code providerCode/modelCode}；
 * 删除供应商前检查是否存在启用模型，账号与凭证删除采用软删除，密钥落库前经 {@link CredentialCipher} 加密、展示时解密脱敏。
 * 状态与健康联动：人工启停账号会同步重置冷却/连续失败并写入 {@link SupplierHealthStore}；余额调整支持 {@code topup}（充值并清除作用域异常状态）
 * 与 {@code set}（覆盖余额、清零超额与暂停并同步数据库）两种模式；手工权益窗口标记为 {@code EXHAUSTED} 时会将账号健康置为额度耗尽。
 * 注意：本类未显式声明事务边界，跨表写入（如账号与凭证新增、充值落账）按顺序分步执行；金额统一收敛到 6 位小数。
 */
@Service
public class SupplierAdminService {

    private static final BigDecimal ZERO_USD = BigDecimal.ZERO.setScale(6);
    private static final BigDecimal MAX_PRICE_PER_MILLION = new BigDecimal("1000000");

    private final ProviderMapper providerMapper;
    private final ProviderKeyMapper providerKeyMapper;
    private final UpstreamCredentialMapper credentialMapper;
    private final CredentialCipher credentialCipher;
    private final ModelMapper modelMapper;
    private final SupplierBalanceLedgerMapper ledgerMapper;
    private final UpstreamEntitlementWindowMapper entitlementMapper;
    private final SupplierHealthStore healthStore;
    private final SupplierBalanceService balanceService;
    private final SupplierReadRepository readRepository;

    public SupplierAdminService(
            ProviderMapper providerMapper,
            ProviderKeyMapper providerKeyMapper,
            UpstreamCredentialMapper credentialMapper,
            CredentialCipher credentialCipher,
            ModelMapper modelMapper,
            SupplierBalanceLedgerMapper ledgerMapper,
            UpstreamEntitlementWindowMapper entitlementMapper,
            SupplierReadRepository readRepository,
            SupplierHealthStore healthStore,
            SupplierBalanceService balanceService
    ) {
        this.providerMapper = providerMapper;
        this.providerKeyMapper = providerKeyMapper;
        this.credentialMapper = credentialMapper;
        this.credentialCipher = credentialCipher;
        this.modelMapper = modelMapper;
        this.ledgerMapper = ledgerMapper;
        this.entitlementMapper = entitlementMapper;
        this.readRepository = readRepository;
        this.healthStore = healthStore;
        this.balanceService = balanceService;
    }

    public List<ProviderDto> listProviders() {
        Map<Long, List<ProviderKeyDto>> keysByProvider = providerKeyMapper.selectAll().stream()
                .map(this::toProviderKeyDto)
                .collect(Collectors.groupingBy(ProviderKeyDto::providerId));
        return providerMapper.selectAll().stream()
                .map(p -> toProviderDto(p, keysByProvider.getOrDefault(p.getId(), List.of())))
                .toList();
    }

    public ProviderDto createProvider(ProviderCreateReq req) {
        if (req == null) {
            throw invalid("供应商参数不能为空");
        }
        validateProviderFields(req.name(), req.baseUrl(), req.supportsCancel());
        String trimmed = req.name().trim();
        if (providerMapper.selectByName(trimmed) != null) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "供应商名称已存在: " + trimmed);
        }
        BillingMode billingMode = resolveBillingMode(req.billingMode(), req.supplierType());
        AuthType authType = resolveAuthType(req.authType(), null);
        UpstreamProtocol upstreamProtocol = resolveUpstreamProtocol(req.upstreamProtocol(), req.protocol());
        validateProtocolAuthCombo(upstreamProtocol, authType);
        BigDecimal mult = req.priceMultiplier() == null
                ? BigDecimal.ONE.setScale(6)
                : normalizeScale6(req.priceMultiplier(), "priceMultiplier");
        if (mult.compareTo(BigDecimal.ZERO) <= 0) {
            throw invalid("priceMultiplier 必须 > 0");
        }
        String code = CodeGenerator.newCode("sup");
        String scopeCode = isBlank(req.balanceScopeCode()) ? code : req.balanceScopeCode().trim();
        BigDecimal initBal = (billingMode == BillingMode.PAY_AS_YOU_GO && req.balanceUsd() != null)
                ? normalizeScale6(req.balanceUsd(), "balanceUsd")
                : null;
        if (initBal != null && initBal.compareTo(BigDecimal.ZERO) < 0) {
            throw invalid("balanceUsd 不能为负数");
        }

        ProviderRow row = new ProviderRow();
        row.setProviderCode(code);
        row.setName(trimmed);
        row.setBillingMode(billingMode.name());
        row.setAuthType(authType.name());
        row.setUpstreamProtocol(upstreamProtocol.name());
        row.setBaseUrl(req.baseUrl().trim());
        row.setSupportsCancel(Boolean.TRUE.equals(req.supportsCancel()) ? 1 : 0);
        row.setPriceMultiplier(mult);
        row.setBalanceScopeCode(scopeCode);
        row.setBalanceUsd(initBal);
        row.setOverageUsd(ZERO_USD);
        row.setBalanceSeq(0L);
        row.setBalancePaused(0);
        row.setStatus("active");
        providerMapper.insert(row);
        if (initBal != null) {
            balanceService.setBalance(row.getId(), scopeCode, initBal);
        }
        ProviderRow saved = providerMapper.selectById(row.getId());
        return toProviderDto(saved == null ? row : saved, List.of());
    }

    public ProviderDto updateProvider(long id, ProviderUpdateReq req) {
        if (req == null) {
            throw invalid("供应商参数不能为空");
        }
        validateProviderFields(req.name(), req.baseUrl(), req.supportsCancel());
        validateStatus(req.status());
        ProviderRow existing = providerMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "供应商不存在");
        }
        String trimmed = req.name().trim();
        ProviderRow dup = providerMapper.selectByName(trimmed);
        if (dup != null && !dup.getId().equals(id)) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "供应商名称已存在: " + trimmed);
        }
        existing.setName(trimmed);
        existing.setBaseUrl(req.baseUrl().trim());
        existing.setSupportsCancel(Boolean.TRUE.equals(req.supportsCancel()) ? 1 : 0);
        existing.setStatus(req.status());
        if (!isBlank(req.billingMode()) || !isBlank(req.supplierType())) {
            existing.setBillingMode(resolveBillingMode(req.billingMode(), req.supplierType()).name());
        }
        AuthType nextAuth = (!isBlank(req.authType()))
                ? AuthType.fromRaw(req.authType())
                : AuthType.fromRaw(existing.getAuthType());
        UpstreamProtocol nextProto = (!isBlank(req.upstreamProtocol()) || !isBlank(req.protocol()))
                ? resolveUpstreamProtocol(req.upstreamProtocol(), req.protocol())
                : UpstreamProtocol.fromRaw(existing.getUpstreamProtocol());
        if ("active".equals(req.status())) {
            validateProtocolAuthCombo(nextProto, nextAuth);
        }
        existing.setAuthType(nextAuth.name());
        existing.setUpstreamProtocol(nextProto.name());
        if (req.priceMultiplier() != null) {
            BigDecimal mult = normalizeScale6(req.priceMultiplier(), "priceMultiplier");
            if (mult.compareTo(BigDecimal.ZERO) <= 0) {
                throw invalid("priceMultiplier 必须 > 0");
            }
            existing.setPriceMultiplier(mult);
        }
        if (!isBlank(req.balanceScopeCode())) {
            existing.setBalanceScopeCode(req.balanceScopeCode().trim());
        }
        providerMapper.updateById(existing);
        List<ProviderKeyDto> keys = providerKeyMapper.selectByProviderId(id).stream()
                .map(this::toProviderKeyDto)
                .toList();
        return toProviderDto(providerMapper.selectById(id), keys);
    }

    public void deleteProvider(long id) {
        ProviderRow existing = providerMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "供应商不存在");
        }
        boolean hasActiveModels = modelMapper.selectByProviderId(id).stream()
                .anyMatch(m -> "active".equals(m.getStatus()));
        if (hasActiveModels) {
            throw new BizException(400, GatewayErrorCodes.DELETE_PROTECTED, "仍有启用模型引用该供应商，请先停用相关模型");
        }
        providerKeyMapper.deleteByProviderId(id);
        providerMapper.deleteById(id);
    }

    public ProviderKeyDto addProviderKey(long providerId, ProviderKeyCreateReq req) {
        if (req == null || req.apiKey() == null || req.apiKey().trim().length() < 8 || req.apiKey().trim().length() > 1024) {
            throw invalid("上游凭证长度须在 8~1024 之间");
        }
        if (req.name() != null && !req.name().isBlank() && req.name().trim().length() > 64) {
            throw invalid("上游账号名称长度须 <= 64");
        }
        ProviderRow provider = providerMapper.selectById(providerId);
        if (provider == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "供应商不存在");
        }
        LocalDateTime expires = null;
        if (!isBlank(req.credentialExpiresTime())) {
            expires = TimeFormats.parse(req.credentialExpiresTime());
        }
        ProviderKeyRow row = new ProviderKeyRow();
        String accountCode = CodeGenerator.newCode("acc");
        row.setAccountCode(accountCode);
        row.setProviderId(providerId);
        row.setName(!isBlank(req.name()) ? req.name().trim() : "key-" + System.currentTimeMillis());
        row.setExternalIdentity(null);
        row.setBalanceScopeCode(!isBlank(req.balanceScopeCode())
                ? req.balanceScopeCode().trim()
                : provider.getBalanceScopeCode());
        row.setPriority(req.priority() != null ? req.priority() : 100);
        row.setWeight(req.weight() != null ? Math.max(1, req.weight()) : 100);
        row.setMaxConcurrency(req.maxConcurrency() != null && req.maxConcurrency() > 0L ? req.maxConcurrency() : null);
        row.setHealthStatus(AccountHealthStatus.AVAILABLE.name());
        row.setConsecutiveFailures(0);
        row.setLocalSpentUsd(ZERO_USD);
        row.setStatus("active");
        row.setDeleted(0);
        providerKeyMapper.insert(row);

        UpstreamCredentialRow cred = new UpstreamCredentialRow();
        cred.setCredentialCode(CodeGenerator.newCode("cred"));
        cred.setAccountCode(accountCode);
        cred.setAuthType(resolveAuthType(req.authType(), provider.getAuthType()).name());
        cred.setSecretCiphertext(credentialCipher.encrypt(req.apiKey().trim()));
        cred.setExpiresTime(expires);
        cred.setVersion(1L);
        cred.setCredentialStatus(CredentialStatus.VALID.name());
        cred.setLastRefreshError("");
        cred.setDeleted(0);
        credentialMapper.insert(cred);

        ProviderKeyRow saved = providerKeyMapper.selectById(row.getId());
        return toProviderKeyDto(saved == null ? row : saved);
    }

    public ProviderKeyDto updateProviderKeyStatus(long keyId, StatusUpdateReq req) {
        if (req == null) {
            throw invalid("状态不能为空");
        }
        ProviderKeyRow existing = providerKeyMapper.selectById(keyId);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "上游账号不存在");
        }
        if (!isBlank(req.status())) {
            validateStatus(req.status());
            existing.setStatus(req.status());
            AccountHealthStatus targetHealth = "disabled".equals(req.status())
                    ? AccountHealthStatus.DISABLED
                    : AccountHealthStatus.AVAILABLE;
            existing.setHealthStatus(targetHealth.name());
            existing.setCooldownUntilTime(null);
            existing.setConsecutiveFailures(0);
            providerKeyMapper.updateById(existing);
            healthStore.markAccountHealth(existing.getId(), existing.getAccountCode(),
                    targetHealth, null, 0, System.currentTimeMillis());
        }
        if (!isBlank(req.healthStatus())) {
            AccountHealthStatus hs;
            try {
                hs = AccountHealthStatus.valueOf(req.healthStatus().trim().toUpperCase());
            } catch (IllegalArgumentException ex) {
                throw invalid("无效健康状态: " + req.healthStatus());
            }
            healthStore.markAccountHealth(existing.getId(), existing.getAccountCode(),
                    hs, null, 0, System.currentTimeMillis());
        }
        return toProviderKeyDto(providerKeyMapper.selectById(keyId));
    }

    public void deleteProviderKey(long keyId) {
        ProviderKeyRow existing = providerKeyMapper.selectById(keyId);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "上游账号不存在");
        }
        credentialMapper.softDeleteByAccountCode(existing.getAccountCode());
        providerKeyMapper.softDeleteById(keyId);
    }

    public List<ModelConfigDto> listModels() {
        Map<Long, ProviderRow> providers = providerMapper.selectAll().stream()
                .collect(Collectors.toMap(ProviderRow::getId, p -> p, (a, b) -> a));
        return modelMapper.selectAll().stream()
                .map(m -> toModelDto(m, providers.get(m.getProviderId())))
                .toList();
    }

    public ModelConfigDto createModel(ModelUpsertReq req) {
        validateModelUpsert(req);
        ProviderRow provider = providerMapper.selectById(req.providerId());
        if (provider == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "所属供应商不存在");
        }
        String code = req.modelCode().trim();
        // SUB-001：改为供应商内模型名唯一
        if (modelMapper.selectByProviderAndCode(req.providerId(), code) != null) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE,
                    "该供应商下模型编码已存在: " + code);
        }
        ModelRow row = new ModelRow();
        row.setSupplierModelCode(provider.getProviderCode() + "/" + code);
        row.setModelCode(code);
        row.setProviderId(req.providerId());
        row.setUpstreamModel(req.upstreamModel().trim());
        row.setPriority(req.priority() != null ? req.priority() : 100);
        row.setTotalConcurrency(req.totalConcurrency());
        row.setTotalRpm(req.totalRpm());
        row.setTotalTpm(req.totalTpm());
        row.setMaxOutputTokens(req.maxOutputTokens());
        row.setMaxExecSeconds(req.maxExecSeconds());
        row.setDefaultUserConcurrency(req.defaultUserConcurrency());
        row.setMaxWaitSeconds(req.maxWaitSeconds());
        BigDecimal inPrice = normalizePriceOrDefault(req.inputPricePerMillion(), ZERO_USD);
        BigDecimal cachedPrice = normalizePriceOrDefault(req.cachedInputPricePerMillion(), inPrice);
        BigDecimal outPrice = normalizePriceOrDefault(req.outputPricePerMillion(), ZERO_USD);
        row.setInputPricePerMillion(inPrice);
        row.setCachedInputPricePerMillion(cachedPrice);
        row.setOutputPricePerMillion(outPrice);
        row.setStatus(req.status());
        modelMapper.insert(row);
        return toModelDto(modelMapper.selectById(row.getId()), provider);
    }

    public ModelConfigDto updateModel(long id, ModelUpsertReq req) {
        validateModelUpsert(req);
        ModelRow existing = modelMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "模型不存在");
        }
        ProviderRow provider = providerMapper.selectById(req.providerId());
        if (provider == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "所属供应商不存在");
        }
        String code = req.modelCode().trim();
        ModelRow dup = modelMapper.selectByProviderAndCode(req.providerId(), code);
        if (dup != null && !dup.getId().equals(id)) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE,
                    "该供应商下模型编码已存在: " + code);
        }
        existing.setSupplierModelCode(provider.getProviderCode() + "/" + code);
        existing.setModelCode(code);
        existing.setProviderId(req.providerId());
        existing.setUpstreamModel(req.upstreamModel().trim());
        existing.setPriority(req.priority() != null ? req.priority() : existing.getPriority());
        existing.setTotalConcurrency(req.totalConcurrency());
        existing.setTotalRpm(req.totalRpm());
        existing.setTotalTpm(req.totalTpm());
        existing.setMaxOutputTokens(req.maxOutputTokens());
        existing.setMaxExecSeconds(req.maxExecSeconds());
        existing.setDefaultUserConcurrency(req.defaultUserConcurrency());
        existing.setMaxWaitSeconds(req.maxWaitSeconds());
        BigDecimal inPrice = normalizePriceOrDefault(req.inputPricePerMillion(), ZERO_USD);
        BigDecimal cachedPrice = normalizePriceOrDefault(req.cachedInputPricePerMillion(), inPrice);
        BigDecimal outPrice = normalizePriceOrDefault(req.outputPricePerMillion(), ZERO_USD);
        existing.setInputPricePerMillion(inPrice);
        existing.setCachedInputPricePerMillion(cachedPrice);
        existing.setOutputPricePerMillion(outPrice);
        existing.setStatus(req.status());
        modelMapper.updateById(existing);
        return toModelDto(modelMapper.selectById(id), provider);
    }

    public BalanceViewDto getBalance(long providerId) {
        ProviderRow row = providerMapper.selectById(providerId);
        if (row == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "供应商不存在");
        }
        ProviderRecord rec = readRepository.findProvider(providerId).orElse(null);
        BalanceSnapshot bal = balanceService.readRedisBalanceSnapshot(rec);
        BigDecimal avail = bal.balanceUsd() == null
                ? null
                : bal.balanceUsd().subtract(bal.reservedUsd()).max(ZERO_USD);
        String billingMode = row.getBillingMode() == null ? BillingMode.PAY_AS_YOU_GO.name() : row.getBillingMode();
        return new BalanceViewDto(
                row.getId(),
                row.getProviderCode(),
                billingMode,
                toLegacySupplierType(billingMode),
                row.getBalanceScopeCode(),
                bal.balanceUsd(),
                bal.reservedUsd(),
                avail,
                bal.overageUsd(),
                bal.paused(),
                bal.seq()
        );
    }

    /**
     * 调整供应商按量余额：{@code topup} 在现有余额上充值，{@code set} 覆盖设定余额并清零超额与暂停标记；两者均会清除作用域异常状态。
     */
    public BalanceViewDto adjustBalance(long providerId, BalanceAdjustReq req) {
        if (req == null || isBlank(req.action())) {
            throw invalid("action 不能为空");
        }
        ProviderRow row = providerMapper.selectById(providerId);
        if (row == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "供应商不存在");
        }
        String action = req.action().trim().toLowerCase();
        switch (action) {
            case "topup" -> {
                if (req.amountUsd() == null || req.amountUsd().compareTo(BigDecimal.ZERO) <= 0) {
                    throw invalid("充值金额须大于 0");
                }
                balanceService.topup(providerId, row.getBalanceScopeCode(), req.amountUsd(), req.remark());
                healthStore.clearScopeStatus(row.getBalanceScopeCode());
            }
            case "set" -> {
                if (req.amountUsd() != null && req.amountUsd().compareTo(BigDecimal.ZERO) < 0) {
                    throw invalid("余额不能为负");
                }
                balanceService.setBalance(providerId, row.getBalanceScopeCode(), req.amountUsd());
                row.setBalanceUsd(req.amountUsd());
                row.setOverageUsd(ZERO_USD);
                row.setBalancePaused(0);
                providerMapper.updateById(row);
                healthStore.clearScopeStatus(row.getBalanceScopeCode());
            }
            default -> throw invalid("仅支持 topup 或 set");
        }
        return getBalance(providerId);
    }

    public List<BalanceLedgerDto> listLedger(long providerId, int limit) {
        int clamped = Math.max(1, Math.min(200, limit));
        return ledgerMapper.selectByProviderId(providerId, clamped).stream()
                .map(r -> new BalanceLedgerDto(
                        r.getId(), r.getSettlementKey(), r.getRequestId(), r.getAttemptId(),
                        r.getProviderId(), r.getAccountId(), r.getBalanceScopeCode(),
                        r.getLedgerType(), r.getDeltaUsd(), r.getApiCostUsd(), r.getUserCostUsd(),
                        r.getBalanceAfterUsd(), r.getOverageUsd(),
                        r.getLedgerSeq() == null ? 0L : r.getLedgerSeq(),
                        r.getRemark(), TimeFormats.format(r.getCreateTime())
                ))
                .toList();
    }

    public List<EntitlementWindowDto> listEntitlements(long accountId) {
        return entitlementMapper.selectByAccountId(accountId).stream()
                .map(this::toEntitlementDto)
                .toList();
    }

    public List<EntitlementWindowDto> upsertEntitlement(long accountId, EntitlementUpsertReq req) {
        ProviderKeyRow account = providerKeyMapper.selectById(accountId);
        if (account == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "上游账号不存在");
        }
        if (req == null || isBlank(req.resourceCode()) || isBlank(req.windowCode())) {
            throw invalid("resourceCode 和 windowCode 不能为空");
        }
        UpstreamEntitlementWindowRow row = new UpstreamEntitlementWindowRow();
        row.setBalanceScopeCode(account.getBalanceScopeCode());
        row.setAccountId(accountId);
        row.setResourceCode(req.resourceCode().trim());
        row.setWindowCode(req.windowCode().trim());
        row.setUnit(isBlank(req.unit()) ? "PERCENT" : req.unit().trim());
        row.setUsedValue(req.usedValue());
        row.setLimitValue(req.limitValue());
        row.setUsedPercent(req.usedPercent());
        row.setResetTime(TimeFormats.parse(req.resetTime()));
        row.setObservedTime(TimeFormats.now());
        row.setSourceType("MANUAL");
        row.setStatus(isBlank(req.status()) ? "ACTIVE" : req.status().trim());
        entitlementMapper.upsert(row);
        if ("EXHAUSTED".equalsIgnoreCase(row.getStatus())) {
            healthStore.markAccountHealth(account.getId(), account.getAccountCode(),
                    AccountHealthStatus.QUOTA_EXHAUSTED, row.getResetTime(), 0, System.currentTimeMillis());
        }
        return listEntitlements(accountId);
    }

    private ProviderDto toProviderDto(ProviderRow p, List<ProviderKeyDto> keys) {
        String billingMode = p.getBillingMode() == null ? BillingMode.PAY_AS_YOU_GO.name() : p.getBillingMode();
        String authType = p.getAuthType() == null ? AuthType.API_KEY.name() : p.getAuthType();
        String upstreamProto = p.getUpstreamProtocol() == null ? UpstreamProtocol.OPENAI_CHAT.name() : p.getUpstreamProtocol();
        return new ProviderDto(
                p.getId(),
                p.getProviderCode(),
                p.getName(),
                billingMode,
                authType,
                upstreamProto,
                toLegacySupplierType(billingMode),
                toLegacyProtocol(upstreamProto),
                p.getBaseUrl(),
                p.getSupportsCancel() != null && p.getSupportsCancel() == 1,
                p.getPriceMultiplier() == null ? BigDecimal.ONE.setScale(6) : p.getPriceMultiplier(),
                p.getBalanceScopeCode(),
                p.getBalanceUsd(),
                p.getOverageUsd() == null ? ZERO_USD : p.getOverageUsd(),
                p.getBalancePaused() != null && p.getBalancePaused() == 1,
                p.getStatus(),
                keys,
                TimeFormats.format(p.getCreateTime())
        );
    }

    private ProviderKeyDto toProviderKeyDto(ProviderKeyRow pk) {
        UpstreamCredentialRow cred = credentialMapper.selectActiveByAccountCode(pk.getAccountCode());
        String keyMask = "";
        if (cred != null && cred.getSecretCiphertext() != null && !cred.getSecretCiphertext().isBlank()) {
            try {
                keyMask = CodeGenerator.maskSecret(credentialCipher.decrypt(cred.getSecretCiphertext()));
            } catch (Exception ignored) {
                keyMask = "****";
            }
        }
        return new ProviderKeyDto(
                pk.getId(),
                pk.getProviderId(),
                pk.getAccountCode(),
                pk.getName() == null ? "key-" + pk.getId() : pk.getName(),
                cred == null ? AuthType.API_KEY.name() : cred.getAuthType(),
                pk.getExternalIdentity(),
                keyMask,
                pk.getBalanceScopeCode(),
                pk.getPriority() == null ? 100 : pk.getPriority(),
                pk.getWeight() == null ? 100 : pk.getWeight(),
                pk.getMaxConcurrency(),
                pk.getHealthStatus(),
                cred == null ? CredentialStatus.REAUTH_REQUIRED.name() : cred.getCredentialStatus(),
                cred == null ? null : TimeFormats.format(cred.getExpiresTime()),
                pk.getLocalSpentUsd() == null ? ZERO_USD : pk.getLocalSpentUsd(),
                pk.getStatus(),
                TimeFormats.format(pk.getCreateTime())
        );
    }

    private ModelConfigDto toModelDto(ModelRow m, ProviderRow p) {
        String billingMode = p == null || p.getBillingMode() == null ? BillingMode.PAY_AS_YOU_GO.name() : p.getBillingMode();
        String upstreamProto = p == null || p.getUpstreamProtocol() == null ? UpstreamProtocol.OPENAI_CHAT.name() : p.getUpstreamProtocol();
        return new ModelConfigDto(
                m.getId(),
                m.getSupplierModelCode(),
                m.getModelCode(),
                m.getUpstreamModel(),
                m.getProviderId(),
                p == null ? "" : p.getProviderCode(),
                p == null ? "未知供应商" : p.getName(),
                billingMode,
                toLegacySupplierType(billingMode),
                upstreamProto,
                p != null && p.getSupportsCancel() != null && p.getSupportsCancel() == 1,
                m.getPriority() == null ? 100 : m.getPriority(),
                m.getTotalConcurrency(),
                m.getTotalRpm(),
                m.getTotalTpm(),
                m.getDefaultUserConcurrency(),
                m.getMaxOutputTokens(),
                m.getMaxExecSeconds(),
                m.getMaxWaitSeconds(),
                m.getInputPricePerMillion() == null ? ZERO_USD : m.getInputPricePerMillion(),
                m.getCachedInputPricePerMillion() == null ? ZERO_USD : m.getCachedInputPricePerMillion(),
                m.getOutputPricePerMillion() == null ? ZERO_USD : m.getOutputPricePerMillion(),
                p == null || p.getPriceMultiplier() == null ? BigDecimal.ONE.setScale(6) : p.getPriceMultiplier(),
                "1.00",
                m.getStatus()
        );
    }

    private EntitlementWindowDto toEntitlementDto(UpstreamEntitlementWindowRow r) {
        return new EntitlementWindowDto(
                r.getId(),
                r.getBalanceScopeCode(),
                r.getAccountId(),
                r.getResourceCode(),
                r.getWindowCode(),
                r.getUnit(),
                r.getUsedValue(),
                r.getLimitValue(),
                r.getUsedPercent(),
                TimeFormats.format(r.getResetTime()),
                TimeFormats.format(r.getObservedTime()),
                r.getSourceType(),
                r.getStatus()
        );
    }

    private void validateProviderFields(String name, String baseUrl, Boolean supportsCancel) {
        if (isBlank(name) || name.trim().length() > 64) {
            throw invalid("供应商名称长度须在 1~64 之间");
        }
        if (baseUrl == null) {
            throw invalid("Base URL 须以 http:// 或 https:// 开头且长度不超过 255");
        }
        String trimmed = baseUrl.trim();
        if (trimmed.isEmpty() || trimmed.length() > 255
                || (!trimmed.startsWith("http://") && !trimmed.startsWith("https://"))) {
            throw invalid("Base URL 须以 http:// 或 https:// 开头且长度不超过 255");
        }
        if (supportsCancel == null) {
            throw invalid("supportsCancel 不能为空");
        }
    }

    private void validateModelUpsert(ModelUpsertReq req) {
        if (req == null) {
            throw invalid("模型参数不能为空");
        }
        if (isBlank(req.modelCode()) || req.modelCode().trim().length() > 128
                || isBlank(req.upstreamModel()) || req.upstreamModel().trim().length() > 128) {
            throw invalid("模型编码与上游模型名长度须在 1~128 之间");
        }
        if (req.providerId() == null || req.providerId() <= 0L) {
            throw invalid("providerId 必须为正整数");
        }
        if (req.totalConcurrency() == null || req.totalConcurrency() < 1L) {
            throw invalid("totalConcurrency 必须 >= 1");
        }
        if ((req.totalRpm() != null && req.totalRpm() < 1L)
                || (req.totalTpm() != null && req.totalTpm() < 1L)) {
            throw invalid("totalRpm / totalTpm 若设置上限则必须 >= 1");
        }
        if (req.defaultUserConcurrency() == null || req.defaultUserConcurrency() < 1L) {
            throw invalid("defaultUserConcurrency 必须 >= 1");
        }
        if (req.maxOutputTokens() == null || req.maxOutputTokens() < 1L) {
            throw invalid("maxOutputTokens 必须 >= 1");
        }
        if (req.maxExecSeconds() == null || req.maxExecSeconds() < 1L) {
            throw invalid("maxExecSeconds 必须 >= 1");
        }
        if (req.maxWaitSeconds() == null || req.maxWaitSeconds() < 1L || req.maxWaitSeconds() > 600L) {
            throw invalid("maxWaitSeconds 须在 1~600 之间");
        }
        validatePrice(req.inputPricePerMillion(), "inputPricePerMillion");
        validatePrice(req.cachedInputPricePerMillion(), "cachedInputPricePerMillion");
        validatePrice(req.outputPricePerMillion(), "outputPricePerMillion");
        validateStatus(req.status());
    }

    private void validatePrice(BigDecimal val, String field) {
        if (val == null) return;
        if (val.compareTo(BigDecimal.ZERO) < 0 || val.compareTo(MAX_PRICE_PER_MILLION) > 0) {
            throw invalid(field + " 须在 0~1000000 之间");
        }
        if (val.compareTo(BigDecimal.ZERO) != 0 && Math.max(0, val.stripTrailingZeros().scale()) > 6) {
            throw invalid(field + " 最多保留 6 位小数");
        }
    }

    private static BigDecimal normalizePriceOrDefault(BigDecimal val, BigDecimal fallback) {
        return val == null ? fallback : val.setScale(6, RoundingMode.HALF_UP);
    }

    private static BigDecimal normalizeScale6(BigDecimal val, String field) {
        if (val.compareTo(BigDecimal.ZERO) != 0 && Math.max(0, val.stripTrailingZeros().scale()) > 6) {
            throw invalid(field + " 最多保留 6 位小数");
        }
        return val.setScale(6, RoundingMode.HALF_UP);
    }

    private static void validateStatus(String status) {
        if (!"active".equals(status) && !"disabled".equals(status)) {
            throw invalid("status 仅支持 active 或 disabled");
        }
    }

    private static BillingMode resolveBillingMode(String billingModeRaw, String legacySupplierTypeRaw) {
        if (!isBlank(billingModeRaw)) {
            return BillingMode.fromRaw(billingModeRaw);
        }
        return BillingMode.fromRaw(legacySupplierTypeRaw);
    }

    private static AuthType resolveAuthType(String authTypeRaw, String fallbackRaw) {
        if (!isBlank(authTypeRaw)) {
            return AuthType.fromRaw(authTypeRaw);
        }
        return AuthType.fromRaw(fallbackRaw);
    }

    private static UpstreamProtocol resolveUpstreamProtocol(String upstreamProtocolRaw, String legacyProtocolRaw) {
        if (!isBlank(upstreamProtocolRaw)) {
            return UpstreamProtocol.fromRaw(upstreamProtocolRaw);
        }
        return UpstreamProtocol.fromRaw(legacyProtocolRaw);
    }

    private static void validateProtocolAuthCombo(UpstreamProtocol protocol, AuthType authType) {
        if (!protocol.isSupportedWith(authType)) {
            throw invalid("不支持的协议与鉴权组合: " + protocol.name() + " + " + authType.name());
        }
    }

    private static String toLegacySupplierType(String billingMode) {
        return BillingMode.SUBSCRIPTION.name().equalsIgnoreCase(billingMode) ? "SUBSCRIPTION" : "API_KEY";
    }

    private static String toLegacyProtocol(String upstreamProtocol) {
        if (UpstreamProtocol.OPENAI_CHAT.name().equalsIgnoreCase(upstreamProtocol)) {
            return "openai_compatible";
        }
        return upstreamProtocol == null ? "openai_compatible" : upstreamProtocol.toLowerCase();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static BizException invalid(String msg) {
        return new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, msg);
    }
}
