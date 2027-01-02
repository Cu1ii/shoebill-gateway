package com.shoebill.supplier.internal.service;

import com.shoebill.supplier.BillingMode;
import com.shoebill.supplier.SupplierSettlementApi;
import com.shoebill.supplier.SupplierSettlementCommand;
import com.shoebill.supplier.SupplierSettlementResult;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import org.springframework.stereotype.Service;

@Service
public class SupplierSettlementService implements SupplierSettlementApi {

    private final SupplierReadRepository readRepository;
    private final SupplierBalanceService balanceService;

    public SupplierSettlementService(
            SupplierReadRepository readRepository,
            SupplierBalanceService balanceService
    ) {
        this.readRepository = readRepository;
        this.balanceService = balanceService;
    }

    @Override
    public SupplierSettlementResult settle(SupplierSettlementCommand command) {
        ProviderRecord provider = readRepository.findProvider(command.supplierId()).orElse(null);
        if (command.billingMode() == BillingMode.SUBSCRIPTION
                || (provider != null && provider.billingMode() == BillingMode.SUBSCRIPTION)) {
            return balanceService.recordSubscriptionUsage(command);
        }
        return balanceService.settleApiBalance(provider, command);
    }

    @Override
    public void releaseUnusedReservation(String balanceScopeCode, String reservationId) {
        balanceService.releaseReservation(balanceScopeCode, reservationId);
    }
}
