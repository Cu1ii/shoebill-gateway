package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.Extension;
import com.shoebill.supplier.api.UpstreamEntitlementSyncAdapter.EntitlementObservation;
import com.shoebill.supplier.internal.extension.ExtensionModels.EntitlementObserveContext;
import java.math.BigDecimal;
import java.net.http.HttpHeaders;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Codex Responses 响应头权益观测扩展。
 */
@Extension(bizId = "ENTITLEMENT", useCase = "CODEX_RESPONSES")
public class CodexEntitlementObserveExt implements EntitlementObserveExtPt {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Override
    public List<EntitlementObservation> observeFromHeaders(EntitlementObserveContext context) {
        HttpHeaders headers = context.headers();
        if (headers == null) {
            return List.of();
        }
        List<EntitlementObservation> results = new ArrayList<>();
        addWindowIfPresent(headers, results, "5h",
                "x-codex-primary-used-percent", "x-codex-primary-reset-at");
        addWindowIfPresent(headers, results, "1w",
                "x-codex-secondary-used-percent", "x-codex-secondary-reset-at");
        return results;
    }

    private static void addWindowIfPresent(
            HttpHeaders headers,
            List<EntitlementObservation> out,
            String windowCode,
            String pctHeader,
            String resetHeader
    ) {
        String pctRaw = headers.firstValue(pctHeader).orElse(null);
        if (pctRaw == null || pctRaw.isBlank()) {
            return;
        }
        BigDecimal usedPct;
        try {
            usedPct = new BigDecimal(pctRaw.trim());
        } catch (NumberFormatException ignored) {
            return;
        }
        LocalDateTime resetTime = parseResetTime(headers.firstValue(resetHeader).orElse(null));
        String status = usedPct.compareTo(HUNDRED) >= 0 ? "EXHAUSTED" : "ACTIVE";
        out.add(new EntitlementObservation(
                "global", windowCode, "PERCENT", null, HUNDRED, usedPct, resetTime, "HEADER", status
        ));
    }

    private static LocalDateTime parseResetTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long epoch = Long.parseLong(raw.trim());
            return LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch), ZONE);
        } catch (Exception ignored) {
            return null;
        }
    }
}
