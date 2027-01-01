package com.shoebill.reporter.internal.service;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.ratelimiter.CapacityMath;
import com.shoebill.ratelimiter.RateLimiterFacade;
import com.shoebill.reporter.CapacityGaugeRow;
import com.shoebill.reporter.ShoebillReporter;
import com.shoebill.resourcegroup.GroupModelPolicyView;
import com.shoebill.resourcegroup.ResourceGroupApi;
import com.shoebill.supplier.SupplierCatalogApi;
import com.shoebill.supplier.SupplierModelView;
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
