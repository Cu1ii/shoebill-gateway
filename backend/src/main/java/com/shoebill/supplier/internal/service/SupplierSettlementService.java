package com.shoebill.supplier.internal.service;

import com.shoebill.supplier.SupplierSettlementApi;
import com.shoebill.supplier.SupplierSettlementCommand;
import com.shoebill.supplier.SupplierSettlementResult;
import com.shoebill.supplier.SupplierType;
import com.shoebill.supplier.internal.service.SupplierSnapshotStore.ProviderInternal;
import org.springframework.stereotype.Service;

@Service
public class SupplierSettlementService implements SupplierSettlementApi {

    private final SupplierSnapshotStore snapshotStore;
    private final SupplierBalanceService balanceService;

    public SupplierSettlementService(
            SupplierSnapshotStore snapshotStore,
            SupplierBalanceService balanceService
    ) {
        this.snapshotStore = snapshotStore;
        this.balanceService = balanceService;
    }

    @Override
    public SupplierSettlementResult settle(SupplierSettlementCommand command) {
        ProviderInternal provider = snapshotStore.get().provider(command.supplierId()).orElse(null);
        if (command.supplierType() == SupplierType.SUBSCRIPTION
                || (provider != null && provider.supplierType() == SupplierType.SUBSCRIPTION)) {
            return balanceService.recordSubscriptionUsage(command);
        }
        return balanceService.settleApiBalance(provider, command);
    }

    @Override
    public void releaseUnusedReservation(String balanceScopeCode, String reservationId) {
        balanceService.releaseReservation(balanceScopeCode, reservationId);
    }
}
