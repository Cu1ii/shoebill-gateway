package com.shoebill.inference.internal.service;

import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.web.BizException;
import com.shoebill.consumption.api.UserQuotaApi;
import com.shoebill.consumption.dto.UserQuotaCheckResult;
import com.shoebill.inference.internal.service.InferenceAffinityStore.AffinityTarget;
import com.shoebill.resourcegroup.dto.GroupModelPolicyView;
import com.shoebill.resourcegroup.api.ResourceGroupApi;
import com.shoebill.supplier.dto.ClientProtocol;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.dto.SupplierModelView;
import com.shoebill.supplier.api.SupplierPoolApi;
import com.shoebill.supplier.dto.UpstreamAccountCandidate;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * 双范围路由与选源器（方案 C）：
 * - supplier/model：仅指定供应商模型；
 * - model：资源组授权的全部同名供应商模型。
 * 严格按 PRD 3A 顺序判定：404 模型不存在 -> 403 无权限 -> 503 无可用来源 -> 403 #100005 额度不足 -> 429 单次超 TPM -> 选源（优先级 > 亲和 > 负载均衡）。
 */
@Component
public class InferenceRouter {

    public static final String SCOPE_EXPLICIT = "EXPLICIT_SUPPLIER_MODEL";
    public static final String SCOPE_AUTO = "AUTO_MODEL";

    private final SupplierCatalogApi supplierCatalogApi;
    private final SupplierPoolApi supplierPoolApi;
    private final ResourceGroupApi resourceGroupApi;
    private final UserQuotaApi userQuotaApi;
    private final InferenceAffinityStore affinityStore;
    private final AtomicInteger rrCursor = new AtomicInteger(0);

    public InferenceRouter(
            SupplierCatalogApi supplierCatalogApi,
            SupplierPoolApi supplierPoolApi,
            ResourceGroupApi resourceGroupApi,
            UserQuotaApi userQuotaApi,
            InferenceAffinityStore affinityStore
    ) {
        this.supplierCatalogApi = supplierCatalogApi;
        this.supplierPoolApi = supplierPoolApi;
        this.resourceGroupApi = resourceGroupApi;
        this.userQuotaApi = userQuotaApi;
        this.affinityStore = affinityStore;
    }

    public String determineScope(String requestedModel) {
        if (requestedModel != null && requestedModel.contains("/")
                && supplierCatalogApi.findBySupplierModelCode(requestedModel).isPresent()) {
            return SCOPE_EXPLICIT;
        }
        return SCOPE_AUTO;
    }

    public RoutedSelection selectCandidate(
            long userId,
            long groupId,
            String requestedModel,
            String affinityKey,
            long estInputTokens,
            long estOutputTokensOverride,
            Set<String> excludedAccountCodes,
            boolean isFailoverAttempt
    ) {
        return selectCandidate(userId, groupId, requestedModel, affinityKey,
                estInputTokens, estOutputTokensOverride, excludedAccountCodes,
                isFailoverAttempt, ClientProtocol.CHAT);
    }

    public RoutedSelection selectCandidate(
            long userId,
            long groupId,
            String requestedModel,
            String affinityKey,
            long estInputTokens,
            long estOutputTokensOverride,
            Set<String> excludedAccountCodes,
            boolean isFailoverAttempt,
            ClientProtocol clientProtocol
    ) {
        ClientProtocol effectiveProtocol = clientProtocol == null ? ClientProtocol.CHAT : clientProtocol;
        String scope = determineScope(requestedModel);
        List<SupplierModelView> scopeModels;
        if (SCOPE_EXPLICIT.equals(scope)) {
            scopeModels = supplierCatalogApi.findBySupplierModelCode(requestedModel)
                    .map(List::of)
                    .orElse(List.of());
        } else {
            scopeModels = supplierCatalogApi.findByModelCode(requestedModel);
        }
        if (scopeModels.isEmpty()) {
            throw new BizException(404, GatewayErrorCodes.MODEL_NOT_FOUND,
                    "Model not found or disabled: " + requestedModel);
        }

        // 4. 资源组权限与启用过滤
        List<AuthorizedSource> authorized = new ArrayList<>();
        for (SupplierModelView sm : scopeModels) {
            if (!"active".equals(sm.status())) {
                continue;
            }
            Optional<GroupModelPolicyView> gmOpt = resourceGroupApi.getGroupModelPolicy(groupId, sm.id());
            if (gmOpt.isPresent() && gmOpt.get().capacityPercent().compareTo(BigDecimal.ZERO) > 0) {
                authorized.add(new AuthorizedSource(sm, gmOpt.get()));
            }
        }
        if (authorized.isEmpty()) {
            boolean anyActiveInScope = scopeModels.stream().anyMatch(m -> "active".equals(m.status()));
            if (!anyActiveInScope) {
                throw new BizException(404, GatewayErrorCodes.MODEL_NOT_FOUND,
                        "Model not found or disabled: " + requestedModel);
            }
            throw new BizException(403, GatewayErrorCodes.MODEL_FORBIDDEN,
                    "Model access forbidden for your group.");
        }

        // 4.1 按客户端入口协议过滤候选（Chat 与 System One 双向隔离）
        List<AuthorizedSource> protocolCompatible = authorized.stream()
                .filter(src -> src.model().upstreamProtocol() != null
                        && src.model().upstreamProtocol().supports(effectiveProtocol))
                .toList();
        if (protocolCompatible.isEmpty()) {
            if (isFailoverAttempt) {
                return null;
            }
            throw new BizException(400, GatewayErrorCodes.CLIENT_PROTOCOL_UNSUPPORTED,
                    "Client protocol " + effectiveProtocol.name() + " is not supported by model: " + requestedModel);
        }

        // 4a. 筛选有未排除可用账号的来源
        List<AuthorizedWithAccounts> withAccounts = new ArrayList<>();
        for (AuthorizedSource auth : protocolCompatible) {
            List<UpstreamAccountCandidate> candidates = supplierPoolApi.getCandidates(
                    auth.model().id(), excludedAccountCodes);
            if (!candidates.isEmpty()) {
                withAccounts.add(new AuthorizedWithAccounts(auth.model(), auth.groupPolicy(), candidates));
            }
        }
        if (withAccounts.isEmpty()) {
            if (isFailoverAttempt) {
                return null;
            }
            throw new BizException(503, GatewayErrorCodes.NO_AVAILABLE_UPSTREAM,
                    "No available upstream source for model: " + requestedModel);
        }

        // 5. 排除用户可用预算无法覆盖的来源（全部排除时返回 403 #100005）
        List<AuthorizedWithAccounts> budgetOk = new ArrayList<>();
        UserQuotaCheckResult lastDeniedBudget = null;
        for (AuthorizedWithAccounts item : withAccounts) {
            long estOut = estOutputTokensOverride > 0L ? estOutputTokensOverride : item.model().maxOutputTokens();
            BigDecimal estCost = supplierPoolApi.estimateUserCostUsd(item.model().id(), estInputTokens, estOut);
            UserQuotaCheckResult qCheck = userQuotaApi.precheck(userId, estCost);
            if (qCheck.allowed()) {
                budgetOk.add(item);
            } else {
                lastDeniedBudget = qCheck;
            }
        }
        if (budgetOk.isEmpty()) {
            BigDecimal rem = lastDeniedBudget == null ? BigDecimal.ZERO : lastDeniedBudget.remainingQuotaUsd();
            String reset = lastDeniedBudget == null ? null : lastDeniedBudget.resetTime();
            throw new BizException(
                    403,
                    GatewayErrorCodes.INSUFFICIENT_QUOTA,
                    "User spending quota exceeded.",
                    rem,
                    reset
            );
        }

        // 6. 排除单次预估超过组整分钟 TPM 上限的来源（全部排除时返回 429 #200002）
        List<AuthorizedWithAccounts> tpmOk = new ArrayList<>();
        for (AuthorizedWithAccounts item : budgetOk) {
            long estOut = estOutputTokensOverride > 0L ? estOutputTokensOverride : item.model().maxOutputTokens();
            long estTotal = estInputTokens + estOut;
            long groupTpm = item.groupPolicy().groupTpm();
            if (groupTpm <= 0L || estTotal <= groupTpm) {
                tpmOk.add(item);
            }
        }
        if (tpmOk.isEmpty()) {
            throw new BizException(429, GatewayErrorCodes.SINGLE_REQUEST_OVER_TPM,
                    "Estimated tokens exceed group TPM limit.");
        }

        // 7. 综合模型优先级、同级亲和与负载选择最终来源
        List<FlatOption> flat = new ArrayList<>();
        for (AuthorizedWithAccounts item : tpmOk) {
            for (UpstreamAccountCandidate acc : item.candidates()) {
                int effPriority = item.model().priority() * 10_000 + acc.priority();
                flat.add(new FlatOption(item.model(), item.groupPolicy(), acc, effPriority));
            }
        }
        flat.sort(Comparator
                .comparingInt(FlatOption::effectivePriority)
                .thenComparingLong(o -> o.account().activeConcurrency())
                .thenComparingLong(o -> o.account().accountId()));

        int topPriority = flat.get(0).effectivePriority();
        List<FlatOption> topTier = flat.stream()
                .filter(o -> o.effectivePriority() == topPriority)
                .toList();

        // 同优先级优先命中仍在可用范围中的亲和来源
        Optional<AffinityTarget> aff = affinityStore.get(affinityKey);
        if (aff.isPresent()) {
            AffinityTarget target = aff.get();
            for (FlatOption opt : topTier) {
                if (opt.model().id() == target.modelId()
                        && opt.account().accountCode().equals(target.accountCode())) {
                    return toSelection(scope, opt, estInputTokens, estOutputTokensOverride);
                }
            }
        }

        // 最小负载 + 同负载轮询
        long minConc = topTier.stream().mapToLong(o -> o.account().activeConcurrency()).min().orElse(0L);
        List<FlatOption> leastLoaded = topTier.stream()
                .filter(o -> o.account().activeConcurrency() == minConc)
                .toList();
        FlatOption chosen = leastLoaded.get(Math.floorMod(rrCursor.getAndIncrement(), leastLoaded.size()));
        return toSelection(scope, chosen, estInputTokens, estOutputTokensOverride);
    }

    private static RoutedSelection toSelection(
            String scope,
            FlatOption chosen,
            long estInputTokens,
            long estOutputTokensOverride
    ) {
        long estOut = estOutputTokensOverride > 0L ? estOutputTokensOverride : chosen.model().maxOutputTokens();
        return new RoutedSelection(
                scope,
                chosen.model(),
                chosen.groupPolicy(),
                chosen.account(),
                estInputTokens,
                estOut,
                estInputTokens + estOut
        );
    }

    private record AuthorizedSource(SupplierModelView model, GroupModelPolicyView groupPolicy) {}

    private record AuthorizedWithAccounts(
            SupplierModelView model,
            GroupModelPolicyView groupPolicy,
            List<UpstreamAccountCandidate> candidates
    ) {}

    private record FlatOption(
            SupplierModelView model,
            GroupModelPolicyView groupPolicy,
            UpstreamAccountCandidate account,
            int effectivePriority
    ) {}

    public record RoutedSelection(
            String schedulingScope,
            SupplierModelView model,
            GroupModelPolicyView groupPolicy,
            UpstreamAccountCandidate account,
            long estInputTokens,
            long estOutputTokens,
            long estTotalTokens
    ) {}
}
