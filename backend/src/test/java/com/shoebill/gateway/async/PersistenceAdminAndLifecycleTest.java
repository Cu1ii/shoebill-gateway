package com.shoebill.gateway.async;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.TestFixtures;
import com.shoebill.gateway.admin.AdminDtos.CreateKeyReq;
import com.shoebill.gateway.admin.AdminDtos.CreateKeyResp;
import com.shoebill.gateway.admin.AdminDtos.ProviderKeyCreateReq;
import com.shoebill.gateway.admin.AdminDtos.ProviderKeyDto;
import com.shoebill.gateway.admin.AdminDtos.UpsertGroupModelItemReq;
import com.shoebill.gateway.admin.AdminDtos.UserCreateReq;
import com.shoebill.gateway.admin.AdminDtos.UserUpdateReq;
import com.shoebill.gateway.admin.AdminRequestValidator;
import com.shoebill.gateway.admin.AdminService;
import com.shoebill.gateway.admin.CapacitySyncTask;
import com.shoebill.gateway.admin.GroupAdminService;
import com.shoebill.gateway.config.GatewayErrorCodes;
import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.lifecycle.GatewayGracefulShutdownLifecycle;
import com.shoebill.gateway.mapper.ApiKeyMapper;
import com.shoebill.gateway.mapper.GatewaySettingMapper;
import com.shoebill.gateway.mapper.GroupModelMapper;
import com.shoebill.gateway.mapper.ModelMapper;
import com.shoebill.gateway.mapper.ProviderKeyMapper;
import com.shoebill.gateway.mapper.ProviderMapper;
import com.shoebill.gateway.mapper.UsageRecordMapper;
import com.shoebill.gateway.mapper.UserGroupMapper;
import com.shoebill.gateway.mapper.UserMapper;
import com.shoebill.gateway.mapper.entity.ApiKeyRow;
import com.shoebill.gateway.mapper.entity.GatewaySettingRow;
import com.shoebill.gateway.mapper.entity.GroupModelRow;
import com.shoebill.gateway.mapper.entity.ModelRow;
import com.shoebill.gateway.mapper.entity.ProviderKeyRow;
import com.shoebill.gateway.mapper.entity.ProviderRow;
import com.shoebill.gateway.mapper.entity.UsageRecordRow;
import com.shoebill.gateway.mapper.entity.UserGroupRow;
import com.shoebill.gateway.mapper.entity.UserRow;
import com.shoebill.gateway.proxy.PendingRequest;
import com.shoebill.gateway.proxy.PendingRequestRegistry;
import com.shoebill.gateway.quota.QuotaSyncConsumer;
import com.shoebill.gateway.quota.QuotaSyncProducer;
import com.shoebill.gateway.records.UsageRecordWriter;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.gateway.snapshot.DataInitializer;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot;
import com.shoebill.gateway.web.BizException;
import com.shoebill.ratelimiter.LeaseHandle;
import com.shoebill.ratelimiter.QuotaCommand;
import com.shoebill.ratelimiter.QuotaResult;
import com.shoebill.ratelimiter.RateLimiterFacade;
import com.shoebill.ratelimiter.ServiceQpsGuard;
import com.shoebill.reporter.ReporterModuleFactory;
import com.shoebill.reporter.ShoebillReporter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.consumer.ConsumeResult;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.redisson.api.RLock;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisConnectionException;
import org.redisson.client.codec.StringCodec;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * L1 tests for Core Chains L5 (UsageRecordWriter, QuotaSyncProducer/Consumer),
 * L7 (GroupAdminService RLock, AdminService protections/masking/quota sync, ConfigSnapshotStore hot reload),
 * and L8 (CapacitySyncTask Prometheus gauges, GatewayGracefulShutdownLifecycle ordering).
 */
class PersistenceAdminAndLifecycleTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void usageRecordWriterBatchesFallsBackToSingleInsertsCountsDropsAndDrainsOnStop() throws Exception {
        UsageRecordMapper mapper = mock(UsageRecordMapper.class);
        List<String> persistedIds = Collections.synchronizedList(new ArrayList<>());

        // Batch fails if it contains "bad-row", forcing fallback to single insert where only "bad-row" throws
        doAnswer(inv -> {
            List<UsageRecordRow> batch = inv.getArgument(0);
            for (UsageRecordRow r : batch) {
                if ("bad-row".equals(r.getRequestId())) {
                    throw new RuntimeException("simulated batch constraint failure");
                }
            }
            for (UsageRecordRow r : batch) {
                persistedIds.add(r.getRequestId());
            }
            return batch.size();
        }).when(mapper).insertBatch(anyList());

        doAnswer(inv -> {
            UsageRecordRow row = inv.getArgument(0);
            if ("bad-row".equals(row.getRequestId())) {
                throw new RuntimeException("bad row single failure");
            }
            persistedIds.add(row.getRequestId());
            return 1;
        }).when(mapper).insert(any(UsageRecordRow.class));

        ShoebillProperties base = TestFixtures.defaultProperties();
        ShoebillProperties smallQueueProps = new ShoebillProperties(
                base.instance(), base.security(), base.redis(), base.pubsub(), base.ratelimiter(),
                base.upstream(), base.scheduler(),
                new ShoebillProperties.RecordWriter(200, 10, 5L),
                base.rocketmq(), base.grafana()
        );

        UsageRecordWriter writer = new UsageRecordWriter(mapper, smallQueueProps);
        writer.start();

        for (int i = 0; i < 25; i++) {
            UsageRecordRow row = new UsageRecordRow();
            row.setRequestId(i == 13 ? "bad-row" : "req-" + i);
            assertTrue(writer.enqueue(row));
        }

        // Graceful stop must drain all queued items before callback runs
        CountDownLatch stopped = new CountDownLatch(1);
        writer.stop(stopped::countDown);
        assertTrue(stopped.await(5, TimeUnit.SECONDS));

        assertEquals(24, persistedIds.size(), "All 24 valid rows must be persisted despite 1 bad row in batch");
        assertEquals(1L, writer.getDroppedCount(), "Exactly 1 failing row should be counted as dropped");
        assertFalse(writer.enqueue(new UsageRecordRow()), "Enqueue after stop must return false");
    }

    @Test
    void quotaSyncConsumerEnforcesMonotonicWindowAndUsedGuardAndHandlesPoisonAndDbErrors() throws Exception {
        UserMapper userMapper = mock(UserMapper.class);
        QuotaSyncConsumer consumer = new QuotaSyncConsumer(TestFixtures.defaultProperties(), userMapper, objectMapper);
        Method onMessage = QuotaSyncConsumer.class.getDeclaredMethod("onMessage", MessageView.class);
        onMessage.setAccessible(true);

        UserRow current = new UserRow();
        current.setId(101L);
        current.setQuotaWindowStartTime(LocalDateTime.of(2026, 12, 30, 10, 0, 0));
        current.setQuotaUsed(new BigDecimal("0.500000"));
        when(userMapper.selectQuotaById(101L)).thenReturn(current);

        // 1. Stale same-window smaller quotaUsed -> ignored, returns SUCCESS
        assertEquals(ConsumeResult.SUCCESS, onMessage.invoke(consumer, mockMessage(
                "{\"userId\":101,\"windowStartTime\":\"2026-12-30 10:00:00\",\"quotaUsed\":\"0.400000\"}")));
        verify(userMapper, never()).updateQuotaSnapshot(anyLong(), any(), any());

        // 2. Older window -> ignored, returns SUCCESS
        assertEquals(ConsumeResult.SUCCESS, onMessage.invoke(consumer, mockMessage(
                "{\"userId\":101,\"windowStartTime\":\"2026-12-30 05:00:00\",\"quotaUsed\":\"9.999999\"}")));
        verify(userMapper, never()).updateQuotaSnapshot(anyLong(), any(), any());

        // 3. Same window larger quotaUsed -> updates MySQL
        assertEquals(ConsumeResult.SUCCESS, onMessage.invoke(consumer, mockMessage(
                "{\"userId\":101,\"windowStartTime\":\"2026-12-30 10:00:00\",\"quotaUsed\":\"0.625000\"}")));
        verify(userMapper, times(1)).updateQuotaSnapshot(
                eq(101L),
                eq(LocalDateTime.of(2026, 12, 30, 10, 0, 0)),
                eq(new BigDecimal("0.625000"))
        );

        // 4. Newer window even with smaller quotaUsed (window rolled over) -> updates MySQL
        assertEquals(ConsumeResult.SUCCESS, onMessage.invoke(consumer, mockMessage(
                "{\"userId\":101,\"windowStartTime\":\"2026-12-30 15:00:00\",\"quotaUsed\":\"0.010000\"}")));
        verify(userMapper, times(1)).updateQuotaSnapshot(
                eq(101L),
                eq(LocalDateTime.of(2026, 12, 30, 15, 0, 0)),
                eq(new BigDecimal("0.010000"))
        );

        // 5. Poison malformed JSON -> dropped with SUCCESS (must not stall FIFO partition)
        assertEquals(ConsumeResult.SUCCESS, onMessage.invoke(consumer, mockMessage("{broken-json")));
        assertEquals(ConsumeResult.SUCCESS, onMessage.invoke(consumer, mockMessage(
                "{\"userId\":-1,\"windowStartTime\":\"\",\"quotaUsed\":\"-5\"}")));

        // 6. Temporary DB failure -> returns FAILURE so RocketMQ retries
        when(userMapper.selectQuotaById(202L)).thenThrow(new RuntimeException("MySQL momentarily unavailable"));
        assertEquals(ConsumeResult.FAILURE, onMessage.invoke(consumer, mockMessage(
                "{\"userId\":202,\"windowStartTime\":\"2026-12-30 15:00:00\",\"quotaUsed\":\"0.100000\"}")));
    }

    @Test
    void quotaSyncProducerRetriesFailedPublishAndReconcilesFromRedisSnapshot() throws Exception {
        RateLimiterFacade facade = mock(RateLimiterFacade.class);
        AtomicInteger sendAttempts = new AtomicInteger(0);
        List<String> deliveredPayloads = Collections.synchronizedList(new ArrayList<>());

        doAnswer(inv -> {
            int attempt = sendAttempts.incrementAndGet();
            if (attempt == 1) {
                throw new ClientException("simulated MQ send failure");
            }
            deliveredPayloads.add(inv.getArgument(1));
            return null;
        }).when(facade).sendQuotaSyncMessage(eq("101"), anyString());

        when(facade.quota(any(QuotaCommand.class))).thenReturn(
                new QuotaResult(true, 1_000_000L, 420_000L, 580_000L, 1_767_060_000_000L, 1_767_078_000_000L)
        );

        QuotaSyncProducer producer = new QuotaSyncProducer(facade, objectMapper);
        try {
            producer.enqueueUserQuotaSync(101L, 1_767_060_000_000L, new BigDecimal("0.350000"));
            waitUntil(() -> sendAttempts.get() >= 1, 2000L);
            Thread.sleep(100L);
            assertTrue(deliveredPayloads.isEmpty(), "First failed attempt should be buffered in retry queue");

            // Trigger 30s retry + snapshot reconciliation task
            producer.flushRetriesAndReconcileActiveUsers();
            waitUntil(() -> deliveredPayloads.size() >= 2, 3000L);

            assertTrue(deliveredPayloads.stream().anyMatch(s -> s.contains("\"quotaUsed\":\"0.350000\"")));
            assertTrue(deliveredPayloads.stream().anyMatch(s -> s.contains("\"quotaUsed\":\"0.420000\"")));
        } finally {
            producer.destroy();
        }
    }

    @Test
    void groupAdminServiceEnforcesRLockBusy409RedisErrorFailClosedAndPercentSum100() throws Exception {
        RedissonClient redisson = mock(RedissonClient.class);
        RLock lock = mock(RLock.class);
        when(redisson.getLock("shoebill:lock:admin:model:10")).thenReturn(lock);

        GroupModelMapper groupModelMapper = mock(GroupModelMapper.class);
        ModelMapper modelMapper = mock(ModelMapper.class);
        UserGroupMapper userGroupMapper = mock(UserGroupMapper.class);
        ConfigSnapshotStore snapshotStore = mock(ConfigSnapshotStore.class);
        TransactionTemplate txTemplate = mock(TransactionTemplate.class);
        when(txTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });

        GroupAdminService service = new GroupAdminService(
                redisson, groupModelMapper, modelMapper, userGroupMapper,
                new AdminRequestValidator(), txTemplate, snapshotStore
        );

        // 1. Sum > 100% rejected before lock with 400 / 400002
        BizException over100 = assertThrows(BizException.class, () -> service.replaceGroupModels(10L, List.of(
                new UpsertGroupModelItemReq(1L, 60, 5L, 50L),
                new UpsertGroupModelItemReq(2L, 50, 5L, 50L)
        )));
        assertEquals(400, over100.getHttpStatus());
        assertEquals(GatewayErrorCodes.CAPACITY_PERCENT_EXCEEDED, over100.getCode());

        // 2. Duplicate groupId rejected with 409 / 400003
        BizException dup = assertThrows(BizException.class, () -> service.replaceGroupModels(10L, List.of(
                new UpsertGroupModelItemReq(1L, 40, 5L, 50L),
                new UpsertGroupModelItemReq(1L, 40, 5L, 50L)
        )));
        assertEquals(409, dup.getHttpStatus());
        assertEquals(GatewayErrorCodes.DUPLICATE_RESOURCE, dup.getCode());

        // 3. RLock contention (tryLock == false) -> 409 / 400006
        when(lock.tryLock(500L, 3000L, TimeUnit.MILLISECONDS)).thenReturn(false);
        BizException busy = assertThrows(BizException.class, () -> service.replaceGroupModels(10L, List.of(
                new UpsertGroupModelItemReq(1L, 70, 5L, 50L)
        )));
        assertEquals(409, busy.getHttpStatus());
        assertEquals(GatewayErrorCodes.CONFIG_LOCK_BUSY, busy.getCode());

        // 4. Redis connection error propagates raw RedisException (for Fail-Closed 503 / 500001, NOT 409!)
        when(lock.tryLock(500L, 3000L, TimeUnit.MILLISECONDS))
                .thenThrow(new RedisConnectionException("Redis down"));
        assertThrows(RedisConnectionException.class, () -> service.replaceGroupModels(10L, List.of(
                new UpsertGroupModelItemReq(1L, 70, 5L, 50L)
        )));

        // 5. Successful replacement unlocks, reloads local snapshot, and broadcasts RTopic config_reload
        org.mockito.Mockito.doReturn(true).when(lock).tryLock(500L, 3000L, TimeUnit.MILLISECONDS);
        when(lock.isHeldByCurrentThread()).thenReturn(true);
        ModelRow modelRow = new ModelRow();
        modelRow.setId(10L);
        modelRow.setModelCode("gpt-4.1");
        when(modelMapper.selectById(10L)).thenReturn(modelRow);
        UserGroupRow g1 = new UserGroupRow();
        g1.setId(1L);
        g1.setName("group-a");
        when(userGroupMapper.selectAll()).thenReturn(List.of(g1));
        doAnswer(inv -> {
            GroupModelRow r = inv.getArgument(0);
            r.setId(99L);
            return 1;
        }).when(groupModelMapper).insert(any(GroupModelRow.class));

        var saved = service.replaceGroupModels(10L, List.of(new UpsertGroupModelItemReq(1L, 70, 5L, 50L)));
        assertEquals(1, saved.size());
        assertEquals(70, saved.get(0).capacityPercent());
        verify(lock, times(1)).unlock();
        verify(snapshotStore, times(1)).reloadNow();
        verify(snapshotStore, times(1)).publishConfigReload("group_models", 10L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void adminServiceEnforcesDeleteProtectionsKeyMaskingAndRedisQuotaSync() {
        UserGroupMapper groupMapper = mock(UserGroupMapper.class);
        UserMapper userMapper = mock(UserMapper.class);
        ApiKeyMapper apiKeyMapper = mock(ApiKeyMapper.class);
        ProviderMapper providerMapper = mock(ProviderMapper.class);
        ProviderKeyMapper providerKeyMapper = mock(ProviderKeyMapper.class);
        ModelMapper modelMapper = mock(ModelMapper.class);
        GroupModelMapper groupModelMapper = mock(GroupModelMapper.class);
        GatewaySettingMapper settingMapper = mock(GatewaySettingMapper.class);
        UsageRecordMapper usageRecordMapper = mock(UsageRecordMapper.class);
        ConfigSnapshotStore snapshotStore = mock(ConfigSnapshotStore.class);
        RateLimiterFacade rateLimiterFacade = mock(RateLimiterFacade.class);
        RedissonClient redisson = mock(RedissonClient.class);

        AdminService adminService = new AdminService(
                groupMapper, userMapper, apiKeyMapper, providerMapper, providerKeyMapper,
                modelMapper, groupModelMapper, settingMapper, usageRecordMapper,
                new AdminRequestValidator(), snapshotStore, rateLimiterFacade, redisson,
                TestFixtures.defaultProperties()
        );

        // 1. Delete protection: default group (400005)
        UserGroupRow defGroup = new UserGroupRow();
        defGroup.setId(1L);
        defGroup.setIsDefault(1);
        when(groupMapper.selectById(1L)).thenReturn(defGroup);
        BizException delDef = assertThrows(BizException.class, () -> adminService.deleteGroup(1L));
        assertEquals(GatewayErrorCodes.DELETE_PROTECTED, delDef.getCode());

        // 2. Delete protection: group with members (400005)
        UserGroupRow nonEmptyGroup = new UserGroupRow();
        nonEmptyGroup.setId(2L);
        nonEmptyGroup.setIsDefault(0);
        when(groupMapper.selectById(2L)).thenReturn(nonEmptyGroup);
        when(userMapper.countByGroupId(2L)).thenReturn(3L);
        BizException delMembers = assertThrows(BizException.class, () -> adminService.deleteGroup(2L));
        assertEquals(GatewayErrorCodes.DELETE_PROTECTED, delMembers.getCode());

        // 3. Delete protection: provider referenced by active model (400005)
        ProviderRow provider = new ProviderRow();
        provider.setId(100L);
        when(providerMapper.selectById(100L)).thenReturn(provider);
        when(modelMapper.countActiveByProviderId(100L)).thenReturn(1L);
        BizException delProv = assertThrows(BizException.class, () -> adminService.deleteProvider(100L));
        assertEquals(GatewayErrorCodes.DELETE_PROTECTED, delProv.getCode());

        // 4. Provider key masking: never echoes plaintext
        doAnswer(inv -> {
            ProviderKeyRow row = inv.getArgument(0);
            row.setId(501L);
            return 1;
        }).when(providerKeyMapper).insert(any(ProviderKeyRow.class));
        ProviderKeyRow savedPk = new ProviderKeyRow();
        savedPk.setId(501L);
        savedPk.setProviderId(100L);
        savedPk.setApiKey("sk-upstream-secret-9876");
        savedPk.setStatus("active");
        when(providerKeyMapper.selectById(501L)).thenReturn(savedPk);
        ProviderKeyDto pkDto = adminService.addProviderKey(100L, new ProviderKeyCreateReq("sk-upstream-secret-9876"));
        assertEquals("****9876", pkDto.keyMask());
        assertFalse(pkDto.keyMask().contains("upstream"));

        // 5. Gateway API key creation returns one-time plain key & stores SHA-256 hash only
        UserRow alice = new UserRow();
        alice.setId(101L);
        alice.setName("alice");
        alice.setGroupId(1L);
        alice.setStatus("active");
        when(userMapper.selectById(101L)).thenReturn(alice);
        AtomicReference<ApiKeyRow> insertedKey = new AtomicReference<>();
        doAnswer(inv -> {
            ApiKeyRow r = inv.getArgument(0);
            r.setId(701L);
            insertedKey.set(r);
            return 1;
        }).when(apiKeyMapper).insert(any(ApiKeyRow.class));
        when(apiKeyMapper.selectById(701L)).thenAnswer(inv -> insertedKey.get());

        CreateKeyResp keyResp = adminService.createApiKey(new CreateKeyReq(101L, "ci-key"));
        assertTrue(keyResp.plainKey().startsWith("sb-sk-"));
        assertEquals(64, insertedKey.get().getKeyHash().length());
        assertNotEquals(keyResp.plainKey(), insertedKey.get().getKeyHash());
        assertTrue(keyResp.key().keyPrefix().startsWith("sb-sk-"));

        // 6. User creation calls quota("reset") and updateUser syncs Redis hash when resetWindow=false
        when(userMapper.selectByName("newuser")).thenReturn(null);
        doAnswer(inv -> {
            UserRow u = inv.getArgument(0);
            u.setId(301L);
            return 1;
        }).when(userMapper).insert(any(UserRow.class));
        UserRow createdUser = new UserRow();
        createdUser.setId(301L);
        createdUser.setName("newuser");
        createdUser.setGroupId(1L);
        createdUser.setStatus("active");
        createdUser.setQuotaPeriod("5h");
        createdUser.setQuotaLimit(new BigDecimal("2.000000"));
        createdUser.setQuotaUsed(BigDecimal.ZERO);
        when(userMapper.selectById(301L)).thenReturn(createdUser);

        adminService.createUser(new UserCreateReq("newuser", 1L, "5h", new BigDecimal("2.00")));
        verify(rateLimiterFacade, times(1)).quota(org.mockito.ArgumentMatchers.argThat(
                cmd -> "reset".equals(cmd.mode()) && cmd.userId() == 301L && cmd.quotaLimitMicro() == 2_000_000L));

        RMap<Object, Object> quotaMap = mock(RMap.class);
        when(redisson.getMap("shoebill:user_quota:301", StringCodec.INSTANCE)).thenReturn(quotaMap);
        when(quotaMap.isExists()).thenReturn(true);
        adminService.updateUser(301L, new UserUpdateReq(1L, "active", "1w", new BigDecimal("5.00"), false));
        verify(quotaMap).put("quota_limit_micro", "5000000");
        verify(quotaMap).put("period_ms", String.valueOf(604_800_000L));
    }

    @Test
    void configSnapshotStoreReloadAnd30sFingerprintFallbackUpdateServiceQpsGuard() {
        UserGroupMapper groupMapper = mock(UserGroupMapper.class);
        UserMapper userMapper = mock(UserMapper.class);
        ApiKeyMapper apiKeyMapper = mock(ApiKeyMapper.class);
        ProviderMapper providerMapper = mock(ProviderMapper.class);
        ProviderKeyMapper providerKeyMapper = mock(ProviderKeyMapper.class);
        ModelMapper modelMapper = mock(ModelMapper.class);
        GroupModelMapper groupModelMapper = mock(GroupModelMapper.class);
        GatewaySettingMapper settingMapper = mock(GatewaySettingMapper.class);

        when(groupMapper.selectAll()).thenReturn(List.of());
        when(userMapper.selectAll()).thenReturn(List.of());
        when(apiKeyMapper.selectAllNonDeleted()).thenReturn(List.of());
        when(providerMapper.selectAll()).thenReturn(List.of());
        when(providerKeyMapper.selectAll()).thenReturn(List.of());
        when(modelMapper.selectAll()).thenReturn(List.of());
        when(groupModelMapper.selectAll()).thenReturn(List.of());

        GatewaySettingRow qpsRow = new GatewaySettingRow();
        qpsRow.setId(1L);
        qpsRow.setSettingKey("service_qps_limit");
        qpsRow.setSettingValue("200");
        qpsRow.setValueType("number");
        when(settingMapper.selectAllForSnapshot()).thenReturn(List.of(qpsRow));

        ServiceQpsGuard qpsGuard = new ServiceQpsGuard(new BigDecimal("500"));
        ConfigSnapshotStore store = new ConfigSnapshotStore(
                mock(DataInitializer.class),
                groupMapper, userMapper, apiKeyMapper, providerMapper, providerKeyMapper,
                modelMapper, groupModelMapper, settingMapper,
                qpsGuard, mock(RedissonClient.class), TestFixtures.defaultProperties(), objectMapper
        );
        try {
            store.reloadNow();
            long v1 = store.get().version();
            assertEquals(new BigDecimal("200"), qpsGuard.getCurrentQps());

            // Unchanged fingerprint -> fallback check must NOT bump version
            store.verifyFingerprintAndFallbackReload();
            assertEquals(v1, store.get().version());

            // Simulate silent DB change (e.g. missed RTopic Pub/Sub) -> fallback detects diff & updates QPS
            qpsRow.setSettingValue("350");
            store.verifyFingerprintAndFallbackReload();
            assertEquals(v1 + 1, store.get().version());
            assertEquals(new BigDecimal("350"), qpsGuard.getCurrentQps());
        } finally {
            store.destroy();
        }
    }

    @Test
    void capacitySyncTaskPublishesPrometheusGaugesAndGracefulShutdownFollowsOrderedPhases() {
        // 1. CapacitySyncTask refreshes Prometheus model/group/instance gauges
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ShoebillReporter reporter = ReporterModuleFactory.create(registry, "gw-test-1");
        ConfigSnapshotStore snapshotStore = mock(ConfigSnapshotStore.class);
        RateLimiterFacade facade = mock(RateLimiterFacade.class);
        PendingRequestRegistry prRegistry = new PendingRequestRegistry();

        GatewayConfigSnapshot snap = TestFixtures.snapshotWithUpstream(
                "http://127.0.0.1:18081/v1", true, 60L, 10L, 60L, List.of("up-1")
        );
        when(snapshotStore.get()).thenReturn(snap);
        when(facade.readCurrentDownscaleFactor(anyLong())).thenReturn(BigDecimal.ONE);
        when(facade.readCurrentDownscaleFactor(10L)).thenReturn(new BigDecimal("0.800000"));
        when(facade.readGroupActiveConcurrency(1L, 10L)).thenReturn(4L);

        // Register 1 local queued request for group 1 model 10
        PendingRequest queuedPr = new PendingRequest(
                "q-1", false, System.currentTimeMillis(), System.currentTimeMillis() + 60_000L,
                new LeaseHandle("q-1", 101L, 1L, 10L, 100L, 70_000L), "q:1:10:101", null, null
        );
        prRegistry.register(queuedPr);

        CapacitySyncTask syncTask = new CapacitySyncTask(
                snapshotStore, facade, prRegistry, reporter, TestFixtures.defaultProperties()
        );
        syncTask.syncCapacityGauges();

        // total=20, factor=0.80 -> modelAvailable=16; group 70% -> ceil(16*0.7)=12
        assertEquals(20.0, registry.get("shoebill.model.configured.concurrency").tag("model", "gpt-4.1").gauge().value());
        assertEquals(16.0, registry.get("shoebill.model.available.concurrency").tag("model", "gpt-4.1").gauge().value());
        assertEquals(4.0, registry.get("shoebill.group.active.concurrency").tag("model", "gpt-4.1").tag("group", "group-a").gauge().value());
        assertEquals(12.0, registry.get("shoebill.group.available.concurrency").tag("model", "gpt-4.1").tag("group", "group-a").gauge().value());
        assertEquals(1.0, registry.get("shoebill.instance.queued.requests").tag("model", "gpt-4.1").tag("group", "group-a").tag("instance", "gw-test-1").gauge().value());

        // 2. GracefulShutdownLifecycle ordering & phase relative to QuotaSyncConsumer & UsageRecordWriter
        PendingRequest runningPr = new PendingRequest(
                "r-1", false, System.currentTimeMillis(), System.currentTimeMillis() + 60_000L,
                new LeaseHandle("r-1", 101L, 1L, 10L, 100L, 70_000L), "q:1:10:101", null, null
        );
        runningPr.forceRunningDirect();
        prRegistry.register(runningPr);

        AtomicBoolean queuedCancelled = new AtomicBoolean(false);
        AtomicBoolean runningAborted = new AtomicBoolean(false);
        queuedPr.setQueueTerminationCallbacks(() -> {
            queuedCancelled.set(true);
            prRegistry.markFinished(queuedPr);
        }, () -> {});
        runningPr.setShutdownAbortCallback(force -> {
            runningAborted.set(true);
            prRegistry.markFinished(runningPr);
        });

        GatewayGracefulShutdownLifecycle lifecycle = new GatewayGracefulShutdownLifecycle(
                facade, prRegistry, TestFixtures.defaultProperties()
        );
        QuotaSyncConsumer quotaConsumer = new QuotaSyncConsumer(
                TestFixtures.defaultProperties(), mock(UserMapper.class), objectMapper
        );
        UsageRecordWriter recordWriter = new UsageRecordWriter(
                mock(UsageRecordMapper.class), TestFixtures.defaultProperties()
        );
        // SmartLifecycle stops higher phase numbers first
        assertTrue(lifecycle.getPhase() > quotaConsumer.getPhase());
        assertTrue(quotaConsumer.getPhase() > recordWriter.getPhase());

        lifecycle.start();
        AtomicBoolean callbackRan = new AtomicBoolean(false);
        lifecycle.stop(() -> callbackRan.set(true));

        assertTrue(callbackRan.get());
        assertTrue(queuedCancelled.get(), "QUEUED requests must be cancelled during graceful shutdown");
        assertTrue(runningAborted.get(), "RUNNING requests must be aborted during graceful shutdown");
        InOrder order = inOrder(facade);
        order.verify(facade).closeWaitConsumer();
        order.verify(facade).shutdown(any(Duration.class));
    }

    private static MessageView mockMessage(String json) {
        MessageView view = mock(MessageView.class);
        when(view.getBody()).thenReturn(ByteBuffer.wrap(json.getBytes(StandardCharsets.UTF_8)));
        when(view.getMessageId()).thenReturn(mock(org.apache.rocketmq.client.apis.message.MessageId.class));
        return view;
    }

    private static void waitUntil(java.util.function.BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) {
                return;
            }
            Thread.sleep(20L);
        }
        assertTrue(cond.getAsBoolean(), "Condition not satisfied within " + timeoutMs + "ms");
    }
}
