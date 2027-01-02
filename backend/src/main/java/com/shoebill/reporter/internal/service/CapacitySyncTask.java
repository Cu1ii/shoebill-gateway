package com.shoebill.reporter.internal.service;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.ratelimiter.api.CapacityMath;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import com.shoebill.reporter.dto.CapacityGaugeRow;
import com.shoebill.reporter.api.ShoebillReporter;
import com.shoebill.resourcegroup.dto.GroupModelPolicyView;
import com.shoebill.resourcegroup.api.ResourceGroupApi;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.dto.SupplierModelView;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 容量定期同步任务，周期性汇总模型与资源组的配置、可用、活跃并发及实时排队数并刷新上报容量指标。
 */
@Component
public class CapacitySyncTask {

    private static final Logger log = LoggerFactory.getLogger(CapacitySyncTask.class);

    private final SupplierCatalogApi supplierCatalogApi;
    private final ResourceGroupApi resourceGroupApi;
    private final ObjectProvider<RateLimiterFacade> rateLimiterProvider;
    private final ShoebillReporter reporter;
    private final ShoebillProperties properties;

    public CapacitySyncTask(
            SupplierCatalogApi supplierCatalogApi,
            ResourceGroupApi resourceGroupApi,
            ObjectProvider<RateLimiterFacade> rateLimiterProvider,
            ShoebillReporter reporter,
            ShoebillProperties properties
    ) {
        this.supplierCatalogApi = supplierCatalogApi;
        this.resourceGroupApi = resourceGroupApi;
        this.rateLimiterProvider = rateLimiterProvider;
        this.reporter = reporter;
        this.properties = properties;
    }

    /**
     * 每 2 秒同步一次容量快照；限流器未就绪时跳过，单轮异常仅记录告警不影响后续周期。
     */
    @Scheduled(fixedDelay = 2000L)
    public void syncCapacityGauges() {
        RateLimiterFacade rateLimiterFacade = rateLimiterProvider.getIfAvailable();
        if (rateLimiterFacade == null) {
            return;
        }
        try {
            Map<String, Long> queuedByGm = reporter.queuedCountByGroupModel();
            String instId = properties.instance().id();
            Map<Long, List<GroupModelPolicyView>> byModel = new HashMap<>();
            for (GroupModelPolicyView gm : resourceGroupApi.listAllGroupModels()) {
                byModel.computeIfAbsent(gm.modelId(), id -> new ArrayList<>()).add(gm);
            }

            List<CapacityGaugeRow> rows = new ArrayList<>();
            for (SupplierModelView model : supplierCatalogApi.listAllModels()) {
                BigDecimal factor = rateLimiterFacade.readCurrentDownscaleFactor(model.id());
                long modelAvailable = CapacityMath.effectiveModelConcurrency(model.totalConcurrency(), factor);
                List<GroupModelPolicyView> slices = byModel.getOrDefault(model.id(), List.of());

                long modelActiveSum = 0L;
                Map<Long, Long> groupActiveMap = new HashMap<>();
                for (GroupModelPolicyView gm : slices) {
                    long ga = rateLimiterFacade.readGroupActiveConcurrency(gm.groupId(), model.id());
                    groupActiveMap.put(gm.groupId(), ga);
                    modelActiveSum += ga;
                }

                if (slices.isEmpty()) {
                    rows.add(new CapacityGaugeRow(
                            model.modelCode(), "", instId,
                            model.totalConcurrency(), modelAvailable, 0L,
                            0L, 0L, 0L, 0L
                    ));
                } else {
                    for (GroupModelPolicyView gm : slices) {
                        long groupAvailable = CapacityMath.effectiveGroupConcurrency(
                                model.totalConcurrency(), factor, gm.capacityPercent());
                        long groupActive = groupActiveMap.getOrDefault(gm.groupId(), 0L);
                        long queued = queuedByGm.getOrDefault(gm.groupId() + ":" + model.id(), 0L);
                        rows.add(new CapacityGaugeRow(
                                model.modelCode(), gm.groupName(), instId,
                                model.totalConcurrency(), modelAvailable, modelActiveSum,
                                gm.groupConcurrency(), groupAvailable, groupActive, queued
                        ));
                    }
                }
            }
            reporter.refreshCapacityGauges(rows);
        } catch (Exception ex) {
            log.warn("CapacitySyncTask skipped cycle: {}", ex.getMessage());
        }
    }
}
