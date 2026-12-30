package com.shoebill.gateway.admin;

import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.proxy.PendingRequestRegistry;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.GroupModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ModelPolicy;
import com.shoebill.ratelimiter.CapacityMath;
import com.shoebill.ratelimiter.RateLimiterFacade;
import com.shoebill.reporter.CapacityGaugeRow;
import com.shoebill.reporter.ShoebillReporter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class CapacitySyncTask {

    private static final Logger log = LoggerFactory.getLogger(CapacitySyncTask.class);

    private final ConfigSnapshotStore snapshotStore;
    private final RateLimiterFacade rateLimiterFacade;
    private final PendingRequestRegistry pendingRequestRegistry;
    private final ShoebillReporter reporter;
    private final ShoebillProperties properties;

    public CapacitySyncTask(
            ConfigSnapshotStore snapshotStore,
            RateLimiterFacade rateLimiterFacade,
            PendingRequestRegistry pendingRequestRegistry,
            ShoebillReporter reporter,
            ShoebillProperties properties
    ) {
        this.snapshotStore = snapshotStore;
        this.rateLimiterFacade = rateLimiterFacade;
        this.pendingRequestRegistry = pendingRequestRegistry;
        this.reporter = reporter;
        this.properties = properties;
    }

    @Scheduled(fixedDelay = 2000L)
    public void syncCapacityGauges() {
        try {
            GatewayConfigSnapshot snap = snapshotStore.get();
            Map<String, Long> queuedByGm = pendingRequestRegistry.queuedCountByGroupModel();
            String instId = properties.instance().id();

            Map<Long, List<GroupModelPolicy>> byModel = new HashMap<>();
            for (GroupModelPolicy gm : snap.allGroupModels()) {
                byModel.computeIfAbsent(gm.modelId(), id -> new ArrayList<>()).add(gm);
            }

            List<CapacityGaugeRow> rows = new ArrayList<>();
            for (ModelPolicy model : snap.byModelId().values()) {
                BigDecimal factor = rateLimiterFacade.readCurrentDownscaleFactor(model.modelId());
                long modelAvailable = CapacityMath.effectiveModelConcurrency(model.totalConcurrency(), factor);
                List<GroupModelPolicy> slices = byModel.getOrDefault(model.modelId(), List.of());

                long modelActiveSum = 0L;
                Map<Long, Long> groupActiveMap = new HashMap<>();
                for (GroupModelPolicy gm : slices) {
                    long ga = rateLimiterFacade.readGroupActiveConcurrency(gm.groupId(), model.modelId());
                    groupActiveMap.put(gm.groupId(), ga);
                    modelActiveSum += ga;
                }

                if (slices.isEmpty()) {
                    rows.add(new CapacityGaugeRow(
                            model.modelCode(),
                            "",
                            instId,
                            model.totalConcurrency(),
                            modelAvailable,
                            0L,
                            0L,
                            0L,
                            0L,
                            0L
                    ));
                } else {
                    for (GroupModelPolicy gm : slices) {
                        long groupAvailable = CapacityMath.effectiveGroupConcurrency(
                                model.totalConcurrency(), factor, gm.capacityPercent());
                        long groupActive = groupActiveMap.getOrDefault(gm.groupId(), 0L);
                        long queued = queuedByGm.getOrDefault(gm.groupId() + ":" + model.modelId(), 0L);
                        rows.add(new CapacityGaugeRow(
                                model.modelCode(),
                                gm.groupName(),
                                instId,
                                model.totalConcurrency(),
                                modelAvailable,
                                modelActiveSum,
                                gm.groupConfiguredConc(),
                                groupAvailable,
                                groupActive,
                                queued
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
