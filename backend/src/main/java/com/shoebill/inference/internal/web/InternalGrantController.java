package com.shoebill.inference.internal.web;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.inference.internal.service.PendingRequest;
import com.shoebill.inference.internal.service.PendingRequest.LocalState;
import com.shoebill.inference.internal.service.PendingRequestRegistry;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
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

/**
 * 跨实例内网排队授权（grant）回调接收端点（{@code POST /internal/ratelimiter/grant}）。
 * <p>用于 {@code ratelimiter} 跨实例唤醒场景：当排队票据在另一实例被放行时，由对端实例携带内部令牌回调本机，
 * 本机完成本地 {@link PendingRequest} 接管并启动实际上游请求。</p>
 * <p>鉴权与安全边界：使用 {@code X-Internal-Token} 与配置的 {@code security.internalToken()} 做常量时间比较
 * （{@link MessageDigest#isEqual}），不一致直接返回 401，避免时序侧信道。幂等与状态边界：已结束/运行中请求返回
 * 200 且 {@code duplicate=true}；请求不存在、已取消/超时、已过截止时间或状态竞争失败返回 410，已取消/超时项会触发
 * 本地排队超时清理。接管成功时先将租约通过 {@link RateLimiterFacade#promoteToFormalLease} 提升为正式租约，
 * 再把 {@code startUpstreamAsync} 投递到 {@code admissionExecutor} 异步执行，不阻塞内网回调线程；提升或投递失败时
 * 回滚释放租约并标记请求结束，返回 410（{@code takeover_failed}）。</p>
 */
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

    /**
     * 校验内网令牌与请求状态幂等性，完成 CAS 状态迁移后提升正式租约并异步发起上游调用；
     * 业务响应通过 {@code accepted}/{@code reason}/{@code duplicate} 字段向对端反馈接管结果。
     */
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
