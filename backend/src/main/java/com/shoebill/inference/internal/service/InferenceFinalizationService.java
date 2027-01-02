package com.shoebill.inference.internal.service;

import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.consumption.dto.TokenUsageRecorded;
import com.shoebill.consumption.dto.TokenUsageRecorded.AttemptUsage;
import com.shoebill.inference.internal.entity.InferenceAttemptRow;
import com.shoebill.inference.internal.entity.InferenceRequestRow;
import com.shoebill.inference.internal.mapper.InferenceAttemptMapper;
import com.shoebill.inference.internal.mapper.InferenceRequestMapper;
import com.shoebill.reporter.dto.RequestMetricEvent;
import com.shoebill.reporter.api.ShoebillReporter;
import com.shoebill.supplier.dto.SupplierResourceFeedbackEvent;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 推理请求终态服务：
 * - 在同一数据库事务中保存 inference_requests + inference_attempts 并发布持久化 TokenUsageRecorded 事件；
 * - 异步发布供应商健康/资源异常反馈事件 SupplierResourceFeedbackEvent。
 */
@Service
public class InferenceFinalizationService {

    private final InferenceRequestMapper requestMapper;
    private final InferenceAttemptMapper attemptMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final ShoebillReporter reporter;

    public InferenceFinalizationService(
            InferenceRequestMapper requestMapper,
            InferenceAttemptMapper attemptMapper,
            ApplicationEventPublisher eventPublisher,
            ShoebillReporter reporter
    ) {
        this.requestMapper = requestMapper;
        this.attemptMapper = attemptMapper;
        this.eventPublisher = eventPublisher;
        this.reporter = reporter;
    }

    @Transactional
    public void finalizeAndPublish(FinalizationPayload payload) {
        LocalDateTime finishTime = payload.finishTime() == null ? TimeFormats.now() : payload.finishTime();
        LocalDateTime createTime = payload.createTime() == null ? finishTime : payload.createTime();

        List<AttemptUsage> attempts = payload.attempts() == null ? List.of() : payload.attempts();
        AttemptUsage last = attempts.isEmpty() ? null : attempts.get(attempts.size() - 1);
        long totalIn = 0L;
        long totalCached = 0L;
        long totalOut = 0L;
        boolean anyFirstToken = false;
        for (AttemptUsage att : attempts) {
            totalIn += Math.max(0L, att.inputTokens());
            totalCached += Math.max(0L, att.cachedInputTokens());
            totalOut += Math.max(0L, att.outputTokens());
            if (att.firstTokenReceived()) {
                anyFirstToken = true;
            }
        }

        InferenceRequestRow reqRow = new InferenceRequestRow();
        reqRow.setRequestId(payload.requestId());
        reqRow.setRequestedModel(payload.requestedModel() == null ? "" : payload.requestedModel());
        reqRow.setSchedulingScope(payload.schedulingScope() == null ? InferenceRouter.SCOPE_AUTO : payload.schedulingScope());
        reqRow.setUserId(payload.userId());
        reqRow.setUserCode(payload.userCode());
        reqRow.setApiKeyId(payload.apiKeyId());
        reqRow.setApiKeyCode(payload.apiKeyCode());
        reqRow.setGroupId(payload.groupId());
        reqRow.setGroupCode(payload.groupCode());
        reqRow.setDisposition(payload.disposition());
        reqRow.setRejectReason(payload.rejectReason());
        reqRow.setTriggerCondition(payload.triggerCondition());
        reqRow.setHttpStatus(payload.httpStatus());
        reqRow.setErrorCode(payload.errorCode());
        reqRow.setReasoningEffort(payload.reasoningEffort());
        reqRow.setQueueWaitMs(payload.queueWaitMs());
        reqRow.setExecDurationMs(payload.execDurationMs());
        reqRow.setAttemptCount(attempts.size());
        reqRow.setFirstTokenReceived(anyFirstToken ? 1 : 0);
        if (last != null) {
            reqRow.setFinalSupplierCode(last.supplierCode());
            reqRow.setFinalModelCode(last.modelCode());
            reqRow.setFinalAccountCode(last.accountCode());
        }
        reqRow.setInputTokens(totalIn);
        reqRow.setCachedInputTokens(totalCached);
        reqRow.setOutputTokens(totalOut);
        reqRow.setUpstreamStopped(payload.upstreamStopped() == null ? null : (payload.upstreamStopped() ? 1 : 0));
        reqRow.setInstanceId(payload.instanceId());
        reqRow.setCreateTime(createTime);
        reqRow.setFinishTime(finishTime);
        requestMapper.insertIgnore(reqRow);

        if (!attempts.isEmpty()) {
            List<InferenceAttemptRow> attRows = new ArrayList<>(attempts.size());
            for (AttemptUsage att : attempts) {
                InferenceAttemptRow ar = new InferenceAttemptRow();
                ar.setRequestId(payload.requestId());
                ar.setAttemptId(att.attemptId());
                ar.setAttemptNo(att.attemptNo());
                ar.setSupplierId(att.supplierId());
                ar.setSupplierCode(att.supplierCode());
                ar.setModelId(att.modelId());
                ar.setModelCode(att.modelCode());
                ar.setAccountId(att.accountId());
                ar.setAccountCode(att.accountCode());
                ar.setFirstTokenReceived(att.firstTokenReceived() ? 1 : 0);
                ar.setStatus(att.status());
                ar.setFailReason(att.failReason());
                ar.setHttpStatus(att.httpStatus());
                ar.setInputTokens(att.inputTokens());
                ar.setCachedInputTokens(att.cachedInputTokens());
                ar.setOutputTokens(att.outputTokens());
                ar.setUserReservationId(att.userReservationId());
                ar.setSupplierReservationId(att.supplierReservationId());
                ar.setFeeKnown(att.feeKnown() ? 1 : 0);
                ar.setStartTime(att.startTime());
                ar.setFinishTime(att.finishTime());
                attRows.add(ar);
            }
            attemptMapper.insertBatch(attRows);
        }

        String eventId = CodeGenerator.newCode("evt");
        TokenUsageRecorded usageEvent = new TokenUsageRecorded(
                eventId,
                payload.requestId(),
                payload.requestedModel(),
                payload.schedulingScope(),
                payload.userId(),
                payload.userCode(),
                payload.username(),
                payload.apiKeyId(),
                payload.apiKeyCode(),
                payload.keyPrefix(),
                payload.groupId(),
                payload.groupCode(),
                payload.groupName(),
                payload.reasoningEffort(),
                payload.disposition(),
                payload.rejectReason(),
                payload.triggerCondition(),
                payload.httpStatus(),
                payload.errorCode(),
                payload.queueWaitMs(),
                payload.execDurationMs(),
                payload.upstreamStopped(),
                payload.success(),
                payload.instanceId(),
                createTime,
                finishTime,
                attempts
        );
        eventPublisher.publishEvent(usageEvent);

        String modelMetric = last != null && last.modelCode() != null ? last.modelCode()
                : (payload.requestedModel() == null ? "unknown" : payload.requestedModel());
        String provMetric = last != null && last.supplierName() != null ? last.supplierName() : "unknown";
        String acctMetric = last != null && last.accountName() != null ? last.accountName() : "none";
        String groupMetric = payload.groupName() == null ? "unknown" : payload.groupName();
        String outcomeClass = payload.success() ? "success"
                : ("caller_cancelled".equals(payload.disposition()) ? "cancelled" : "failed");
        reporter.recordRequest(new RequestMetricEvent(
                modelMetric,
                groupMetric,
                provMetric,
                acctMetric,
                payload.disposition(),
                payload.rejectReason(),
                payload.triggerCondition(),
                outcomeClass,
                payload.queueWaitMs(),
                payload.execDurationMs(),
                payload.success(),
                BigDecimal.ZERO,
                totalIn,
                totalCached,
                totalOut
        ));
    }

    @Transactional
    public void publishResourceFeedback(SupplierResourceFeedbackEvent feedbackEvent) {
        if (feedbackEvent != null) {
            eventPublisher.publishEvent(feedbackEvent);
        }
    }

    public record FinalizationPayload(
            String requestId,
            String requestedModel,
            String schedulingScope,
            Long userId,
            String userCode,
            String username,
            Long apiKeyId,
            String apiKeyCode,
            String keyPrefix,
            Long groupId,
            String groupCode,
            String groupName,
            String reasoningEffort,
            String disposition,
            String rejectReason,
            String triggerCondition,
            int httpStatus,
            String errorCode,
            long queueWaitMs,
            long execDurationMs,
            Boolean upstreamStopped,
            boolean success,
            String instanceId,
            LocalDateTime createTime,
            LocalDateTime finishTime,
            List<AttemptUsage> attempts
    ) {}
}
