package com.shoebill.consumption.internal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.BizException;
import com.shoebill.consumption.api.PricingCalculator;
import com.shoebill.consumption.api.UserQuotaAdminApi;
import com.shoebill.consumption.api.UserQuotaApi;
import com.shoebill.consumption.dto.UserQuotaCheckResult;
import com.shoebill.consumption.dto.UserQuotaReserveResult;
import com.shoebill.consumption.dto.UserQuotaSummary;
import com.shoebill.consumption.internal.mapper.UserQuotaMapper;
import com.shoebill.consumption.internal.mapper.entity.UserQuotaRow;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientConfigurationBuilder;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.StaticSessionCredentialsProvider;
import org.apache.rocketmq.client.apis.consumer.ConsumeResult;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.FilterExpressionType;
import org.apache.rocketmq.client.apis.consumer.PushConsumer;
import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * 用户美元预算服务（consumption 领域独占）：
 * - 封装 `user_budget_ops.lua` 原子预检、预留、释放、结算（含跨窗口保护与超额暂停）；
 * - 按 userId 有序发送 RocketMQ (`topic_user_quota/tag_sync`) 异步单调回写 `user_quotas`。
 */
@Service
public class UserBudgetService implements UserQuotaApi, UserQuotaAdminApi, SmartInitializingSingleton, SmartLifecycle, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(UserBudgetService.class);
    private static final long KEY_TTL_SECONDS = 7L * 86_400L;

    private final RedissonClient redissonClient;
    private final UserQuotaMapper userQuotaMapper;
    private final ShoebillProperties properties;
    private final ObjectMapper objectMapper;
    private final String luaBody;

    private final ConcurrentHashMap<Long, CompletableFuture<Void>> userSendChains = new ConcurrentHashMap<>();
    private final ArrayBlockingQueue<QuotaSyncEvent> retryQueue = new ArrayBlockingQueue<>(10_000);
    private final Set<Long> recentActiveUsers = ConcurrentHashMap.newKeySet();
    private final ExecutorService sendExecutor = Executors.newFixedThreadPool(4, r ->
            Thread.ofPlatform().daemon(true).name("shoebill-user-quota-mq-").unstarted(r));

    private volatile String luaSha;
    private volatile Producer quotaProducer;
    private volatile PushConsumer quotaConsumer;
    private volatile boolean running;

    public UserBudgetService(
            RedissonClient redissonClient,
            UserQuotaMapper userQuotaMapper,
            ShoebillProperties properties,
            ObjectMapper objectMapper
    ) {
        this.redissonClient = redissonClient;
        this.userQuotaMapper = userQuotaMapper;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.luaBody = loadLua("lua/user_budget_ops.lua");
    }

    @Override
    public void afterSingletonsInstantiated() {
        try {
            this.luaSha = redissonClient.getScript(StringCodec.INSTANCE).scriptLoad(luaBody);
        } catch (Exception ex) {
            log.warn("Preloading user_budget_ops.lua deferred: {}", ex.getMessage());
        }
    }

    @Override
    public void start() {
        if (running) {
            return;
        }
        ShoebillProperties.Rocketmq mq = properties.rocketmq();
        if (mq == null || mq.endpoints() == null || mq.endpoints().isBlank()) {
            running = true;
            return;
        }
        try {
            ClientServiceProvider csp = ClientServiceProvider.loadService();
            ClientConfigurationBuilder builder = ClientConfiguration.newBuilder()
                    .setEndpoints(mq.endpoints())
                    .enableSsl(mq.enableSsl());
            if (mq.accessKey() != null && !mq.accessKey().isBlank()) {
                builder.setCredentialProvider(new StaticSessionCredentialsProvider(
                        mq.accessKey(), mq.secretKey() == null ? "" : mq.secretKey()));
            }
            ClientConfiguration cfg = builder.build();
            this.quotaProducer = csp.newProducerBuilder()
                    .setClientConfiguration(cfg)
                    .setTopics(mq.quotaTopic())
                    .build();
            this.quotaConsumer = csp.newPushConsumerBuilder()
                    .setClientConfiguration(cfg)
                    .setConsumerGroup(mq.quotaConsumerGroup())
                    .setSubscriptionExpressions(Map.of(
                            mq.quotaTopic(),
                            new FilterExpression(mq.quotaTag(), FilterExpressionType.TAG)
                    ))
                    .setConsumptionThreadCount(8)
                    .setEnableFifoConsumeAccelerator(false)
                    .setMessageListener(this::onQuotaMessage)
                    .build();
            this.running = true;
            log.info("Started consumption quota MQ producer/consumer on topic={}, group={}",
                    mq.quotaTopic(), mq.quotaConsumerGroup());
        } catch (Exception ex) {
            log.warn("Consumption quota RocketMQ startup deferred: {}", ex.getMessage());
        }
    }

    @Override
    public UserQuotaCheckResult precheck(long userId, BigDecimal estimatedUserCostUsd) {
        UserQuotaRow row = userQuotaMapper.selectByUserId(userId);
        BudgetLuaResult res = evalBudget("check", userId, row, null, null,
                PricingCalculator.usdToMicro(estimatedUserCostUsd), 0L);
        String resetTime = res.resetMs() > 0L ? TimeFormats.formatEpochMs(res.resetMs()) : null;
        BigDecimal remaining = res.limitMicro() < 0L ? null : PricingCalculator.microToUsd(res.availableMicro());
        return new UserQuotaCheckResult(res.ok(), remaining, resetTime, res.pausedForOverage());
    }

    @Override
    public UserQuotaReserveResult reserve(long userId, String reservationId, BigDecimal estimatedUserCostUsd) {
        UserQuotaRow row = userQuotaMapper.selectByUserId(userId);
        BudgetLuaResult res = evalBudget("reserve", userId, row, reservationId, null,
                PricingCalculator.usdToMicro(estimatedUserCostUsd), 0L);
        String resetTime = res.resetMs() > 0L ? TimeFormats.formatEpochMs(res.resetMs()) : null;
        BigDecimal remaining = res.limitMicro() < 0L ? null : PricingCalculator.microToUsd(res.availableMicro());
        LocalDateTime winStart = TimeFormats.fromEpochMs(res.windowStartMs());
        return new UserQuotaReserveResult(res.ok(), reservationId, remaining, resetTime, winStart, res.pausedForOverage());
    }

    @Override
    public void releaseReservation(long userId, String reservationId) {
        if (reservationId == null || reservationId.isBlank()) {
            return;
        }
        UserQuotaRow row = userQuotaMapper.selectByUserId(userId);
        evalBudget("release", userId, row, reservationId, null, 0L, 0L);
    }

    public BudgetLuaResult settleAttempt(
            long userId,
            String reservationId,
            String settlementKey,
            BigDecimal userCostUsd,
            LocalDateTime expectedWindowStart
    ) {
        UserQuotaRow row = userQuotaMapper.selectByUserId(userId);
        long expectedWinMs = expectedWindowStart == null ? 0L : TimeFormats.toEpochMs(expectedWindowStart);
        BudgetLuaResult res = evalBudget("settle", userId, row, reservationId, settlementKey,
                PricingCalculator.usdToMicro(userCostUsd), expectedWinMs);
        if (!res.ok() && res.statusCode() == 9) {
            throw new IllegalStateException("Conflicting user budget settlement amount for key=" + settlementKey);
        }
        if (res.windowStartMs() > 0L) {
            enqueueQuotaSync(userId, res);
        }
        return res;
    }

    @Override
    public UserQuotaSummary getOrDefaultQuota(long userId) {
        UserQuotaRow row = userQuotaMapper.selectByUserId(userId);
        if (row == null) {
            return new UserQuotaSummary(userId, "usr_" + userId, null, null,
                    PricingCalculator.ZERO_USD, PricingCalculator.ZERO_USD, PricingCalculator.ZERO_USD,
                    false, null, null);
        }
        return toSummary(row);
    }

    @Override
    public Map<Long, UserQuotaSummary> listAllQuotas() {
        Map<Long, UserQuotaSummary> map = new HashMap<>();
        for (UserQuotaRow row : userQuotaMapper.selectAll()) {
            map.put(row.getUserId(), toSummary(row));
        }
        return map;
    }

    @Override
    public UserQuotaSummary upsertUserQuota(
            long userId,
            String userCode,
            String quotaPeriod,
            BigDecimal quotaLimit,
            boolean resetWindow
    ) {
        if (!"5h".equals(quotaPeriod) && !"1w".equals(quotaPeriod) && !"1m".equals(quotaPeriod)) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "quotaPeriod 仅支持 5h、1w 或 1m");
        }
        if (quotaLimit != null) {
            if (quotaLimit.compareTo(new BigDecimal("0.000001")) < 0
                    || quotaLimit.compareTo(new BigDecimal("1000000000")) > 0) {
                throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM,
                        "quotaLimit 须在 0.000001~1000000000 USD 之间或为空（不限）");
            }
            if (quotaLimit.compareTo(BigDecimal.ZERO) != 0
                    && Math.max(0, quotaLimit.stripTrailingZeros().scale()) > 6) {
                throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "quotaLimit 最多保留 6 位小数");
            }
        }
        UserQuotaRow existing = userQuotaMapper.selectByUserId(userId);
        LocalDateTime now = TimeFormats.now();
        UserQuotaRow row = existing == null ? new UserQuotaRow() : existing;
        row.setUserId(userId);
        row.setUserCode(userCode == null || userCode.isBlank() ? "usr_" + userId : userCode);
        row.setQuotaPeriod(quotaPeriod);
        row.setQuotaLimit(quotaLimit == null ? null : quotaLimit.setScale(6, RoundingMode.HALF_UP));
        if (existing == null || resetWindow || row.getQuotaWindowStartTime() == null) {
            row.setQuotaWindowStartTime(now);
            row.setQuotaUsed(PricingCalculator.ZERO_USD);
            row.setQuotaReserved(PricingCalculator.ZERO_USD);
            row.setOverageUsd(PricingCalculator.ZERO_USD);
            row.setPausedForOverage(0);
        } else if (row.getQuotaLimit() == null || (row.getQuotaUsed() != null && row.getQuotaUsed().compareTo(row.getQuotaLimit()) <= 0)) {
            row.setOverageUsd(PricingCalculator.ZERO_USD);
            row.setPausedForOverage(0);
        }
        userQuotaMapper.upsert(row);
        if (resetWindow || existing == null) {
            evalBudget("reset", userId, row, null, null, 0L, 0L);
        } else {
            evalBudget("check", userId, row, null, null, 0L, 0L);
        }
        return toSummary(userQuotaMapper.selectByUserId(userId));
    }

    private BudgetLuaResult evalBudget(
            String mode,
            long userId,
            UserQuotaRow row,
            String reservationId,
            String settlementKey,
            long amountMicro,
            long expectedWinMs
    ) {
        long limitMicro = (row == null || row.getQuotaLimit() == null) ? -1L : PricingCalculator.usdToMicro(row.getQuotaLimit());
        long periodMs = periodToMs(row == null ? null : row.getQuotaPeriod());
        long initStartMs = (row == null || row.getQuotaWindowStartTime() == null)
                ? System.currentTimeMillis()
                : TimeFormats.toEpochMs(row.getQuotaWindowStartTime());
        long initUsedMicro = (row == null || row.getQuotaUsed() == null) ? 0L : PricingCalculator.usdToMicro(row.getQuotaUsed());

        String rKey = (reservationId == null || reservationId.isBlank()) ? "" : resKey(reservationId);
        String sKey = (settlementKey == null || settlementKey.isBlank()) ? "" : settleKey(settlementKey);
        List<Object> keys = List.of(budgetKey(userId), rKey, sKey);

        RScript scriptApi = redissonClient.getScript(StringCodec.INSTANCE);
        String sha = this.luaSha;
        if (sha == null || sha.isBlank()) {
            sha = scriptApi.scriptLoad(luaBody);
            this.luaSha = sha;
        }
        List<Object> raw;
        Object[] args = new Object[]{
                mode,
                String.valueOf(limitMicro),
                String.valueOf(periodMs),
                String.valueOf(initStartMs),
                String.valueOf(initUsedMicro),
                String.valueOf(amountMicro),
                String.valueOf(expectedWinMs),
                String.valueOf(KEY_TTL_SECONDS)
        };
        try {
            raw = scriptApi.evalSha(RScript.Mode.READ_WRITE, sha, RScript.ReturnType.MULTI, keys, args);
        } catch (RuntimeException ex) {
            if (!isNoscript(ex)) {
                throw ex;
            }
            raw = scriptApi.eval(RScript.Mode.READ_WRITE, luaBody, RScript.ReturnType.MULTI, keys, args);
            try {
                this.luaSha = scriptApi.scriptLoad(luaBody);
            } catch (Exception ignored) {
                this.luaSha = null;
            }
        }
        return new BudgetLuaResult(
                toLong(raw, 0, 0L) == 1L,
                toLong(raw, 1, -1L),
                toLong(raw, 2, 0L),
                toLong(raw, 3, 0L),
                toLong(raw, 4, -1L),
                toLong(raw, 5, 0L),
                toLong(raw, 6, -1L),
                toLong(raw, 7, 0L),
                toLong(raw, 8, 0L) == 1L,
                (int) toLong(raw, 9, 1L)
        );
    }

    private void enqueueQuotaSync(long userId, BudgetLuaResult res) {
        recentActiveUsers.add(userId);
        QuotaSyncEvent evt = new QuotaSyncEvent(
                userId,
                TimeFormats.formatEpochMs(res.windowStartMs()),
                PricingCalculator.microToUsd(res.usedMicro()),
                PricingCalculator.microToUsd(res.reservedMicro()),
                PricingCalculator.microToUsd(res.overageMicro()),
                res.pausedForOverage() ? 1 : 0,
                System.currentTimeMillis()
        );
        userSendChains.compute(userId, (uid, prev) -> {
            CompletableFuture<Void> base = (prev == null || prev.isDone())
                    ? CompletableFuture.completedFuture(null)
                    : prev;
            return base.thenRunAsync(() -> sendOrRetry(evt), sendExecutor);
        });
    }

    private void sendOrRetry(QuotaSyncEvent evt) {
        Producer producer = this.quotaProducer;
        if (producer == null) {
            // 无 RocketMQ（如单测或简化环境）直接尽力幂等落库
            try {
                applySyncSnapshot(evt.userId(), TimeFormats.parse(evt.windowStartTime()),
                        evt.quotaUsed(), evt.quotaReserved(), evt.overageUsd(), evt.paused());
            } catch (Exception ex) {
                log.debug("Direct quota snapshot update failed for userId={}: {}", evt.userId(), ex.getMessage());
            }
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(evt);
            ShoebillProperties.Rocketmq mq = properties.rocketmq();
            Message msg = ClientServiceProvider.loadService().newMessageBuilder()
                    .setTopic(mq.quotaTopic())
                    .setTag(mq.quotaTag())
                    .setMessageGroup(String.valueOf(evt.userId()))
                    .setBody(json.getBytes(StandardCharsets.UTF_8))
                    .build();
            producer.send(msg);
        } catch (Exception ex) {
            log.warn("Failed sending quota sync message for userId={}, queuing retry", evt.userId(), ex);
            retryQueue.offer(evt);
        }
    }

    @Scheduled(fixedDelay = 30_000L)
    public void flushRetries() {
        int maxDrain = Math.min(200, retryQueue.size());
        for (int i = 0; i < maxDrain; i++) {
            QuotaSyncEvent evt = retryQueue.poll();
            if (evt == null) break;
            sendOrRetry(evt);
        }
        for (Long userId : Set.copyOf(recentActiveUsers)) {
            recentActiveUsers.remove(userId);
            try {
                UserQuotaRow row = userQuotaMapper.selectByUserId(userId);
                BudgetLuaResult snap = evalBudget("check", userId, row, null, null, 0L, 0L);
                if (snap.windowStartMs() > 0L) {
                    enqueueQuotaSync(userId, snap);
                }
            } catch (Exception ignored) {
            }
        }
    }

    ConsumeResult onQuotaMessage(MessageView view) {
        try {
            byte[] bytes = new byte[view.getBody().remaining()];
            view.getBody().duplicate().get(bytes);
            JsonNode root = objectMapper.readTree(new String(bytes, StandardCharsets.UTF_8));
            long userId = root.path("userId").asLong(-1L);
            String winStr = root.path("windowStartTime").asText("");
            if (userId <= 0L || winStr.isBlank()) {
                return ConsumeResult.SUCCESS;
            }
            LocalDateTime winStart = TimeFormats.parse(winStr);
            BigDecimal used = new BigDecimal(root.path("quotaUsed").asText("0"));
            BigDecimal reserved = new BigDecimal(root.path("quotaReserved").asText("0"));
            BigDecimal overage = new BigDecimal(root.path("overageUsd").asText("0"));
            int paused = root.path("paused").asInt(0);
            applySyncSnapshot(userId, winStart, used, reserved, overage, paused);
            return ConsumeResult.SUCCESS;
        } catch (Exception ex) {
            log.error("Failed processing user quota sync message {}", view.getMessageId(), ex);
            return ConsumeResult.FAILURE;
        }
    }

    private void applySyncSnapshot(
            long userId,
            LocalDateTime winStart,
            BigDecimal used,
            BigDecimal reserved,
            BigDecimal overage,
            int paused
    ) {
        userQuotaMapper.updateQuotaSnapshotMonotonic(userId, winStart, used, reserved, overage, paused);
    }

    private static UserQuotaSummary toSummary(UserQuotaRow r) {
        LocalDateTime nextReset = null;
        if (r.getQuotaWindowStartTime() != null && r.getQuotaPeriod() != null) {
            long pMs = periodToMs(r.getQuotaPeriod());
            if (pMs > 0L) {
                nextReset = TimeFormats.fromEpochMs(TimeFormats.toEpochMs(r.getQuotaWindowStartTime()) + pMs);
            }
        }
        return new UserQuotaSummary(
                r.getUserId(),
                r.getUserCode(),
                r.getQuotaPeriod(),
                r.getQuotaLimit(),
                r.getQuotaUsed() == null ? PricingCalculator.ZERO_USD : r.getQuotaUsed(),
                r.getQuotaReserved() == null ? PricingCalculator.ZERO_USD : r.getQuotaReserved(),
                r.getOverageUsd() == null ? PricingCalculator.ZERO_USD : r.getOverageUsd(),
                r.getPausedForOverage() != null && r.getPausedForOverage() == 1,
                TimeFormats.format(r.getQuotaWindowStartTime()),
                TimeFormats.format(nextReset)
        );
    }

    private static long periodToMs(String period) {
        if (period == null) return 0L;
        return switch (period) {
            case "5h" -> 5L * 3600L * 1000L;
            case "1w" -> 7L * 86400L * 1000L;
            case "1m" -> 30L * 86400L * 1000L;
            default -> 0L;
        };
    }

    private static String budgetKey(long userId) {
        return "shoebill:user_budget:" + userId;
    }

    private static String resKey(String reservationId) {
        return "shoebill:user_budget:res:" + reservationId;
    }

    private static String settleKey(String settlementKey) {
        return "shoebill:user_budget:settle:" + settlementKey;
    }

    private static long toLong(List<Object> list, int idx, long fallback) {
        if (list == null || idx >= list.size() || list.get(idx) == null) return fallback;
        return Long.parseLong(String.valueOf(list.get(idx)));
    }

    private static boolean isNoscript(Throwable ex) {
        Throwable cur = ex;
        int depth = 0;
        while (cur != null && depth < 12) {
            if (cur.getMessage() != null && cur.getMessage().contains("NOSCRIPT")) return true;
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    private static String loadLua(String path) {
        try (InputStream in = UserBudgetService.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("Missing Lua script: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed loading Lua script: " + path, ex);
        }
    }

    @Override
    public void stop() {
        running = false;
        if (quotaConsumer != null) {
            try { quotaConsumer.close(); } catch (Exception ignored) {}
        }
        if (quotaProducer != null) {
            try { quotaProducer.close(); } catch (Exception ignored) {}
        }
    }

    @Override
    public boolean isRunning() { return running; }

    @Override
    public int getPhase() { return Integer.MIN_VALUE + 550; }

    @Override
    public void destroy() {
        stop();
        sendExecutor.shutdownNow();
    }

    public record BudgetLuaResult(
            boolean ok,
            long limitMicro,
            long usedMicro,
            long reservedMicro,
            long availableMicro,
            long windowStartMs,
            long resetMs,
            long overageMicro,
            boolean pausedForOverage,
            int statusCode
    ) {}

    private record QuotaSyncEvent(
            long userId,
            String windowStartTime,
            BigDecimal quotaUsed,
            BigDecimal quotaReserved,
            BigDecimal overageUsd,
            int paused,
            long eventTimeMs
    ) {}
}
