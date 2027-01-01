package com.shoebill.consumption.internal.service;

import com.shoebill.common.util.TimeFormats;
import com.shoebill.consumption.PricingCalculator;
import com.shoebill.consumption.TokenUsageRecorded;
import com.shoebill.consumption.TokenUsageRecorded.AttemptUsage;
import com.shoebill.consumption.internal.mapper.ConsumptionSettlementMapper;
import com.shoebill.consumption.internal.mapper.UsageRecordMapper;
import com.shoebill.consumption.internal.mapper.entity.ConsumptionSettlementRow;
import com.shoebill.consumption.internal.mapper.entity.UsageRecordRow;
import com.shoebill.consumption.internal.service.UserBudgetService.BudgetLuaResult;
import com.shoebill.supplier.SupplierCatalogApi;
import com.shoebill.supplier.SupplierPricing;
import com.shoebill.supplier.SupplierSettlementApi;
import com.shoebill.supplier.SupplierSettlementCommand;
import com.shoebill.supplier.SupplierSettlementResult;
import com.shoebill.supplier.SupplierType;
import java.math.BigDecimal;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * TokenUsageRecorded 持久化事件监听器：
 * 1. 按 eventId / requestId / settlementKey 幂等去重；
 * 2. 首次计价时向 supplier 查询价格并保存待结算明细及计价依据（重试沿用已保存单价与倍率）；
 * 3. 费用未知时记为 PENDING_RECONCILE 且不释放预留；
 * 4. 费用已明确时同步调用 SupplierSettlementApi.settle(...) 并完成用户额度结算及 usage_records 归档。
 */
@Component
public class ConsumptionEventListener {

    private static final Logger log = LoggerFactory.getLogger(ConsumptionEventListener.class);

    private final ConsumptionSettlementMapper settlementMapper;
    private final UsageRecordMapper usageRecordMapper;
    private final SupplierCatalogApi supplierCatalogApi;
    private final SupplierSettlementApi supplierSettlementApi;
    private final UserBudgetService userBudgetService;

    public ConsumptionEventListener(
            ConsumptionSettlementMapper settlementMapper,
            UsageRecordMapper usageRecordMapper,
            SupplierCatalogApi supplierCatalogApi,
            SupplierSettlementApi supplierSettlementApi,
            UserBudgetService userBudgetService
    ) {
        this.settlementMapper = settlementMapper;
        this.usageRecordMapper = usageRecordMapper;
        this.supplierCatalogApi = supplierCatalogApi;
        this.supplierSettlementApi = supplierSettlementApi;
        this.userBudgetService = userBudgetService;
    }

    @ApplicationModuleListener
    public void onTokenUsageRecorded(TokenUsageRecorded event) {
        if (event == null || event.requestId() == null) {
            return;
        }
        // 已生成请求级最终记录且无遗留状态，直接幂等返回
        UsageRecordRow existingRecord = usageRecordMapper.selectByRequestId(event.requestId());
        if (existingRecord != null) {
            log.debug("TokenUsageRecorded already processed idempotently for requestId={}", event.requestId());
            return;
        }

        List<AttemptUsage> attempts = event.attempts();
        long totalIn = 0L;
        long totalCached = 0L;
        long totalOut = 0L;
        BigDecimal totalApiCost = PricingCalculator.ZERO_USD;
        BigDecimal totalUserCost = PricingCalculator.ZERO_USD;
        BigDecimal lastMultiplier = BigDecimal.ONE.setScale(6);
        boolean anyPendingReconcile = false;
        boolean anyOverage = false;
        AttemptUsage finalAttempt = attempts.isEmpty() ? null : attempts.get(attempts.size() - 1);

        for (AttemptUsage att : attempts) {
            totalIn += Math.max(0L, att.inputTokens());
            totalCached += Math.max(0L, att.cachedInputTokens());
            totalOut += Math.max(0L, att.outputTokens());

            String settlementKey = "cs:" + event.requestId() + ":" + att.attemptId();
            ConsumptionSettlementRow locked = getOrCreateSettlementLock(event, att, settlementKey);
            lastMultiplier = locked.getPriceMultiplier() == null
                    ? BigDecimal.ONE.setScale(6) : locked.getPriceMultiplier();

            if (!Boolean.TRUE.equals(locked.getFeeKnown() != null && locked.getFeeKnown() == 1)) {
                anyPendingReconcile = true;
                continue;
            }

            if ("SETTLED".equals(locked.getSettlementStatus())
                    || "OVERAGE".equals(locked.getSettlementStatus())
                    || "RELEASED".equals(locked.getSettlementStatus())) {
                totalApiCost = totalApiCost.add(safeUsd(locked.getApiCostUsd()));
                totalUserCost = totalUserCost.add(safeUsd(locked.getUserCostUsd()));
                if ("OVERAGE".equals(locked.getSettlementStatus())) {
                    anyOverage = true;
                }
                continue;
            }

            // 未实际向供应商发出请求且确认无费用的中止尝试：直接释放预留
            if ("ABORTED_PRE_SEND".equals(att.status())) {
                releaseAttemptReservations(event, att);
                locked.setSettlementStatus("RELEASED");
                settlementMapper.updateSettlementResult(locked);
                continue;
            }

            BigDecimal apiCost = safeUsd(locked.getApiCostUsd());
            BigDecimal userCost = safeUsd(locked.getUserCostUsd());
            boolean overage = false;
            BigDecimal overageAmt = PricingCalculator.ZERO_USD;

            if (att.supplierId() != null && att.accountId() != null) {
                SupplierType sType = parseSupplierType(locked.getSupplierType());
                SupplierSettlementResult sRes = supplierSettlementApi.settle(new SupplierSettlementCommand(
                        settlementKey,
                        event.requestId(),
                        att.attemptId(),
                        att.supplierId(),
                        att.supplierCode(),
                        att.accountId(),
                        att.accountCode(),
                        att.balanceScopeCode() == null ? att.supplierCode() : att.balanceScopeCode(),
                        sType,
                        att.supplierReservationId(),
                        apiCost,
                        userCost,
                        att.inputTokens(),
                        att.cachedInputTokens(),
                        att.outputTokens()
                ));
                if (sRes.overageUsd() != null && sRes.overageUsd().compareTo(BigDecimal.ZERO) > 0) {
                    overage = true;
                    overageAmt = overageAmt.add(sRes.overageUsd());
                }
            }

            if (event.userId() != null && event.userId() > 0L) {
                BudgetLuaResult uRes = userBudgetService.settleAttempt(
                        event.userId(),
                        att.userReservationId(),
                        settlementKey,
                        userCost,
                        att.quotaWindowStartTime()
                );
                if (uRes.overageMicro() > 0L) {
                    overage = true;
                    overageAmt = overageAmt.add(PricingCalculator.microToUsd(uRes.overageMicro()));
                }
            }

            locked.setOverageUsd(overageAmt);
            locked.setSettlementStatus(overage ? "OVERAGE" : "SETTLED");
            settlementMapper.updateSettlementResult(locked);

            totalApiCost = totalApiCost.add(apiCost);
            totalUserCost = totalUserCost.add(userCost);
            if (overage) {
                anyOverage = true;
            }
        }

        UsageRecordRow rec = new UsageRecordRow();
        rec.setRequestId(event.requestId());
        rec.setEventId(event.eventId());
        rec.setApiKeyId(event.apiKeyId());
        rec.setApiKeyCode(event.apiKeyCode());
        rec.setKeyPrefix(event.keyPrefix());
        rec.setUserId(event.userId());
        rec.setUserCode(event.userCode());
        rec.setUsername(event.username());
        rec.setGroupId(event.groupId());
        rec.setGroupCode(event.groupCode());
        rec.setGroupName(event.groupName());
        if (finalAttempt != null) {
            rec.setProviderId(finalAttempt.supplierId());
            rec.setSupplierCode(finalAttempt.supplierCode());
            rec.setProviderName(finalAttempt.supplierName());
            rec.setSupportsCancel(Boolean.TRUE.equals(finalAttempt.supportsCancel()) ? 1 : 0);
            rec.setProviderKeyId(finalAttempt.accountId());
            rec.setAccountCode(finalAttempt.accountCode());
            rec.setProviderKeyName(finalAttempt.accountName());
            rec.setModelId(finalAttempt.modelId());
            rec.setModelCode(finalAttempt.modelCode() == null ? event.requestedModel() : finalAttempt.modelCode());
        } else {
            rec.setModelCode(event.requestedModel() == null ? "" : event.requestedModel());
        }
        rec.setRequestedModel(event.requestedModel() == null ? "" : event.requestedModel());
        rec.setReasoningEffort(event.reasoningEffort());
        rec.setCreateTime(event.createTime() == null ? TimeFormats.now() : event.createTime());
        rec.setFinishTime(event.finishTime() == null ? TimeFormats.now() : event.finishTime());
        rec.setDisposition(event.disposition());
        rec.setRejectReason(event.rejectReason());
        rec.setTriggerCondition(event.triggerCondition());
        rec.setHttpStatus(event.httpStatus());
        rec.setErrorCode(event.errorCode());
        rec.setQueueWaitMs(event.queueWaitMs());
        rec.setExecDurationMs(event.execDurationMs());
        rec.setInputTokens(totalIn);
        rec.setCachedInputTokens(totalCached);
        rec.setOutputTokens(totalOut);
        rec.setApiCostUsd(totalApiCost);
        rec.setPriceMultiplier(lastMultiplier);
        rec.setCostUsd(totalUserCost);
        String finalStatus = anyPendingReconcile ? "PENDING_RECONCILE"
                : (anyOverage ? "OVERAGE_RECORDED" : (attempts.isEmpty() ? "NO_CHARGE" : "SETTLED"));
        rec.setSettlementStatus(finalStatus);
        rec.setUpstreamStopped(event.upstreamStopped() == null ? null : (event.upstreamStopped() ? 1 : 0));
        rec.setAttemptCount(attempts.size());
        rec.setIsSuccess(event.success() ? 1 : 0);
        rec.setInstanceId(event.instanceId());
        usageRecordMapper.insertIgnore(rec);
    }

    /**
     * 首次处理时查询当前价格并保存待结算明细与计价依据；重试时先查已有明细，绝不重新取价。
     */
    private ConsumptionSettlementRow getOrCreateSettlementLock(
            TokenUsageRecorded event,
            AttemptUsage att,
            String settlementKey
    ) {
        ConsumptionSettlementRow existing = settlementMapper.selectBySettlementKey(settlementKey);
        if (existing != null) {
            return existing;
        }
        SupplierPricing pricing = att.modelId() == null
                ? null
                : supplierCatalogApi.getPricing(att.modelId()).orElse(null);

        BigDecimal inPrice = pricing == null ? PricingCalculator.ZERO_USD : pricing.inputPricePerMillion();
        BigDecimal cachedPrice = pricing == null ? inPrice : pricing.cachedInputPricePerMillion();
        BigDecimal outPrice = pricing == null ? PricingCalculator.ZERO_USD : pricing.outputPricePerMillion();
        BigDecimal mult = pricing == null ? BigDecimal.ONE.setScale(6) : pricing.priceMultiplier();
        String sType = pricing != null ? pricing.supplierType().name()
                : (att.supplierType() == null ? SupplierType.API_KEY.name() : att.supplierType());

        BigDecimal apiCost = att.feeKnown()
                ? PricingCalculator.calculateBaseApiCostUsd(
                        att.inputTokens(), att.cachedInputTokens(), att.outputTokens(),
                        inPrice, cachedPrice, outPrice)
                : PricingCalculator.ZERO_USD;
        boolean waived = att.feeKnown() && PricingCalculator.isZeroOutputWaived(event.disposition(), att.outputTokens());
        BigDecimal userCost = (!att.feeKnown() || waived)
                ? PricingCalculator.ZERO_USD
                : PricingCalculator.calculateUserCostUsd(apiCost, mult);

        ConsumptionSettlementRow row = new ConsumptionSettlementRow();
        row.setEventId(event.eventId());
        row.setRequestId(event.requestId());
        row.setAttemptId(att.attemptId());
        row.setSettlementKey(settlementKey);
        row.setUserId(event.userId());
        row.setUserCode(event.userCode());
        row.setSupplierId(att.supplierId());
        row.setSupplierCode(att.supplierCode());
        row.setModelId(att.modelId());
        row.setModelCode(att.modelCode());
        row.setAccountId(att.accountId());
        row.setAccountCode(att.accountCode());
        row.setSupplierType(sType);
        row.setUserReservationId(att.userReservationId());
        row.setSupplierReservationId(att.supplierReservationId());
        row.setInputPricePerMillion(inPrice);
        row.setCachedInputPricePerMillion(cachedPrice);
        row.setOutputPricePerMillion(outPrice);
        row.setPriceMultiplier(mult);
        row.setInputTokens(att.inputTokens());
        row.setCachedInputTokens(att.cachedInputTokens());
        row.setOutputTokens(att.outputTokens());
        row.setZeroOutputWaived(waived ? 1 : 0);
        row.setApiCostUsd(apiCost);
        row.setUserCostUsd(userCost);
        row.setOverageUsd(PricingCalculator.ZERO_USD);
        row.setFeeKnown(att.feeKnown() ? 1 : 0);
        row.setSettlementStatus(att.feeKnown() ? "PENDING_SETTLE" : "PENDING_RECONCILE");
        row.setQuotaWindowStartTime(att.quotaWindowStartTime());
        row.setReconcileNote(att.feeKnown() ? "" : "上游费用未知，待对账核销");
        settlementMapper.insertIgnore(row);
        ConsumptionSettlementRow persisted = settlementMapper.selectBySettlementKey(settlementKey);
        return persisted == null ? row : persisted;
    }

    private void releaseAttemptReservations(TokenUsageRecorded event, AttemptUsage att) {
        if (event.userId() != null && att.userReservationId() != null) {
            userBudgetService.releaseReservation(event.userId(), att.userReservationId());
        }
        if (att.supplierReservationId() != null && att.balanceScopeCode() != null) {
            supplierSettlementApi.releaseUnusedReservation(att.balanceScopeCode(), att.supplierReservationId());
        }
    }

    private static BigDecimal safeUsd(BigDecimal v) {
        return v == null ? PricingCalculator.ZERO_USD : v;
    }

    private static SupplierType parseSupplierType(String raw) {
        if (raw != null && "SUBSCRIPTION".equalsIgnoreCase(raw.trim())) {
            return SupplierType.SUBSCRIPTION;
        }
        return SupplierType.API_KEY;
    }
}
