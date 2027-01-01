package com.shoebill.supplier;

public interface SupplierSettlementApi {

    SupplierSettlementResult settle(SupplierSettlementCommand command);

    void releaseUnusedReservation(String balanceScopeCode, String reservationId);
}
