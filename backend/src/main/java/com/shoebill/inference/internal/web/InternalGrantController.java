package com.shoebill.inference.internal.web;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.inference.internal.service.PendingRequest;
import com.shoebill.inference.internal.service.PendingRequest.LocalState;
import com.shoebill.inference.internal.service.PendingRequestRegistry;
import com.shoebill.ratelimiter.RateLimiterFacade;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InternalGrantController {

    private static final Logger log = LoggerFactory.getLogger(InternalGrantController.class);

    private final ShoebillProperties properties;
    private final PendingRequestRegistry pendingRequestRegistry;
    private final RateLimiterFacade rateLimiterFacade;
    private final ExecutorService admissionExecutor;

    public InternalGrantController(
            ShoebillProperties properties,
            PendingRequestRegistry pendingRequestRegistry,
            RateLimiterFacade rateLimiterFacade,
            ExecutorService admissionExecutor
    ) {
        this.properties = properties;
        this.pendingRequestRegistry = pendingRequestRegistry;
        this.rateLimiterFacade = rateLimiterFacade;
        this.admissionExecutor = admissionExecutor;
    }

    @PostMapping(value = "/internal/ratelimiter/grant",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> acceptGrant(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestBody GrantRequest body
    ) {
        if (!constantTimeEquals(properties.security().internalToken(), token)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("accepted", false));
        }
        String requestId = body == null || body.requestId() == null ? "" : body.requestId().trim();
        if (requestId.isEmpty()) {
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(Map.of("accepted", false, "reason", "request_gone"));
        }

        if (pendingRequestRegistry.isRecentlyFinished(requestId)) {
            return ResponseEntity.ok(Map.of("accepted", true, "duplicate", true, "requestId", requestId));
        }

        PendingRequest pr = pendingRequestRegistry.get(requestId);
        if (pr == null) {
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(Map.of("accepted", false, "reason", "request_gone"));
        }

        LocalState cur = pr.currentState();
        if (cur == LocalState.RUNNING || cur == LocalState.FINISHED) {
            return ResponseEntity.ok(Map.of("accepted", true, "duplicate", true, "requestId", requestId));
        }
        if (cur == LocalState.CANCELLED || cur == LocalState.TIMED_OUT
                || System.currentTimeMillis() >= pr.deadlineMs()) {
            admissionExecutor.execute(pr::triggerQueuedTimeout);
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(Map.of("accepted", false, "reason", "request_gone"));
        }

        if (!pr.tryTransitionToRunning()) {
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(Map.of("accepted", false, "reason", "already_taken_or_closed"));
        }

        pr.cancelQueueTimers();
        try {
            rateLimiterFacade.promoteToFormalLease(pr.lease());
            admissionExecutor.execute(pr::startUpstreamAsync);
            return ResponseEntity.ok(Map.of("accepted", true, "requestId", requestId));
        } catch (Exception ex) {
            log.error("Failed promoting lease or starting upstream on grant handoff for {}", requestId, ex);
            try {
                rateLimiterFacade.releaseAndSettle(pr.lease(), 0L);
            } catch (Exception rollbackEx) {
                log.error("Failed local rollback on takeover failure for {}", requestId, rollbackEx);
            }
            pendingRequestRegistry.markFinished(pr);
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(Map.of("accepted", false, "reason", "takeover_failed"));
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)
        );
    }

    public record GrantRequest(String requestId, Long leaseTtlMs) {}
}
