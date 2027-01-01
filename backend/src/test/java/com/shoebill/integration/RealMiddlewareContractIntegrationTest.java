package com.shoebill.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientConfigurationBuilder;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.StaticSessionCredentialsProvider;
import org.apache.rocketmq.client.apis.consumer.ConsumeResult;
import org.apache.rocketmq.client.apis.consumer.ConsumeResultSuspend;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.FilterExpressionType;
import org.apache.rocketmq.client.apis.consumer.LitePushConsumer;
import org.apache.rocketmq.client.apis.consumer.PushConsumer;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.Redisson;
import org.redisson.api.RLock;
import org.redisson.api.RScript;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;

/**
 * L2 real-middleware contract tests against live Redis 7 and RocketMQ 5.5 Proxy.
 * Opt-in via -Dshoebill.it.enabled=true so plain `mvn test` stays 100% hermetic.
 */
@EnabledIfSystemProperty(named = "shoebill.it.enabled", matches = "true")
class RealMiddlewareContractIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long TEST_USER_A = 980_001L;
    private static final long TEST_USER_B = 980_002L;
    private static final long TEST_GROUP = 980_010L;
    private static final long TEST_MODEL = 980_020L;

    private static Properties localProps;
    private static RedissonClient redisson;
    private final List<String> createdRedisKeys = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void setUpAll() throws Exception {
        localProps = loadLocalConfig();
        Config config = new Config();
        SingleServerConfig single = config.useSingleServer()
                .setAddress(prop("shoebill.redis.address", "redis://127.0.0.1:6379"))
                .setDatabase(Integer.parseInt(prop("shoebill.redis.database", "0")))
                .setTimeout(500)
                .setConnectTimeout(500)
                .setRetryAttempts(0);
        String pwd = prop("shoebill.redis.password", "");
        if (!pwd.isBlank()) {
            single.setPassword(pwd);
        }
        redisson = Redisson.create(config);
    }

    @AfterAll
    static void tearDownAll() {
        if (redisson != null) {
            redisson.shutdown();
        }
    }

    @AfterEach
    void cleanupKeys() {
        if (redisson != null && !createdRedisKeys.isEmpty()) {
            redisson.getKeys().delete(createdRedisKeys.toArray(String[]::new));
            createdRedisKeys.clear();
        }
    }

    @Test
    void allSevenLuaScriptsExecuteAtomicallyOnRealRedis7() throws Exception {
        String runTag = "it" + System.nanoTime();
        String uConcA = track("shoebill:conc:u:" + TEST_USER_A + ":g:" + TEST_GROUP + ":m:" + TEST_MODEL);
        String uConcB = track("shoebill:conc:u:" + TEST_USER_B + ":g:" + TEST_GROUP + ":m:" + TEST_MODEL);
        String gConc = track("shoebill:conc:g:" + TEST_GROUP + ":m:" + TEST_MODEL);
        String waitersA = track("shoebill:waiters:u:" + TEST_USER_A);
        String waitersB = track("shoebill:waiters:u:" + TEST_USER_B);
        String pubWaiters = track("shoebill:pub_waiters:g:" + TEST_GROUP + ":m:" + TEST_MODEL);
        String reserve = track("shoebill:reserve:g:" + TEST_GROUP + ":m:" + TEST_MODEL);
        String rpmKey = track("shoebill:rpm:g:" + TEST_GROUP + ":m:" + TEST_MODEL);
        String tpmKey = track("shoebill:tpm:g:" + TEST_GROUP + ":m:" + TEST_MODEL);
        String downscaleKey = track("shoebill:downscale:m:" + TEST_MODEL);
        String quotaKey = track("shoebill:user_quota:" + TEST_USER_A);
        String req1 = runTag + "-r1";
        String req2 = runTag + "-r2";
        String req3 = runTag + "-r3";
        String req4 = runTag + "-r4";
        String ticket1 = track("shoebill:ticket:" + req1);
        String ticket2 = track("shoebill:ticket:" + req2);
        String ticket3 = track("shoebill:ticket:" + req3);
        String ticket4 = track("shoebill:ticket:" + req4);
        String settle1 = track("shoebill:settle_guard:" + req1);
        String settle4 = track("shoebill:settle_guard:" + req4);

        // 1. acquire_or_enqueue.lua: DIRECT_GRANTED + GCRA RPM reject preserves tat_us + single over TPM
        List<Object> r1 = evalMulti("acquire_or_enqueue.lua",
                List.of(uConcA, gConc, waitersA, pubWaiters, reserve, rpmKey, tpmKey, downscaleKey, ticket1),
                req1, String.valueOf(TEST_USER_A), String.valueOf(TEST_GROUP), String.valueOf(TEST_MODEL),
                "3000", "1", "20", "70", "60", "10000", "2", "60", "http://127.0.0.1:8080", "0");
        assertEquals("DIRECT_GRANTED", String.valueOf(r1.get(0)));
        String tatAfterR1 = String.valueOf(redisson.getBucket(rpmKey, StringCodec.INSTANCE).get());

        // Single request over TPM -> REJECT_SINGLE_OVER_TPM
        List<Object> overTpm = evalMulti("acquire_or_enqueue.lua",
                List.of(uConcB, gConc, waitersB, pubWaiters, reserve, rpmKey, tpmKey, downscaleKey, ticket2),
                req2, String.valueOf(TEST_USER_B), String.valueOf(TEST_GROUP), String.valueOf(TEST_MODEL),
                "10001", "2", "20", "70", "60", "10000", "2", "60", "http://127.0.0.1:8080", "0");
        assertEquals("REJECT_SINGLE_OVER_TPM", String.valueOf(overTpm.get(0)));

        // Immediate second request by user A hits user_concurrency_limit=1 -> ENQUEUED without pub_waiters!
        List<Object> r2 = evalMulti("acquire_or_enqueue.lua",
                List.of(uConcA, gConc, waitersA, pubWaiters, reserve, rpmKey, tpmKey, downscaleKey, ticket2),
                req2, String.valueOf(TEST_USER_A), String.valueOf(TEST_GROUP), String.valueOf(TEST_MODEL),
                "1000", "1", "20", "70", "60", "10000", "2", "60", "http://127.0.0.1:8080", "0");
        assertEquals("ENQUEUED", String.valueOf(r2.get(0)));
        assertEquals("user_concurrency_limit", String.valueOf(r2.get(1)));
        assertEquals(0, redisson.getScoredSortedSet(pubWaiters, StringCodec.INSTANCE).size());
        assertEquals(tatAfterR1, String.valueOf(redisson.getBucket(rpmKey, StringCodec.INSTANCE).get()),
                "Rejected/enqueued request must not advance GCRA tat_us");

        // 2. renew_leases.lua: ZADD XX updates existing req1 and does NOT resurrect ghost member
        long renewed = evalInteger("renew_leases.lua",
                List.of(uConcA, gConc),
                "90000", "1", req1, "2", req1, "1", "ghost-req", "2", "ghost-req");
        assertEquals(2L, renewed);
        assertFalse(redisson.getScoredSortedSet(uConcA, StringCodec.INSTANCE).contains("ghost-req"));

        // 3. grant_queued.lua: user A personal conc still full -> SUSPEND_USER_CONC (must NOT touch reserve lock)
        List<Object> suspendPersonal = evalMulti("grant_queued.lua",
                List.of(ticket2, uConcA, gConc, waitersA, pubWaiters, reserve, rpmKey, tpmKey, downscaleKey),
                req2, "1", "20", "70", "0", "10000", "0", "15000");
        assertEquals("SUSPEND_USER_CONC", String.valueOf(suspendPersonal.get(0)));
        assertFalse(redisson.getMap(reserve, StringCodec.INSTANCE).isExists());

        // 4. release_and_settle.lua: releases req1, refunds TPM, and second call is idempotent (0)
        List<Object> rel1 = evalMulti("release_and_settle.lua",
                List.of(uConcA, gConc, tpmKey, settle1, ticket1),
                req1, "10000", "3000", "1200");
        assertEquals(1L, ((Number) rel1.get(0)).longValue());
        List<Object> rel1Dup = evalMulti("release_and_settle.lua",
                List.of(uConcA, gConc, tpmKey, settle1, ticket1),
                req1, "10000", "3000", "0");
        assertEquals(0L, ((Number) rel1Dup.get(0)).longValue());

        // 5. grant_queued.lua: now user A conc is free -> GRANTED with 15s handoff lease
        List<Object> granted = evalMulti("grant_queued.lua",
                List.of(ticket2, uConcA, gConc, waitersA, pubWaiters, reserve, rpmKey, tpmKey, downscaleKey),
                req2, "1", "20", "70", "0", "10000", "10000", "15000");
        assertEquals("GRANTED", String.valueOf(granted.get(0)));
        assertEquals("http://127.0.0.1:8080", String.valueOf(granted.get(1)));

        // Duplicate grant_queued delivery -> DROP_ACK
        List<Object> dropDup = evalMulti("grant_queued.lua",
                List.of(ticket2, uConcA, gConc, waitersA, pubWaiters, reserve, rpmKey, tpmKey, downscaleKey),
                req2, "1", "20", "70", "0", "10000", "10000", "15000");
        assertEquals("DROP_ACK", String.valueOf(dropDup.get(0)));

        // 6. cancel_ticket.lua: ALREADY_GRANTED for req2; CANCELLED_IN_QUEUE for waiting req3
        List<Object> cancelGranted = evalMulti("cancel_ticket.lua",
                List.of(ticket2, waitersA, pubWaiters, reserve),
                req2, "CANCELLED");
        assertEquals("ALREADY_GRANTED", String.valueOf(cancelGranted.get(0)));

        List<Object> enq3 = evalMulti("acquire_or_enqueue.lua",
                List.of(uConcA, gConc, waitersA, pubWaiters, reserve, rpmKey, tpmKey, downscaleKey, ticket3),
                req3, String.valueOf(TEST_USER_A), String.valueOf(TEST_GROUP), String.valueOf(TEST_MODEL),
                "500", "1", "20", "70", "0", "10000", "2", "60", "http://127.0.0.1:8080", "0");
        assertEquals("ENQUEUED", String.valueOf(enq3.get(0)));
        List<Object> cancelWait = evalMulti("cancel_ticket.lua",
                List.of(ticket3, waitersA, pubWaiters, reserve),
                req3, "CANCELLED");
        assertEquals("CANCELLED_IN_QUEUE", String.valueOf(cancelWait.get(0)));

        // Clean req2 lease before over-consumption test
        evalMulti("release_and_settle.lua",
                List.of(uConcA, gConc, tpmKey, track("shoebill:settle_guard:" + req2), ticket2),
                req2, "10000", "1000", "1000");

        // Over-consumption allows negative TPM balance (bucket has ~7800 left, est=7000 -> DIRECT_GRANTED, actual=12500 -> negative)
        List<Object> r4 = evalMulti("acquire_or_enqueue.lua",
                List.of(uConcA, gConc, waitersA, pubWaiters, reserve, rpmKey, tpmKey, downscaleKey, ticket4),
                req4, String.valueOf(TEST_USER_A), String.valueOf(TEST_GROUP), String.valueOf(TEST_MODEL),
                "7000", "2", "20", "70", "0", "10000", "2", "60", "http://127.0.0.1:8080", "0");
        assertEquals("DIRECT_GRANTED", String.valueOf(r4.get(0)));
        List<Object> relOver = evalMulti("release_and_settle.lua",
                List.of(uConcA, gConc, tpmKey, settle4, ticket4),
                req4, "10000", "7000", "12500");
        assertTrue(new BigDecimal(String.valueOf(relOver.get(1))).compareTo(BigDecimal.ZERO) < 0);

        // 7. record_upstream_429.lua: 0.80 downscale, immediate call within 2000ms cooldown unchanged
        List<Object> d1 = evalMulti("record_upstream_429.lua", List.of(downscaleKey),
                "2000", "0.80", "0.50", "60000", "0.10", "0");
        assertEquals("0.800000", String.valueOf(d1.get(0)));
        assertEquals(1L, ((Number) d1.get(1)).longValue());
        List<Object> dCooldown = evalMulti("record_upstream_429.lua", List.of(downscaleKey),
                "2000", "0.80", "0.50", "60000", "0.10", "0");
        assertEquals("0.800000", String.valueOf(dCooldown.get(0)));
        assertEquals(0L, ((Number) dCooldown.get(1)).longValue());

        // 8. quota_check_and_inc.lua: micro-USD accounting, PERSIST TTL=-1, overspend reject, rollover
        long nowMs = System.currentTimeMillis();
        long periodMs = 18_000_000L;
        List<Object> qChk = evalMulti("quota_check_and_inc.lua", List.of(quotaKey),
                "check", "1000000", String.valueOf(periodMs), String.valueOf(nowMs), "999999", "0");
        assertEquals(1L, ((Number) qChk.get(0)).longValue(), "Remaining 1 micro-USD must still be allowed");
        assertEquals(-1L, redisson.getKeys().remainTimeToLive(quotaKey), "Quota hash must be PERSIST (TTL=-1)");

        evalMulti("quota_check_and_inc.lua", List.of(quotaKey),
                "deduct", "1000000", String.valueOf(periodMs), String.valueOf(nowMs), "0", "2500");
        List<Object> qBlocked = evalMulti("quota_check_and_inc.lua", List.of(quotaKey),
                "check", "1000000", String.valueOf(periodMs), String.valueOf(nowMs), "0", "0");
        assertEquals(0L, ((Number) qBlocked.get(0)).longValue(), "Overspent user must be blocked");

        // Window rollover when init_start is > 2 periods in the past
        List<Object> qResetPast = evalMulti("quota_check_and_inc.lua", List.of(quotaKey),
                "reset", "1000000", String.valueOf(periodMs), String.valueOf(nowMs - periodMs * 2 - 5000L), "1000000", "0");
        assertEquals(1L, ((Number) qResetPast.get(0)).longValue());
        List<Object> qRolled = evalMulti("quota_check_and_inc.lua", List.of(quotaKey),
                "check", "1000000", String.valueOf(periodMs), String.valueOf(nowMs), "0", "0");
        assertEquals(1L, ((Number) qRolled.get(0)).longValue());
        assertEquals(0L, ((Number) qRolled.get(2)).longValue(), "Rolled window must reset used to 0");
    }

    @Test
    void realRedissonRLockEnforcesMutualExclusionAcross10ConcurrentThreads() throws Exception {
        String lockKey = track("shoebill:lock:admin:model:" + TEST_MODEL);
        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger activeHolders = new AtomicInteger(0);
        AtomicInteger maxHolders = new AtomicInteger(0);
        AtomicInteger acquired = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            pool.execute(() -> {
                ready.countDown();
                try {
                    start.await(5, TimeUnit.SECONDS);
                    RLock lock = redisson.getLock(lockKey);
                    if (lock.tryLock(500L, 3000L, TimeUnit.MILLISECONDS)) {
                        try {
                            acquired.incrementAndGet();
                            int cur = activeHolders.incrementAndGet();
                            maxHolders.accumulateAndGet(cur, Math::max);
                            Thread.sleep(25L);
                            activeHolders.decrementAndGet();
                        } finally {
                            if (lock.isHeldByCurrentThread()) {
                                lock.unlock();
                            }
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    done.countDown();
                }
            });
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();

        assertTrue(acquired.get() >= 1, "At least one thread must acquire RLock");
        assertEquals(1, maxHolders.get(), "RLock must strictly enforce mutual exclusion (maxHolders == 1)");
    }

    @Test
    void realRocketMqLiteTopicSuspendIsolationFifoAndRTopicBroadcast() throws Exception {
        String endpoints = prop("shoebill.rocketmq.endpoints", "127.0.0.1:8081");
        String verifyTopic = prop("shoebill.rocketmq.verify-topic", "topic_ratelimit_verify");
        String verifyCg = prop("shoebill.rocketmq.verify-consumer-group", "cg_verify_ratelimit_verify_enqueue");
        String quotaTopic = prop("shoebill.rocketmq.quota-topic", "topic_user_quota");
        String quotaCg = prop("shoebill.rocketmq.quota-consumer-group", "cg_consumption_user_quota_sync");

        ClientServiceProvider provider = ClientServiceProvider.loadService();
        ClientConfigurationBuilder cfgBuilder = ClientConfiguration.newBuilder()
                .setEndpoints(endpoints)
                .enableSsl(Boolean.parseBoolean(prop("shoebill.rocketmq.enable-ssl", "false")));
        String ak = prop("shoebill.rocketmq.access-key", "");
        String sk = prop("shoebill.rocketmq.secret-key", "");
        if (!ak.isBlank()) {
            cfgBuilder.setCredentialProvider(new StaticSessionCredentialsProvider(ak, sk));
        }
        ClientConfiguration mqCfg = cfgBuilder.build();

        String suffix = String.valueOf(System.nanoTime());
        String ltSuspend = "verify_it_susp_" + suffix;
        String ltUser1 = "verify_it_u1_" + suffix;
        String ltUser2 = "verify_it_u2_" + suffix;

        List<Integer> suspendAttempts = Collections.synchronizedList(new ArrayList<>());
        AtomicLong lastSuspendAt = new AtomicLong(0L);
        List<Long> suspendDeltas = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger suspendRounds = new AtomicInteger(0);
        AtomicInteger maxAttempt = new AtomicInteger(0);
        CountDownLatch suspendDone = new CountDownLatch(1);
        AtomicBoolean releaseU1 = new AtomicBoolean(false);
        List<String> u1Order = Collections.synchronizedList(new ArrayList<>());
        List<String> u2Order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch u1Done = new CountDownLatch(2);
        CountDownLatch u2Done = new CountDownLatch(2);

        try (Producer producer = provider.newProducerBuilder()
                .setClientConfiguration(mqCfg)
                .setTopics(verifyTopic, quotaTopic)
                .build();
             LitePushConsumer liteConsumer = provider.newLitePushConsumerBuilder()
                     .setClientConfiguration(mqCfg)
                     .setConsumerGroup(verifyCg)
                     .bindTopic(verifyTopic)
                     .setConsumptionThreadCount(16)
                     .setEnableFifoConsumeAccelerator(false)
                     .setMessageListener(view -> {
                         String lt = view.getLiteTopic().orElse("");
                         byte[] b = new byte[view.getBody().remaining()];
                         view.getBody().duplicate().get(b);
                         String body = new String(b, StandardCharsets.UTF_8);

                         if (ltSuspend.equals(lt)) {
                             long now = System.currentTimeMillis();
                             long prev = lastSuspendAt.getAndSet(now);
                             if (prev > 0L) {
                                 suspendDeltas.add(now - prev);
                             }
                             int attempt = view.getDeliveryAttempt();
                             suspendAttempts.add(attempt);
                             maxAttempt.accumulateAndGet(attempt, Math::max);
                             if (suspendRounds.incrementAndGet() >= 6) {
                                 suspendDone.countDown();
                                 return ConsumeResult.SUCCESS;
                             }
                             return ConsumeResultSuspend.of(Duration.ofMillis(200));
                         }
                         if (ltUser1.equals(lt)) {
                             if (!releaseU1.get()) {
                                 return ConsumeResultSuspend.of(Duration.ofMillis(200));
                             }
                             u1Order.add(body);
                             u1Done.countDown();
                             return ConsumeResult.SUCCESS;
                         }
                         if (ltUser2.equals(lt)) {
                             u2Order.add(body);
                             u2Done.countDown();
                             return ConsumeResult.SUCCESS;
                         }
                         return ConsumeResult.SUCCESS;
                     })
                     .build()) {

            liteConsumer.subscribeLite(ltSuspend);
            liteConsumer.subscribeLite(ltUser1);
            liteConsumer.subscribeLite(ltUser2);

            // 1. ConsumeResultSuspend precision & deliveryAttempt stability
            producer.send(provider.newMessageBuilder().setTopic(verifyTopic).setLiteTopic(ltSuspend)
                    .setTag("tag_enqueue").setBody("SUSP".getBytes(StandardCharsets.UTF_8)).build());
            assertTrue(suspendDone.await(20, TimeUnit.SECONDS), "ConsumeResultSuspend rounds did not complete");
            System.out.println("[L2-RMQ] suspendRounds=6 attempts=" + suspendAttempts + " deltasMs=" + suspendDeltas);
            assertTrue(maxAttempt.get() < 6,
                    "ConsumeResultSuspend must not escalate deliveryAttempt per suspend round; attempts=" + suspendAttempts);

            // 2. Multi-channel isolation + per-channel FIFO
            producer.send(provider.newMessageBuilder().setTopic(verifyTopic).setLiteTopic(ltUser1)
                    .setTag("tag_enqueue").setBody("M1a".getBytes(StandardCharsets.UTF_8)).build());
            producer.send(provider.newMessageBuilder().setTopic(verifyTopic).setLiteTopic(ltUser1)
                    .setTag("tag_enqueue").setBody("M1b".getBytes(StandardCharsets.UTF_8)).build());
            producer.send(provider.newMessageBuilder().setTopic(verifyTopic).setLiteTopic(ltUser2)
                    .setTag("tag_enqueue").setBody("M2a".getBytes(StandardCharsets.UTF_8)).build());
            producer.send(provider.newMessageBuilder().setTopic(verifyTopic).setLiteTopic(ltUser2)
                    .setTag("tag_enqueue").setBody("M2b".getBytes(StandardCharsets.UTF_8)).build());

            assertTrue(u2Done.await(5, TimeUnit.SECONDS), "User 2 must not be blocked while User 1 is suspended");
            assertEquals(List.of("M2a", "M2b"), u2Order);
            releaseU1.set(true);
            assertTrue(u1Done.await(5, TimeUnit.SECONDS), "User 1 must drain FIFO after release");
            assertEquals(List.of("M1a", "M1b"), u1Order);

            liteConsumer.unsubscribeLite(ltSuspend);
            liteConsumer.unsubscribeLite(ltUser1);
            liteConsumer.unsubscribeLite(ltUser2);

            // 3. FIFO topic_user_quota strict per-userId ordering
            long uidBase = 995_000L + (Math.abs(System.nanoTime()) % 1000L) * 10L;
            List<Long> testUids = List.of(uidBase + 1, uidBase + 2, uidBase + 3);
            Map<Long, List<Integer>> seqMap = new ConcurrentHashMap<>();
            CountDownLatch fifoLatch = new CountDownLatch(testUids.size() * 15);

            try (PushConsumer fifoConsumer = provider.newPushConsumerBuilder()
                    .setClientConfiguration(mqCfg)
                    .setConsumerGroup(quotaCg)
                    .setSubscriptionExpressions(Map.of(quotaTopic, new FilterExpression("tag_sync", FilterExpressionType.TAG)))
                    .setConsumptionThreadCount(16)
                    .setEnableFifoConsumeAccelerator(false)
                    .setMessageListener(view -> {
                        try {
                            byte[] b = new byte[view.getBody().remaining()];
                            view.getBody().duplicate().get(b);
                            JsonNode n = MAPPER.readTree(new String(b, StandardCharsets.UTF_8));
                            long uid = n.path("userId").asLong(-1L);
                            if (testUids.contains(uid)) {
                                seqMap.computeIfAbsent(uid, k -> Collections.synchronizedList(new ArrayList<>()))
                                        .add(n.path("seq").asInt(-1));
                                fifoLatch.countDown();
                            }
                        } catch (Exception ignored) {
                        }
                        return ConsumeResult.SUCCESS;
                    })
                    .build()) {
                ExecutorService pubPool = Executors.newFixedThreadPool(3);
                for (long uid : testUids) {
                    pubPool.execute(() -> {
                        for (int s = 1; s <= 15; s++) {
                            try {
                                String body = MAPPER.writeValueAsString(Map.of("userId", uid, "seq", s));
                                producer.send(provider.newMessageBuilder()
                                        .setTopic(quotaTopic)
                                        .setTag("tag_sync")
                                        .setMessageGroup(String.valueOf(uid))
                                        .setBody(body.getBytes(StandardCharsets.UTF_8))
                                        .build());
                            } catch (Exception ex) {
                                throw new RuntimeException(ex);
                            }
                        }
                    });
                }
                assertTrue(fifoLatch.await(20, TimeUnit.SECONDS), "FIFO topic_user_quota messages timed out");
                pubPool.shutdownNow();
                for (long uid : testUids) {
                    List<Integer> seqs = seqMap.get(uid);
                    assertEquals(15, seqs == null ? 0 : seqs.size());
                    for (int i = 0; i < 15; i++) {
                        assertEquals(i + 1, seqs.get(i), "Out-of-order FIFO sequence for userId=" + uid);
                    }
                }
            }
        }

        // 4. Redisson RTopic multi-subscriber broadcast (simulating 2 gateway instances)
        String marker = "it-reload-" + suffix;
        CountDownLatch fanout = new CountDownLatch(2);
        RTopic topic = redisson.getTopic(prop("shoebill.pubsub.config-reload-channel", "shoebill:pubsub:config_reload"),
                StringCodec.INSTANCE);
        int l1 = topic.addListener(String.class, (ch, msg) -> {
            if (msg.contains(marker)) {
                fanout.countDown();
            }
        });
        int l2 = topic.addListener(String.class, (ch, msg) -> {
            if (msg.contains(marker)) {
                fanout.countDown();
            }
        });
        try {
            topic.publish("{\"marker\":\"" + marker + "\"}");
            assertTrue(fanout.await(3, TimeUnit.SECONDS), "RTopic must fan out to all subscribers");
        } finally {
            topic.removeListener(l1);
            topic.removeListener(l2);
        }
    }

    private String track(String key) {
        createdRedisKeys.add(key);
        return key;
    }

    private List<Object> evalMulti(String scriptName, List<Object> keys, Object... args) {
        RScript scriptApi = redisson.getScript(StringCodec.INSTANCE);
        String body = loadLua(scriptName);
        String sha = scriptApi.scriptLoad(body);
        return scriptApi.evalSha(RScript.Mode.READ_WRITE, sha, RScript.ReturnType.MULTI, keys, args);
    }

    private long evalInteger(String scriptName, List<Object> keys, Object... args) {
        RScript scriptApi = redisson.getScript(StringCodec.INSTANCE);
        String body = loadLua(scriptName);
        String sha = scriptApi.scriptLoad(body);
        Number res = scriptApi.evalSha(RScript.Mode.READ_WRITE, sha, RScript.ReturnType.INTEGER, keys, args);
        return res == null ? 0L : res.longValue();
    }

    private static String loadLua(String name) {
        try (InputStream in = RealMiddlewareContractIntegrationTest.class.getClassLoader()
                .getResourceAsStream("lua/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Missing lua/" + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Properties loadLocalConfig() throws IOException {
        Properties props = new Properties();
        try (InputStream base = RealMiddlewareContractIntegrationTest.class.getClassLoader()
                .getResourceAsStream("application.properties")) {
            if (base != null) {
                props.load(base);
            }
        }
        try (InputStream local = RealMiddlewareContractIntegrationTest.class.getClassLoader()
                .getResourceAsStream("application-local.properties")) {
            if (local != null) {
                props.load(local);
            }
        }
        return props;
    }

    private static String prop(String key, String fallback) {
        String sys = System.getProperty(key);
        if (sys != null) {
            return sys;
        }
        return localProps.getProperty(key, fallback);
    }
}
