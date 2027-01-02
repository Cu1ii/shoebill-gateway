package com.shoebill.supplier.internal.extension;

import com.fasterxml.jackson.databind.JsonNode;
import com.shoebill.supplier.dto.ClientProtocol;
import com.shoebill.supplier.dto.SupplierResponse;
import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 扩展点内部上下文与结果类型（不跨领域暴露）。
 */
public final class ExtensionModels {
    private ExtensionModels() {}

    public record UpstreamInvokeContext(
            String requestId,
            String attemptId,
            ProviderRecord provider,
            String upstreamModel,
            AccountRecord account,
            ClientProtocol clientProtocol,
            JsonNode requestBody,
            boolean stream,
            String sessionAffinityKey,
            Duration timeout
    ) {}

    public static final class UpstreamParseState {
        private final String attemptId;
        private final long fallbackInputTokens;
        private final AtomicBoolean streamDone = new AtomicBoolean(false);
        private final Map<String, Object> attributes = new HashMap<>();
        private SupplierResponse.Usage lastUsage;
        private String finishReason;
        private SupplierResponse.Terminal terminalOverride;

        public UpstreamParseState(String attemptId, long fallbackInputTokens) {
            this.attemptId = attemptId;
            this.fallbackInputTokens = Math.max(0L, fallbackInputTokens);
        }

        public String attemptId() {
            return attemptId;
        }

        public long fallbackInputTokens() {
            return fallbackInputTokens;
        }

        public boolean isStreamDone() {
            return streamDone.get();
        }

        public void markStreamDone() {
            streamDone.set(true);
        }

        public SupplierResponse.Usage getLastUsage() {
            return lastUsage;
        }

        public void setLastUsage(SupplierResponse.Usage lastUsage) {
            this.lastUsage = lastUsage;
        }

        public String getFinishReason() {
            return finishReason;
        }

        public void setFinishReason(String finishReason) {
            this.finishReason = finishReason;
        }

        public SupplierResponse.Terminal getTerminalOverride() {
            return terminalOverride;
        }

        public void setTerminalOverride(SupplierResponse.Terminal terminalOverride) {
            this.terminalOverride = terminalOverride;
        }

        public Map<String, Object> attributes() {
            return attributes;
        }
    }

    public record UpstreamErrorResult(
            SupplierResponse.ErrorCategory category,
            SupplierResponse.ImpactScope scope,
            boolean failoverEligiblePreFirstOutput,
            Duration retryAfter,
            int upstreamHttpStatus,
            String detailMessage
    ) {}

    public record CredentialAuthContext(
            ProviderRecord provider,
            AccountRecord account,
            CredentialMaterial credential,
            HttpRequest.Builder requestBuilder
    ) {}

    public record OAuthTokenResult(
            boolean success,
            String accessToken,
            String refreshToken,
            String idToken,
            LocalDateTime expiresTime,
            boolean permanentFailure,
            int httpStatus,
            String errorCode,
            String errorMessage
    ) {
        public static OAuthTokenResult failed(boolean permanent, int httpStatus, String errorCode, String message) {
            return new OAuthTokenResult(false, null, null, null, null, permanent, httpStatus, errorCode, message);
        }
    }

    public record EntitlementObserveContext(
            ProviderRecord provider,
            AccountRecord account,
            int statusCode,
            HttpHeaders headers
    ) {}
}
