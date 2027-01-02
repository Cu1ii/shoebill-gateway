package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alibaba.cola.extension.BizScenario;
import com.alibaba.cola.extension.ExtensionExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.supplier.dto.AccountHealthStatus;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.dto.CredentialStatus;
import com.shoebill.supplier.dto.UpstreamProtocol;
import com.shoebill.supplier.internal.crypto.CredentialCipher;
import com.shoebill.supplier.internal.extension.CredentialAuthExtPt;
import com.shoebill.supplier.internal.extension.ExtensionModels.CredentialAuthContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.OAuthTokenResult;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import com.shoebill.supplier.internal.refresh.CredentialRefreshMetrics;
import com.shoebill.supplier.internal.refresh.CredentialRefreshRequested;
import com.shoebill.supplier.internal.refresh.CredentialRefreshService;
import com.shoebill.supplier.internal.refresh.CredentialRefreshService.RefreshProcessOutcome;
import com.shoebill.supplier.internal.service.SupplierReadRepository;
import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

class CredentialRefreshCoreTest {

    private static final String KEY_32 = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes());

    @Test
    void delayLevelCalculationFloorsCorrectly() {
        long[] levels = {0L, 10L, 30L, 60L, 120L, 300L, 600L, 1200L, 1800L};
        assertEquals(600L, CredentialRefreshService.computeDelaySeconds(1200L, 600L, levels));
        assertEquals(300L, CredentialRefreshService.computeDelaySeconds(1100L, 600L, levels));
        assertEquals(0L, CredentialRefreshService.computeDelaySeconds(400L, 600L, levels));
        assertEquals(1800L, CredentialRefreshService.computeDelaySeconds(5000L, 600L, levels));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dedupPreventsDuplicateAndSendFailureDeletesDedupMarker() {
        RedissonClient redisson = mock(RedissonClient.class);
        RBucket<String> bucket = mock(RBucket.class);
        when(redisson.<String>getBucket(anyString(), any())).thenReturn(bucket);
        when(bucket.setIfAbsent(eq("1"), any())).thenReturn(true, false, true);

        AtomicBoolean failSend = new AtomicBoolean(false);
        List<CredentialRefreshRequested> sent = new ArrayList<>();
        CredentialRefreshService svc = new CredentialRefreshService(
                TestFixtures.defaultProperties(), redisson,
                mock(UpstreamCredentialMapper.class), mock(ProviderKeyMapper.class),
                mock(SupplierReadRepository.class), new CredentialCipher(KEY_32),
                mock(ExtensionExecutor.class), new CredentialRefreshMetrics(new SimpleMeterRegistry()),
                new ObjectMapper()
        ) {
            @Override
            protected void sendDelayMessage(CredentialRefreshRequested task, long delaySeconds) {
                if (failSend.get()) {
                    throw new IllegalStateException("broker down");
                }
                sent.add(task);
            }
        };

        assertTrue(svc.tryScheduleDeduped("cred_1", 1L, CredentialRefreshRequested.TRIGGER_AUTO, 300L, null));
        assertFalse(svc.tryScheduleDeduped("cred_1", 1L, CredentialRefreshRequested.TRIGGER_AUTO, 300L, null));
        assertEquals(1, sent.size());

        failSend.set(true);
        assertFalse(svc.tryScheduleDeduped("cred_1", 2L, CredentialRefreshRequested.TRIGGER_AUTO, 300L, null));
        verify(bucket, times(1)).delete();
    }

    @Test
    void staleVersionConflictAndPermanentFailureAreHandledWithoutOverwritingOrClearingDisable() throws Exception {
        RedissonClient redisson = mock(RedissonClient.class);
        RLock lock = mock(RLock.class);
        when(redisson.getLock(anyString())).thenReturn(lock);
        when(lock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);

        UpstreamCredentialMapper credMapper = mock(UpstreamCredentialMapper.class);
        ProviderKeyMapper keyMapper = mock(ProviderKeyMapper.class);
        SupplierReadRepository readRepo = mock(SupplierReadRepository.class);
        ExtensionExecutor extExec = mock(ExtensionExecutor.class);
        CredentialCipher cipher = new CredentialCipher(KEY_32);

        ProviderRecord prov = new ProviderRecord(1L, "sup_c", "Codex", BillingMode.SUBSCRIPTION,
                AuthType.OAUTH, UpstreamProtocol.CODEX_RESPONSES, "https://chatgpt.com", true,
                BigDecimal.ONE, "sup_c", null, BigDecimal.ZERO, 0L, false, "active");
        // Account intentionally DISABLED manually — refresh must NEVER touch providerKeyMapper!
        AccountRecord acc = new AccountRecord(10L, "acc_1", 1L, "sup_c", BillingMode.SUBSCRIPTION,
                UpstreamProtocol.CODEX_RESPONSES, "p1", "id-1", AuthType.OAUTH, "sup_c",
                100, 100, null, AccountHealthStatus.DISABLED, null, 0, BigDecimal.ZERO, "disabled");
        when(readRepo.findAccountByCode("acc_1")).thenReturn(Optional.of(acc));
        when(readRepo.findProvider(1L)).thenReturn(Optional.of(prov));

        UpstreamCredentialRow row = new UpstreamCredentialRow();
        row.setCredentialCode("cred_1");
        row.setAccountCode("acc_1");
        row.setAuthType("OAUTH");
        row.setSecretCiphertext(cipher.encrypt("at-old"));
        row.setRefreshTokenCiphertext(cipher.encrypt("rt-old"));
        row.setVersion(5L);
        row.setCredentialStatus("VALID");
        row.setDeleted(0);
        when(credMapper.selectByCredentialCode("cred_1")).thenReturn(row);

        List<CredentialRefreshRequested> retries = new ArrayList<>();
        CredentialRefreshService svc = new CredentialRefreshService(
                TestFixtures.defaultProperties(), redisson, credMapper, keyMapper, readRepo,
                cipher, extExec, new CredentialRefreshMetrics(new SimpleMeterRegistry()), new ObjectMapper()
        ) {
            @Override
            protected void sendDelayMessage(CredentialRefreshRequested task, long delaySeconds) {
                retries.add(task);
            }
        };

        // 1. Stale version task ends immediately without calling refresh
        RefreshProcessOutcome stale = svc.processRefreshTask(new CredentialRefreshRequested(
                "t1", "cred_1", 4L, CredentialRefreshRequested.TRIGGER_AUTO, 0, System.currentTimeMillis(), null));
        assertEquals(RefreshProcessOutcome.SKIPPED_STALE, stale);
        verify(extExec, never()).execute(any(), any(BizScenario.class), any());

        // 2. Optimistic lock conflict (0 rows updated) -> ACK without retry
        CredentialAuthExtPt okExt = new CredentialAuthExtPt() {
            @Override public void applyAuth(CredentialAuthContext context) {}
            @Override public OAuthTokenResult refresh(ProviderRecord p, CredentialMaterial c) {
                return new OAuthTokenResult(true, "at-new", "rt-new", null,
                        LocalDateTime.now().plusHours(1), false, 200, null, null);
            }
        };
        when(extExec.execute(any(), any(BizScenario.class), any())).thenAnswer(inv -> {
            Function<CredentialAuthExtPt, Object> fn = inv.getArgument(2);
            return fn.apply(okExt);
        });
        when(credMapper.updateByVersion(eq("cred_1"), eq(5L), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(0);
        RefreshProcessOutcome conflict = svc.processRefreshTask(new CredentialRefreshRequested(
                "t2", "cred_1", 5L, CredentialRefreshRequested.TRIGGER_AUTO, 0, System.currentTimeMillis(), null));
        assertEquals(RefreshProcessOutcome.VERSION_CONFLICT, conflict);
        assertTrue(retries.isEmpty());

        // 3. Permanent failure (invalid_grant) -> marks REAUTH_REQUIRED and stops retrying
        CredentialAuthExtPt revokedExt = new CredentialAuthExtPt() {
            @Override public void applyAuth(CredentialAuthContext context) {}
            @Override public OAuthTokenResult refresh(ProviderRecord p, CredentialMaterial c) {
                return OAuthTokenResult.failed(true, 401, "invalid_grant", "revoked");
            }
        };
        when(extExec.execute(any(), any(BizScenario.class), any())).thenAnswer(inv -> {
            Function<CredentialAuthExtPt, Object> fn = inv.getArgument(2);
            return fn.apply(revokedExt);
        });
        RefreshProcessOutcome perm = svc.processRefreshTask(new CredentialRefreshRequested(
                "t3", "cred_1", 5L, CredentialRefreshRequested.TRIGGER_AUTO, 0, System.currentTimeMillis(), null));
        assertEquals(RefreshProcessOutcome.PERMANENT_FAILURE, perm);
        verify(credMapper, times(1)).updateStatusByVersion(
                eq("cred_1"), eq(5L), eq("REAUTH_REQUIRED"), anyString());
        assertTrue(retries.isEmpty());

        // Refresh NEVER mutates account manual disable / health / entitlement state!
        verify(keyMapper, never()).updateById(any());
        verify(keyMapper, never()).updateHealthState(anyLong(), any(), any(), any());
    }
}
