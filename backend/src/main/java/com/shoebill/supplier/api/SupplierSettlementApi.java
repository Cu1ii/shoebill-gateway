package com.shoebill.supplier.api;

import com.shoebill.supplier.dto.SupplierSettlementCommand;
import com.shoebill.supplier.dto.SupplierSettlementResult;

/**
 * 上游调用结算与余额预留释放契约（模块依赖方向：inference -> supplier）。
 * <p>
 * 按计费模式分流处理：按量付费（{@link com.shoebill.supplier.dto.BillingMode#PAY_AS_YOU_GO}）扣减余额并记账，
 * 订阅制（{@link com.shoebill.supplier.dto.BillingMode#SUBSCRIPTION}）记录订阅用量；结算通过 {@code settlementKey} 保证幂等。
 */
public interface SupplierSettlementApi {

    /**
     * 执行一次调用结算（或订阅用量记账），重复提交相同结算键时返回幂等回放结果。
     */
    SupplierSettlementResult settle(SupplierSettlementCommand command);

    /**
     * 释放未实际消费或剩余的余额预留额度。
     */
    void releaseUnusedReservation(String balanceScopeCode, String reservationId);
}
