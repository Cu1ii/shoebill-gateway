package com.shoebill.consumption;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record UserQuotaReserveResult(
        boolean reserved,
        String reservationId,
        BigDecimal remainingQuotaUsd,
        String resetTime,
        LocalDateTime windowStartTime,
        boolean pausedForOverage
) {}
