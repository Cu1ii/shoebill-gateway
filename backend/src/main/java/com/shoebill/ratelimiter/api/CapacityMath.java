package com.shoebill.ratelimiter.api;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Pure BigDecimal capacity & downscale calculations shared across admission, sync gauges, and admin previews.
 */
public final class CapacityMath {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal RECOVER_WINDOW_MS = new BigDecimal("60000");

    private CapacityMath() {
    }

    public static long groupConfiguredConcurrency(long totalConc, BigDecimal groupPercent) {
        Objects.requireNonNull(groupPercent, "groupPercent must not be null");
        long safeTotal = Math.max(1L, totalConc);
        long computed = BigDecimal.valueOf(safeTotal)
                .multiply(groupPercent)
                .divide(HUNDRED, 0, RoundingMode.CEILING)
                .longValueExact();
        return Math.max(1L, computed);
    }

    public static long effectiveModelConcurrency(long totalConc, BigDecimal factor) {
        Objects.requireNonNull(factor, "factor must not be null");
        long safeTotal = Math.max(1L, totalConc);
        long computed = BigDecimal.valueOf(safeTotal)
                .multiply(factor)
                .setScale(0, RoundingMode.FLOOR)
                .longValueExact();
        return Math.max(1L, computed);
    }

    public static long effectiveGroupConcurrency(long totalConc, BigDecimal factor, BigDecimal groupPercent) {
        long effModelConc = effectiveModelConcurrency(totalConc, factor);
        long computed = BigDecimal.valueOf(effModelConc)
                .multiply(groupPercent)
                .divide(HUNDRED, 0, RoundingMode.CEILING)
                .longValueExact();
        return Math.max(1L, computed);
    }

    public static long groupRate(Long totalRate, BigDecimal groupPercent) {
        Objects.requireNonNull(groupPercent, "groupPercent must not be null");
        if (totalRate == null || totalRate <= 0L) {
            return 0L;
        }
        long computed = BigDecimal.valueOf(totalRate)
                .multiply(groupPercent)
                .divide(HUNDRED, 0, RoundingMode.FLOOR)
                .longValueExact();
        return Math.max(1L, computed);
    }

    public static BigDecimal currentDownscaleFactor(
            BigDecimal anchorFactor,
            long last429Ms,
            long nowMs,
            long recoverAfterMs,
            BigDecimal recoverStep
    ) {
        BigDecimal safeAnchor = anchorFactor == null ? BigDecimal.ONE : anchorFactor;
        BigDecimal safeRecoverStep = recoverStep == null ? new BigDecimal("0.10") : recoverStep;
        long quietMs = nowMs - last429Ms;
        if (last429Ms <= 0L || quietMs <= recoverAfterMs) {
            return safeAnchor.setScale(6, RoundingMode.HALF_UP);
        }
        BigDecimal extra = BigDecimal.valueOf(quietMs - recoverAfterMs)
                .divide(RECOVER_WINDOW_MS, 6, RoundingMode.HALF_UP)
                .multiply(safeRecoverStep);
        BigDecimal recovered = safeAnchor.add(extra).setScale(6, RoundingMode.HALF_UP);
        return recovered.compareTo(BigDecimal.ONE) > 0 ? new BigDecimal("1.000000") : recovered;
    }

    public static BigDecimal nextDownscaleFactor(BigDecimal curFactor, BigDecimal factorStep, BigDecimal minFactor) {
        BigDecimal safeCur = curFactor == null ? BigDecimal.ONE : curFactor;
        BigDecimal safeStep = factorStep == null ? new BigDecimal("0.80") : factorStep;
        BigDecimal safeMin = minFactor == null ? new BigDecimal("0.50") : minFactor;
        BigDecimal next = safeCur.multiply(safeStep).setScale(6, RoundingMode.HALF_UP);
        BigDecimal scaledMin = safeMin.setScale(6, RoundingMode.HALF_UP);
        return next.compareTo(scaledMin) < 0 ? scaledMin : next;
    }
}
