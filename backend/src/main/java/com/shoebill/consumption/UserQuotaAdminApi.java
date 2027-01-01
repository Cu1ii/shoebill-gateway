package com.shoebill.consumption;

import java.math.BigDecimal;
import java.util.Map;

public interface UserQuotaAdminApi {

    UserQuotaSummary getOrDefaultQuota(long userId);

    Map<Long, UserQuotaSummary> listAllQuotas();

    UserQuotaSummary upsertUserQuota(
            long userId,
            String userCode,
            String quotaPeriod,
            BigDecimal quotaLimit,
            boolean resetWindow
    );
}
