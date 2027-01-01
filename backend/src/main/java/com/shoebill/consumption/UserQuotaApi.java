package com.shoebill.consumption;

import java.math.BigDecimal;

public interface UserQuotaApi {

    UserQuotaCheckResult precheck(long userId, BigDecimal estimatedUserCostUsd);

    UserQuotaReserveResult reserve(long userId, String reservationId, BigDecimal estimatedUserCostUsd);

    void releaseReservation(long userId, String reservationId);
}
