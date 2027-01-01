package com.shoebill.supplier.internal.service;

import com.shoebill.common.util.TimeFormats;
import com.shoebill.supplier.SupplierResourceFeedbackEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
public class SupplierFeedbackListener {

    private static final Logger log = LoggerFactory.getLogger(SupplierFeedbackListener.class);

    private final SupplierHealthStore healthStore;
    private final SupplierSnapshotStore snapshotStore;

    public SupplierFeedbackListener(
            SupplierHealthStore healthStore,
            SupplierSnapshotStore snapshotStore
    ) {
        this.healthStore = healthStore;
        this.snapshotStore = snapshotStore;
    }

    @ApplicationModuleListener
    public void onResourceFeedback(SupplierResourceFeedbackEvent event) {
        if (event == null || event.accountId() <= 0L) {
            return;
        }
        try {
            long tsMs = event.occurredTime() == null
                    ? System.currentTimeMillis()
                    : TimeFormats.toEpochMs(event.occurredTime());
            healthStore.applyFeedback(
                    event.accountId(),
                    event.accountCode(),
                    event.balanceScopeCode(),
                    event.errorCategory(),
                    event.retryAfterSeconds(),
                    tsMs
            );
            snapshotStore.reloadNow();
        } catch (Exception ex) {
            log.error("Failed applying supplier resource feedback eventId={} account={}",
                    event.eventId(), event.accountCode(), ex);
            throw ex;
        }
    }
}
