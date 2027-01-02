package com.shoebill.consumption.api;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 统一美元计价工具：全部使用 BigDecimal，最终结果保留 6 位小数并向上取整 (CEILING)。
 */
public final class PricingCalculator {

    public static final BigDecimal ZERO_USD = BigDecimal.ZERO.setScale(6, RoundingMode.HALF_UP);
    private static final BigDecimal MILLION = new BigDecimal("1000000");

    private PricingCalculator() {}

    public static BigDecimal calculateBaseApiCostUsd(
            long inputTokens,
            long cachedInputTokens,
            long outputTokens,
            BigDecimal inputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            BigDecimal outputPricePerMillion
    ) {
        long safeInput = Math.max(0L, inputTokens);
        long safeCached = Math.max(0L, Math.min(safeInput, cachedInputTokens));
        long uncachedInput = safeInput - safeCached;
        long safeOutput = Math.max(0L, outputTokens);

        BigDecimal inPrice = inputPricePerMillion == null ? ZERO_USD : inputPricePerMillion;
        BigDecimal cachedPrice = cachedInputPricePerMillion == null ? inPrice : cachedInputPricePerMillion;
        BigDecimal outPrice = outputPricePerMillion == null ? ZERO_USD : outputPricePerMillion;

        BigDecimal uncachedCost = BigDecimal.valueOf(uncachedInput).multiply(inPrice);
        BigDecimal cachedCost = BigDecimal.valueOf(safeCached).multiply(cachedPrice);
        BigDecimal outCost = BigDecimal.valueOf(safeOutput).multiply(outPrice);
        return uncachedCost.add(cachedCost).add(outCost).divide(MILLION, 6, RoundingMode.CEILING);
    }

    public static BigDecimal calculateUserCostUsd(BigDecimal baseApiCostUsd, BigDecimal priceMultiplier) {
        if (baseApiCostUsd == null || baseApiCostUsd.compareTo(BigDecimal.ZERO) <= 0) {
            return ZERO_USD;
        }
        BigDecimal mult = (priceMultiplier == null || priceMultiplier.compareTo(BigDecimal.ZERO) <= 0)
                ? BigDecimal.ONE
                : priceMultiplier;
        return baseApiCostUsd.multiply(mult).setScale(6, RoundingMode.CEILING);
    }

    public static boolean isZeroOutputWaived(String disposition, long outputTokens) {
        return outputTokens <= 0L
                && ("caller_cancelled".equals(disposition) || "exec_timeout".equals(disposition));
    }

    public static long usdToMicro(BigDecimal usd) {
        if (usd == null || usd.compareTo(BigDecimal.ZERO) <= 0) {
            return 0L;
        }
        return usd.multiply(MILLION).setScale(0, RoundingMode.CEILING).longValue();
    }

    public static BigDecimal microToUsd(long micro) {
        if (micro <= 0L) {
            return ZERO_USD;
        }
        return BigDecimal.valueOf(micro).divide(MILLION, 6, RoundingMode.HALF_UP);
    }
}
