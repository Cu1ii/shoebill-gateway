package com.shoebill.supplier.internal.service;

import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.api.SupplierSettlementApi;
import com.shoebill.supplier.dto.SupplierSettlementCommand;
import com.shoebill.supplier.dto.SupplierSettlementResult;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import org.springframework.stereotype.Service;

/**
 * 供应商结算门面服务，根据计费模式将请求结算路由到余额服务的订阅用量记账或按量付费余额结算流程。
 * 只要命令指定为 {@code SUBSCRIPTION} 或数据库中供应商为订阅模式，即走订阅记账；具体扣费原子性、幂等与预留释放由 {@link SupplierBalanceService} 保证。
 */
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
