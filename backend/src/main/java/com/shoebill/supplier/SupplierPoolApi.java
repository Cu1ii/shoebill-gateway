package com.shoebill.supplier;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

public interface SupplierPoolApi {

    List<UpstreamAccountCandidate> getCandidates(long modelId, Set<String> excludedAccountCodes);

    boolean hasAnySchedulableCandidate(long modelId, Set<String> excludedAccountCodes);

    BigDecimal estimateApiCostUsd(long modelId, long estInputTokens, long estMaxOutputTokens);

    BigDecimal estimateUserCostUsd(long modelId, long estInputTokens, long estMaxOutputTokens);

    AcquiredResourceHandle acquireResource(
            long modelId,
            String accountCode,
            String attemptId,
            long estInputTokens,
            long estMaxOutputTokens
    );

    void releaseResource(String reservationId, String accountCode, boolean confirmNoCost);

    boolean verifyReservationOwner(String reservationId, String accountCode);
}
