package com.shoebill.consumption.internal.admin;

import com.shoebill.consumption.internal.admin.ConsumptionDtos.AccountQuotaDashboardResponse;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.AttemptSettlementDto;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.ConsumptionAnalyticsResponse;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.ReconcileReq;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.UsageRecordsPageDto;
import com.shoebill.consumption.internal.service.ConsumptionAnalyticsService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 消费与额度管理端控制器，挂载于 {@code /admin/api}：
 * 提供用量明细分页查询、单次请求尝试结算明细、账号配额多维看板、
 * 消费多维聚合分析，以及待对账列表查询与人工对账核销入口。
 */
@RestController
@RequestMapping("/admin/api")
public class ConsumptionAdminController {

    private final ConsumptionAnalyticsService analyticsService;

    public ConsumptionAdminController(ConsumptionAnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    @GetMapping("/records")
    public UsageRecordsPageDto getRecords(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize,
            @RequestParam(value = "startTime", required = false) String startTime,
            @RequestParam(value = "endTime", required = false) String endTime,
            @RequestParam(value = "userId", required = false) Long userId,
            @RequestParam(value = "apiKeyId", required = false) Long apiKeyId,
            @RequestParam(value = "groupId", required = false) Long groupId,
            @RequestParam(value = "modelId", required = false) Long modelId,
            @RequestParam(value = "disposition", required = false) String disposition,
            @RequestParam(value = "rejectReason", required = false) String rejectReason,
            @RequestParam(value = "triggerCondition", required = false) String triggerCondition,
            @RequestParam(value = "reasoningEffort", required = false) String reasoningEffort,
            @RequestParam(value = "search", required = false) String search
    ) {
        return analyticsService.queryRecords(
                page, pageSize, startTime, endTime, userId, apiKeyId, groupId, modelId,
                disposition, rejectReason, triggerCondition, reasoningEffort, search
        );
    }

    @GetMapping("/records/{requestId}/attempts")
    public List<AttemptSettlementDto> getRequestAttempts(@PathVariable("requestId") String requestId) {
        return analyticsService.listRequestAttempts(requestId);
    }

    @GetMapping("/dashboard/account-quota")
    public AccountQuotaDashboardResponse getAccountQuotaDashboard(
            @RequestParam(value = "providerId", required = false) Long providerId,
            @RequestParam(value = "providerKeyId", required = false) Long providerKeyId,
            @RequestParam(value = "modelId", required = false) Long modelId,
            @RequestParam(value = "window", required = false) String window
    ) {
        return analyticsService.getAccountQuotaDashboard(providerId, providerKeyId, modelId, window);
    }

    @GetMapping("/consumption/analytics")
    public ConsumptionAnalyticsResponse getAnalytics(
            @RequestParam(value = "startTime", required = false) String startTime,
            @RequestParam(value = "endTime", required = false) String endTime,
            @RequestParam(value = "userId", required = false) Long userId,
            @RequestParam(value = "apiKeyId", required = false) Long apiKeyId,
            @RequestParam(value = "groupId", required = false) Long groupId,
            @RequestParam(value = "providerId", required = false) Long providerId,
            @RequestParam(value = "modelId", required = false) Long modelId,
            @RequestParam(value = "disposition", required = false) String disposition
    ) {
        return analyticsService.queryAnalytics(
                startTime, endTime, userId, apiKeyId, groupId, providerId, modelId, disposition);
    }

    @GetMapping("/consumption/pending-reconcile")
    public List<AttemptSettlementDto> listPendingReconcile(
            @RequestParam(value = "limit", defaultValue = "50") int limit
    ) {
        return analyticsService.listPendingReconcile(limit);
    }

    @PostMapping("/consumption/reconcile/{settlementKey}")
    public AttemptSettlementDto reconcileSettlement(
            @PathVariable("settlementKey") String settlementKey,
            @RequestBody(required = false) ReconcileReq req
    ) {
        return analyticsService.reconcileSettlement(settlementKey, req);
    }
}
