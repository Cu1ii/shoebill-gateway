package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.VarArgFunction;
import org.luaj.vm2.lib.jse.JsePlatform;

class LuaScriptsCoreTest {

    private FakeRedisLuaHarness redis;

    @BeforeEach
    void setUp() {
        redis = new FakeRedisLuaHarness(1_766_985_600_000L);
    }

    @Test
    void acquireOrEnqueueHandlesDirectGrantGcraTpmAndQueueIsolation() {
        List<String> keys = acquireKeys(501, 2, 10, "r1");
        // Direct grant #1: userConcLimit=2, totalConc=20, pct=70 (eff=14), rpm=60 (1s interval), tpm=10000
        LuaValue r1 = redis.eval("acquire_or_enqueue.lua", keys,
                "r1", "501", "2", "10", "3000", "2", "20", "70", "60", "10000", "100", "60", "http://a:8080", "0");
        assertEquals("DIRECT_GRANTED", r1.get(1).tojstring());
        assertEquals(14, r1.get(4).toint());
        String tatAfterR1 = redis.strings.get("shoebill:rpm:g:2:m:10");
        assertEquals("1766985601000000", tatAfterR1);

        // 100ms later: GCRA should reject into queue and MUST NOT push tat_us forward!
        redis.advanceMs(100);
        LuaValue r2 = redis.eval("acquire_or_enqueue.lua", acquireKeys(501, 2, 10, "r2"),
                "r2", "501", "2", "10", "2000", "2", "20", "70", "60", "10000", "100", "60", "http://a:8080", "0");
        assertEquals("ENQUEUED", r2.get(1).tojstring());
        assertEquals("group_rpm_full", r2.get(2).tojstring());
        assertEquals(tatAfterR1, redis.strings.get("shoebill:rpm:g:2:m:10"));
        assertTrue(redis.zsets.get("shoebill:pub_waiters:g:2:m:10").containsKey("r2"));

        // Clear r2 to test single-request over TPM
        redis.zsets.get("shoebill:waiters:u:501").clear();
        redis.zsets.get("shoebill:pub_waiters:g:2:m:10").clear();
        LuaValue overTpm = redis.eval("acquire_or_enqueue.lua", acquireKeys(501, 2, 10, "r-big"),
                "r-big", "501", "2", "10", "10001", "2", "20", "70", "60", "10000", "100", "60", "http://a:8080", "0");
        assertEquals("REJECT_SINGLE_OVER_TPM", overTpm.get(1).tojstring());

        // User 501 personal concurrency saturated (limit=1), group capacity ample: MUST NOT add pub_waiters
        redis.zsets.get("shoebill:conc:u:501:g:2:m:10").put("active-u501", (double) (redis.nowMs + 90_000));
        redis.advanceMs(2_000);
        LuaValue rUserFull = redis.eval("acquire_or_enqueue.lua", acquireKeys(501, 2, 10, "r3"),
                "r3", "501", "2", "10", "500", "1", "20", "70", "60", "10000", "2", "60", "http://a:8080", "0");
        assertEquals("ENQUEUED", rUserFull.get(1).tojstring());
        assertEquals("user_concurrency_limit", rUserFull.get(2).tojstring());
        assertFalse(redis.zsets.getOrDefault("shoebill:pub_waiters:g:2:m:10", Map.of()).containsKey("r3"));

        // Another user 502 in same group can still DIRECT_GRANTED when pub_waiters is empty!
        LuaValue otherUser = redis.eval("acquire_or_enqueue.lua", acquireKeys(502, 2, 10, "r4"),
                "r4", "502", "2", "10", "500", "2", "20", "70", "60", "10000", "2", "60", "http://a:8080", "0");
        assertEquals("DIRECT_GRANTED", otherUser.get(1).tojstring());

        // User queue full -> REJECT_QUEUE_FULL
        redis.zsets.get("shoebill:waiters:u:501").put("q-extra", (double) (redis.nowMs + 60_000));
        LuaValue qFull = redis.eval("acquire_or_enqueue.lua", acquireKeys(501, 2, 10, "r5"),
                "r5", "501", "2", "10", "500", "1", "20", "70", "60", "10000", "2", "60", "http://a:8080", "0");
        assertEquals("REJECT_QUEUE_FULL", qFull.get(1).tojstring());
    }

    @Test
    void grantQueuedEnforcesUserConcIsolationAndStarvationStrategyA() {
        // Group conc is occupied by user 502, user 501 personal conc is ALSO full -> t1 must enqueue
        redis.zsets.computeIfAbsent("shoebill:conc:g:2:m:10", k -> new HashMap<>())
                .put("g-busy", (double) (redis.nowMs + 90_000));
        redis.zsets.computeIfAbsent("shoebill:conc:u:501:g:2:m:10", k -> new HashMap<>())
                .put("u-busy", (double) (redis.nowMs + 90_000));
        LuaValue enq = redis.eval("acquire_or_enqueue.lua", acquireKeys(501, 2, 10, "t1"),
                "t1", "501", "2", "10", "1000", "1", "1", "100", "0", "0", "10", "60", "http://a:8080", "0");
        assertEquals("ENQUEUED", enq.get(1).tojstring());

        redis.advanceMs(12_000); // > 10s starvation threshold, yet personal conc is full -> MUST NOT acquire group reserve lock!
        LuaValue resPersonal = redis.eval("grant_queued.lua", grantKeys(501, 2, 10, "t1"),
                "t1", "1", "1", "100", "0", "0", "10000", "15000");
        assertEquals("SUSPEND_USER_CONC", resPersonal.get(1).tojstring());
        assertEquals(300, resPersonal.get(3).toint());
        assertNull(redis.hashes.get("shoebill:reserve:g:2:m:10"));

        // Release user personal conc, group conc is still held by user 502 -> t1 grabs strategy A lock!
        redis.zsets.get("shoebill:conc:u:501:g:2:m:10").clear();
        LuaValue resLock = redis.eval("grant_queued.lua", grantKeys(501, 2, 10, "t1"),
                "t1", "2", "1", "100", "0", "0", "10000", "15000");
        assertEquals("SUSPEND_GROUP_CAP", resLock.get(1).tojstring());
        assertEquals(100, resLock.get(3).toint());
        assertEquals(1, resLock.get(4).toint());
        assertEquals("t1", redis.hashes.get("shoebill:reserve:g:2:m:10").get("holder_req_id"));

        // User 503 arrives and sees t1's reserve lock -> SUSPEND_RESERVED 200ms
        LuaValue enq2 = redis.eval("acquire_or_enqueue.lua", acquireKeys(503, 2, 10, "t2"),
                "t2", "503", "2", "10", "500", "2", "1", "100", "0", "0", "10", "60", "http://a:8080", "0");
        assertEquals("ENQUEUED", enq2.get(1).tojstring());
        LuaValue resReserved = redis.eval("grant_queued.lua", grantKeys(503, 2, 10, "t2"),
                "t2", "2", "1", "100", "0", "0", "10000", "15000");
        assertEquals("SUSPEND_RESERVED", resReserved.get(1).tojstring());
        assertEquals(200, resReserved.get(3).toint());

        // Group conc frees up -> t1 gets GRANTED with 15s handoff lease & clears reserve lock
        redis.zsets.get("shoebill:conc:g:2:m:10").clear();
        LuaValue granted = redis.eval("grant_queued.lua", grantKeys(501, 2, 10, "t1"),
                "t1", "2", "1", "100", "0", "0", "10000", "15000");
        assertEquals("GRANTED", granted.get(1).tojstring());
        assertEquals("http://a:8080", granted.get(2).tojstring());
        assertNull(redis.hashes.get("shoebill:reserve:g:2:m:10"));
        assertEquals(redis.nowMs + 15_000.0, redis.zsets.get("shoebill:conc:g:2:m:10").get("t1"));

        // Duplicate delivery -> DROP_ACK tombstone cleanup
        LuaValue dup = redis.eval("grant_queued.lua", grantKeys(501, 2, 10, "t1"),
                "t1", "2", "1", "100", "0", "0", "10000", "15000");
        assertEquals("DROP_ACK", dup.get(1).tojstring());

        // Expired ticket -> EXPIRED_ACK
        LuaValue enq3 = redis.eval("acquire_or_enqueue.lua", acquireKeys(503, 2, 10, "t3"),
                "t3", "503", "2", "10", "500", "2", "1", "100", "0", "0", "10", "5", "http://a:8080", "0");
        assertEquals("ENQUEUED", enq3.get(1).tojstring());
        redis.advanceMs(6_000);
        LuaValue exp = redis.eval("grant_queued.lua", grantKeys(503, 2, 10, "t3"),
                "t3", "2", "1", "100", "0", "0", "10000", "15000");
        assertEquals("EXPIRED_ACK", exp.get(1).tojstring());
    }

    @Test
    void cancelTicketAndReleaseAndSettleAndRenewLeasesAreIdempotent() {
        // Occupy group conc=1 so c1 enqueues, hold reserve lock, then cancel
        redis.zsets.computeIfAbsent("shoebill:conc:g:2:m:10", k -> new HashMap<>())
                .put("busy-1", (double) (redis.nowMs + 90_000));
        LuaValue enqC1 = redis.eval("acquire_or_enqueue.lua", acquireKeys(501, 2, 10, "c1"),
                "c1", "501", "2", "10", "5000", "2", "1", "100", "0", "10000", "10", "60", "http://a:8080", "0");
        assertEquals("ENQUEUED", enqC1.get(1).tojstring());
        redis.hashes.computeIfAbsent("shoebill:reserve:g:2:m:10", k -> new HashMap<>()).put("holder_req_id", "c1");
        LuaValue cancelled = redis.eval("cancel_ticket.lua", List.of(
                "shoebill:ticket:c1", "shoebill:waiters:u:501", "shoebill:pub_waiters:g:2:m:10", "shoebill:reserve:g:2:m:10"),
                "c1", "CANCELLED");
        assertEquals("CANCELLED_IN_QUEUE", cancelled.get(1).tojstring());
        assertNull(redis.hashes.get("shoebill:reserve:g:2:m:10"));
        redis.zsets.get("shoebill:conc:g:2:m:10").clear();

        // Direct grant with est=5000 from bucket=10000 -> leaves 5000
        LuaValue granted = redis.eval("acquire_or_enqueue.lua", acquireKeys(501, 2, 10, "s1"),
                "s1", "501", "2", "10", "5000", "2", "10", "100", "0", "10000", "10", "60", "http://a:8080", "0");
        assertEquals("DIRECT_GRANTED", granted.get(1).tojstring());

        // Cancel after GRANTED (simulated ticket GRANTED) -> ALREADY_GRANTED, leaves conc & TPM untouched
        redis.hashes.computeIfAbsent("shoebill:ticket:s1", k -> new HashMap<>()).put("state", "GRANTED");
        LuaValue cancelAfter = redis.eval("cancel_ticket.lua", List.of(
                "shoebill:ticket:s1", "shoebill:waiters:u:501", "shoebill:pub_waiters:g:2:m:10", "shoebill:reserve:g:2:m:10"),
                "s1", "CANCELLED");
        assertEquals("ALREADY_GRANTED", cancelAfter.get(1).tojstring());
        assertEquals(1, redis.zsets.get("shoebill:conc:g:2:m:10").size());

        // Renew leases: updates existing s1 and ignores non-existent ghost-req (ZADD XX)
        redis.advanceMs(30_000);
        LuaValue renewed = redis.eval("renew_leases.lua", List.of(
                "shoebill:conc:u:501:g:2:m:10", "shoebill:conc:g:2:m:10"),
                "90000", "1", "s1", "2", "s1", "1", "ghost-req", "2", "ghost-req");
        assertEquals(2, renewed.toint());
        assertFalse(redis.zsets.get("shoebill:conc:u:501:g:2:m:10").containsKey("ghost-req"));

        // Release and settle: actual=1420 refunds 3580; 30s elapsed refilled bucket up to 10000 -> capped at 10000
        LuaValue settle1 = redis.eval("release_and_settle.lua", List.of(
                "shoebill:conc:u:501:g:2:m:10", "shoebill:conc:g:2:m:10", "shoebill:tpm:g:2:m:10",
                "shoebill:settle_guard:s1", "shoebill:ticket:s1"),
                "s1", "10000", "5000", "1420");
        assertEquals(1, settle1.get(1).toint());
        assertEquals(0, redis.zsets.get("shoebill:conc:g:2:m:10").size());
        assertEquals(0, new BigDecimal(settle1.get(2).tojstring()).compareTo(new BigDecimal("10000.000000")));

        // Second settle call -> idempotent releasedFlag=0
        LuaValue settle2 = redis.eval("release_and_settle.lua", List.of(
                "shoebill:conc:u:501:g:2:m:10", "shoebill:conc:g:2:m:10", "shoebill:tpm:g:2:m:10",
                "shoebill:settle_guard:s1", "shoebill:ticket:s1"),
                "s1", "10000", "5000", "0");
        assertEquals(0, settle2.get(1).toint());

        // Over-consumption allows negative TPM balance
        redis.eval("acquire_or_enqueue.lua", acquireKeys(501, 2, 10, "s2"),
                "s2", "501", "2", "10", "9500", "2", "10", "100", "0", "10000", "10", "60", "http://a:8080", "0");
        LuaValue settleOver = redis.eval("release_and_settle.lua", List.of(
                "shoebill:conc:u:501:g:2:m:10", "shoebill:conc:g:2:m:10", "shoebill:tpm:g:2:m:10",
                "shoebill:settle_guard:s2", "shoebill:ticket:s2"),
                "s2", "10000", "9500", "12000");
        assertEquals(1, settleOver.get(1).toint());
        assertTrue(new BigDecimal(settleOver.get(2).tojstring()).compareTo(BigDecimal.ZERO) < 0);
    }

    @Test
    void recordUpstream429AppliesCooldownFloorAndRecovery() {
        List<String> keys = List.of("shoebill:downscale:m:10");
        // t0: 1.0 -> 0.8
        LuaValue f1 = redis.eval("record_upstream_429.lua", keys, "2000", "0.8", "0.5", "60000", "0.1", "0");
        assertEquals("0.800000", f1.get(1).tojstring());
        assertEquals(1, f1.get(2).toint());

        // t0 + 1000ms (< 2000ms cooldown): unchanged
        redis.advanceMs(1000);
        LuaValue fCooldown = redis.eval("record_upstream_429.lua", keys, "2000", "0.8", "0.5", "60000", "0.1", "0");
        assertEquals("0.800000", fCooldown.get(1).tojstring());
        assertEquals(0, fCooldown.get(2).toint());

        // t0 + 2500ms (>= 2000ms cooldown): 0.8 -> 0.64 -> 0.512 -> 0.50 floor
        redis.advanceMs(1500);
        LuaValue f2 = redis.eval("record_upstream_429.lua", keys, "2000", "0.8", "0.5", "60000", "0.1", "0");
        assertEquals("0.640000", f2.get(1).tojstring());
        redis.advanceMs(2500);
        LuaValue f3 = redis.eval("record_upstream_429.lua", keys, "2000", "0.8", "0.5", "60000", "0.1", "0");
        assertEquals("0.512000", f3.get(1).tojstring());
        redis.advanceMs(2500);
        LuaValue f4 = redis.eval("record_upstream_429.lua", keys, "2000", "0.8", "0.5", "60000", "0.1", "0");
        assertEquals("0.500000", f4.get(1).tojstring());

        // Quiet 120s (60s grace + 60s recovery -> 0.5 + 0.1 = 0.6), next 429 -> 0.6 * 0.8 = 0.48 -> clamped 0.50
        redis.advanceMs(120_000);
        LuaValue fRec = redis.eval("record_upstream_429.lua", keys, "2000", "0.8", "0.5", "60000", "0.1", "0");
        assertNotEquals(0, fRec.get(2).toint());
        assertEquals("0.500000", fRec.get(1).tojstring());
    }

    @Test
    void userBudgetOpsHandlesReserveCrossWindowOverageAndIdempotency() {
        List<String> keys = List.of(
                "shoebill:user_budget:501",
                "shoebill:user_budget:res:r1",
                "shoebill:user_budget:settle:s1"
        );
        long t0 = redis.nowMs;
        long fiveHours = 18_000_000L;
        long oneUsdMicro = 1_000_000L;

        // Reset user budget to $1.00
        LuaValue reset = redis.eval("user_budget_ops.lua", keys,
                "reset", String.valueOf(oneUsdMicro), String.valueOf(fiveHours), String.valueOf(t0), "0", "0", "0", "604800");
        assertEquals(1, reset.get(1).toint());
        assertEquals(1_000_000L, reset.get(5).tolong());

        // Request 1 atomically reserves $0.80 -> succeeds, available drops to $0.20
        LuaValue res1 = redis.eval("user_budget_ops.lua", keys,
                "reserve", String.valueOf(oneUsdMicro), String.valueOf(fiveHours), String.valueOf(t0), "0", "800000", "0", "604800");
        assertEquals(1, res1.get(1).toint());
        assertEquals(800_000L, res1.get(4).tolong());
        assertEquals(200_000L, res1.get(5).tolong());

        // Request 2 tries to reserve $0.80 concurrently -> MUST fail (only $0.20 available)
        List<String> keys2 = List.of("shoebill:user_budget:501", "shoebill:user_budget:res:r2", "");
        LuaValue res2 = redis.eval("user_budget_ops.lua", keys2,
                "reserve", String.valueOf(oneUsdMicro), String.valueOf(fiveHours), String.valueOf(t0), "0", "800000", "0", "604800");
        assertEquals(0, res2.get(1).toint());
        assertEquals(4, res2.get(10).toint());

        // Settle r1 with actual $0.50 -> releases $0.80 reserve, charges $0.50, available becomes $0.50
        LuaValue set1 = redis.eval("user_budget_ops.lua", keys,
                "settle", String.valueOf(oneUsdMicro), String.valueOf(fiveHours), String.valueOf(t0), "0", "500000", String.valueOf(t0), "604800");
        assertEquals(1, set1.get(1).toint());
        assertEquals(500_000L, set1.get(3).tolong());
        assertEquals(0L, set1.get(4).tolong());
        assertEquals(500_000L, set1.get(5).tolong());

        // Duplicate settle with same key & amount -> idempotent replay (code=2), no double charge!
        LuaValue dup = redis.eval("user_budget_ops.lua", keys,
                "settle", String.valueOf(oneUsdMicro), String.valueOf(fiveHours), String.valueOf(t0), "0", "500000", String.valueOf(t0), "604800");
        assertEquals(1, dup.get(1).toint());
        assertEquals(2, dup.get(10).toint());
        assertEquals(500_000L, dup.get(3).tolong());

        // Same settlementKey with DIFFERENT amount -> MUST reject overwrite (code=9)!
        LuaValue conflict = redis.eval("user_budget_ops.lua", keys,
                "settle", String.valueOf(oneUsdMicro), String.valueOf(fiveHours), String.valueOf(t0), "0", "900000", String.valueOf(t0), "604800");
        assertEquals(0, conflict.get(1).toint());
        assertEquals(9, conflict.get(10).toint());

        // Cross-window protection: advance past 5h window, replay an old-window settle -> MUST NOT deduct from new window!
        redis.advanceMs(fiveHours + 1_000L);
        List<String> keysOldWin = List.of("shoebill:user_budget:501", "", "shoebill:user_budget:settle:s-old");
        LuaValue cross = redis.eval("user_budget_ops.lua", keysOldWin,
                "settle", String.valueOf(oneUsdMicro), String.valueOf(fiveHours), String.valueOf(t0), "0", "300000", String.valueOf(t0), "604800");
        assertEquals(1, cross.get(1).toint());
        assertEquals(5, cross.get(10).toint());
        assertEquals(0L, cross.get(3).tolong());

        // Overage: charge $1.20 against $1.00 -> used=1,200,000, overage=200,000, paused=1
        List<String> keysOver = List.of("shoebill:user_budget:501", "", "shoebill:user_budget:settle:s-over");
        LuaValue over = redis.eval("user_budget_ops.lua", keysOver,
                "settle", String.valueOf(oneUsdMicro), String.valueOf(fiveHours), String.valueOf(t0), "0", "1200000", "0", "604800");
        assertEquals(1, over.get(1).toint());
        assertEquals(200_000L, over.get(8).tolong());
        assertEquals(1, over.get(9).toint());

        // Next check while paused -> rejected with code=3
        LuaValue pausedCheck = redis.eval("user_budget_ops.lua", keys,
                "check", String.valueOf(oneUsdMicro), String.valueOf(fiveHours), String.valueOf(t0), "0", "100", "0", "604800");
        assertEquals(0, pausedCheck.get(1).toint());
        assertEquals(3, pausedCheck.get(10).toint());
    }

    @Test
    void supplierBalanceOpsHandlesReserveDiffReleaseOverageAndChangelog() {
        List<String> keys1 = List.of(
                "shoebill:supplier:bal:sup_a",
                "shoebill:supplier:res:sr1",
                "shoebill:supplier:settle:sk1",
                "shoebill:supplier:changelog"
        );
        // Reserve $0.80 against $1.00 initial balance -> OK
        LuaValue r1 = redis.eval("supplier_balance_ops.lua", keys1,
                "reserve", "1000000", "800000", "", "", "604800");
        assertEquals(1, r1.get(1).toint());
        assertEquals(800_000L, r1.get(3).tolong());
        assertEquals(200_000L, r1.get(4).tolong());

        // Concurrent $0.80 reserve -> fails with code=5 (ESTIMATE_EXCEEDS_AVAILABLE, balance still > 0)
        List<String> keys2 = List.of("shoebill:supplier:bal:sup_a", "shoebill:supplier:res:sr2", "", "shoebill:supplier:changelog");
        LuaValue r2 = redis.eval("supplier_balance_ops.lua", keys2,
                "reserve", "1000000", "800000", "", "", "604800");
        assertEquals(0, r2.get(1).toint());
        assertEquals(5, r2.get(8).toint());

        // Settle sr1 for $0.50 -> balance becomes $0.50, seq=1, changelog written atomically!
        LuaValue s1 = redis.eval("supplier_balance_ops.lua", keys1,
                "settle", "1000000", "500000", "sk1", "{\"settlementKey\":\"sk1\",\"providerId\":1", "604800");
        assertEquals(1, s1.get(1).toint());
        assertEquals(500_000L, s1.get(2).tolong());
        assertEquals(0L, s1.get(3).tolong());
        assertEquals(1L, s1.get(7).tolong());
        String changelogJson = redis.hashes.get("shoebill:supplier:changelog").get("sk1");
        assertNotNull(changelogJson);
        assertTrue(changelogJson.contains("\"balanceAfterMicro\":500000"));
        assertTrue(changelogJson.contains("\"ledgerSeq\":1"));

        // Price increase / overage: settle $0.70 against remaining $0.50 -> balance=0, overage=$0.20, paused=1, seq=2
        List<String> keysOver = List.of("shoebill:supplier:bal:sup_a", "", "shoebill:supplier:settle:sk2", "shoebill:supplier:changelog");
        LuaValue sOver = redis.eval("supplier_balance_ops.lua", keysOver,
                "settle", "1000000", "700000", "sk2", "{\"settlementKey\":\"sk2\",\"providerId\":1", "604800");
        assertEquals(1, sOver.get(1).toint());
        assertEquals(0L, sOver.get(2).tolong());
        assertEquals(200_000L, sOver.get(5).tolong());
        assertEquals(1, sOver.get(6).toint());
        assertEquals(2L, sOver.get(7).tolong());

        // Unlimited (-1) supplier always succeeds without deduction
        List<String> keysUnlim = List.of("shoebill:supplier:bal:sup_unlim", "shoebill:supplier:res:sr_u", "", "shoebill:supplier:changelog");
        LuaValue uRes = redis.eval("supplier_balance_ops.lua", keysUnlim,
                "reserve", "-1", "9999999", "", "", "604800");
        assertEquals(1, uRes.get(1).toint());
        assertEquals(-1L, uRes.get(4).tolong());
    }

    private static List<String> acquireKeys(long u, long g, long m, String reqId) {
        return List.of(
                "shoebill:conc:u:" + u + ":g:" + g + ":m:" + m,
                "shoebill:conc:g:" + g + ":m:" + m,
                "shoebill:waiters:u:" + u,
                "shoebill:pub_waiters:g:" + g + ":m:" + m,
                "shoebill:reserve:g:" + g + ":m:" + m,
                "shoebill:rpm:g:" + g + ":m:" + m,
                "shoebill:tpm:g:" + g + ":m:" + m,
                "shoebill:downscale:m:" + m,
                "shoebill:ticket:" + reqId
        );
    }

    private static List<String> grantKeys(long u, long g, long m, String reqId) {
        return List.of(
                "shoebill:ticket:" + reqId,
                "shoebill:conc:u:" + u + ":g:" + g + ":m:" + m,
                "shoebill:conc:g:" + g + ":m:" + m,
                "shoebill:waiters:u:" + u,
                "shoebill:pub_waiters:g:" + g + ":m:" + m,
                "shoebill:reserve:g:" + g + ":m:" + m,
                "shoebill:rpm:g:" + g + ":m:" + m,
                "shoebill:tpm:g:" + g + ":m:" + m,
                "shoebill:downscale:m:" + m
        );
    }

    static final class FakeRedisLuaHarness {
        final Map<String, String> strings = new HashMap<>();
        final Map<String, Map<String, String>> hashes = new HashMap<>();
        final Map<String, Map<String, Double>> zsets = new HashMap<>();
        final Map<String, Long> expireAtMs = new HashMap<>();
        final Map<String, Long> ttls = new HashMap<>();
        long nowMs;

        FakeRedisLuaHarness(long initialNowMs) {
            this.nowMs = initialNowMs;
        }

        void advanceMs(long deltaMs) {
            this.nowMs += deltaMs;
            purgeExpired();
        }

        private void purgeExpired() {
            Iterator<Map.Entry<String, Long>> it = expireAtMs.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Long> e = it.next();
                if (e.getValue() <= nowMs) {
                    String key = e.getKey();
                    strings.remove(key);
                    hashes.remove(key);
                    zsets.remove(key);
                    ttls.remove(key);
                    it.remove();
                }
            }
        }

        LuaValue eval(String scriptName, List<String> keys, String... argv) {
            purgeExpired();
            Globals globals = JsePlatform.standardGlobals();
            LuaTable keysTbl = new LuaTable();
            for (int i = 0; i < keys.size(); i++) {
                keysTbl.set(i + 1, LuaValue.valueOf(keys.get(i)));
            }
            LuaTable argvTbl = new LuaTable();
            for (int i = 0; i < argv.length; i++) {
                argvTbl.set(i + 1, LuaValue.valueOf(argv[i]));
            }
            globals.set("KEYS", keysTbl);
            globals.set("ARGV", argvTbl);

            LuaTable redisTbl = new LuaTable();
            redisTbl.set("call", new VarArgFunction() {
                @Override
                public Varargs invoke(Varargs args) {
                    return handleRedisCall(args);
                }
            });
            globals.set("redis", redisTbl);
            // Replace LuaJ's incomplete string.format with standard C-Lua "%.0f"/"%.6f" compatible formatter
            LuaTable strTbl = globals.get("string").checktable();
            strTbl.set("format", new VarArgFunction() {
                @Override
                public Varargs invoke(Varargs args) {
                    String fmt = args.checkjstring(1);
                    Object[] vals = new Object[Math.max(0, args.narg() - 1)];
                    for (int i = 2; i <= args.narg(); i++) {
                        LuaValue v = args.arg(i);
                        vals[i - 2] = v.isnumber() ? v.todouble() : v.tojstring();
                    }
                    return LuaValue.valueOf(String.format(java.util.Locale.ROOT, fmt, vals));
                }
            });

            String script = loadLua(scriptName);
            return globals.load(script, scriptName).call();
        }

        private LuaValue handleRedisCall(Varargs args) {
            purgeExpired();
            String cmd = args.arg(1).tojstring().toUpperCase();
            switch (cmd) {
                case "TIME" -> {
                    LuaTable res = new LuaTable();
                    res.set(1, LuaValue.valueOf(String.valueOf(nowMs / 1000L)));
                    res.set(2, LuaValue.valueOf(String.valueOf((nowMs % 1000L) * 1000L)));
                    return res;
                }
                case "GET" -> {
                    String val = strings.get(args.arg(2).tojstring());
                    return val == null ? LuaValue.FALSE : LuaValue.valueOf(val);
                }
                case "SET" -> {
                    String key = args.arg(2).tojstring();
                    String val = args.arg(3).tojstring();
                    boolean nx = false;
                    Long px = null;
                    for (int i = 4; i <= args.narg(); i++) {
                        String opt = args.arg(i).tojstring().toUpperCase();
                        if ("NX".equals(opt)) {
                            nx = true;
                        } else if ("PX".equals(opt) && i + 1 <= args.narg()) {
                            px = args.arg(++i).tolong();
                        }
                    }
                    if (nx && (strings.containsKey(key) || hashes.containsKey(key) || zsets.containsKey(key))) {
                        return LuaValue.FALSE;
                    }
                    strings.put(key, val);
                    if (px != null) {
                        expireAtMs.put(key, nowMs + px);
                        ttls.put(key, px);
                    }
                    return LuaValue.valueOf("OK");
                }
                case "DEL" -> {
                    String key = args.arg(2).tojstring();
                    boolean removed = strings.remove(key) != null
                            || hashes.remove(key) != null
                            || zsets.remove(key) != null;
                    expireAtMs.remove(key);
                    ttls.remove(key);
                    return LuaValue.valueOf(removed ? 1 : 0);
                }
                case "EXISTS" -> {
                    String key = args.arg(2).tojstring();
                    boolean exists = strings.containsKey(key) || hashes.containsKey(key) || zsets.containsKey(key);
                    return LuaValue.valueOf(exists ? 1 : 0);
                }
                case "EXPIRE" -> {
                    String key = args.arg(2).tojstring();
                    long sec = args.arg(3).tolong();
                    expireAtMs.put(key, nowMs + sec * 1000L);
                    ttls.put(key, sec * 1000L);
                    return LuaValue.valueOf(1);
                }
                case "PEXPIRE" -> {
                    String key = args.arg(2).tojstring();
                    long ms = args.arg(3).tolong();
                    expireAtMs.put(key, nowMs + ms);
                    ttls.put(key, ms);
                    return LuaValue.valueOf(1);
                }
                case "PERSIST" -> {
                    String key = args.arg(2).tojstring();
                    expireAtMs.remove(key);
                    ttls.put(key, -1L);
                    return LuaValue.valueOf(1);
                }
                case "HGET" -> {
                    Map<String, String> h = hashes.get(args.arg(2).tojstring());
                    if (h == null) {
                        return LuaValue.FALSE;
                    }
                    String v = h.get(args.arg(3).tojstring());
                    return v == null ? LuaValue.FALSE : LuaValue.valueOf(v);
                }
                case "HMGET" -> {
                    Map<String, String> h = hashes.get(args.arg(2).tojstring());
                    LuaTable res = new LuaTable();
                    for (int i = 3; i <= args.narg(); i++) {
                        String v = h == null ? null : h.get(args.arg(i).tojstring());
                        res.set(i - 2, v == null ? LuaValue.FALSE : LuaValue.valueOf(v));
                    }
                    return res;
                }
                case "HSET", "HMSET" -> {
                    Map<String, String> h = hashes.computeIfAbsent(args.arg(2).tojstring(), k -> new HashMap<>());
                    for (int i = 3; i + 1 <= args.narg(); i += 2) {
                        h.put(args.arg(i).tojstring(), args.arg(i + 1).tojstring());
                    }
                    return LuaValue.valueOf(1);
                }
                case "HINCRBY" -> {
                    Map<String, String> h = hashes.computeIfAbsent(args.arg(2).tojstring(), k -> new HashMap<>());
                    String field = args.arg(3).tojstring();
                    long delta = args.arg(4).tolong();
                    long cur = Long.parseLong(h.getOrDefault(field, "0"));
                    long next = cur + delta;
                    h.put(field, String.valueOf(next));
                    return LuaValue.valueOf(next);
                }
                case "ZADD" -> {
                    String key = args.arg(2).tojstring();
                    Map<String, Double> z = zsets.computeIfAbsent(key, k -> new HashMap<>());
                    int idx = 3;
                    boolean xx = false;
                    boolean ch = false;
                    while (idx <= args.narg()) {
                        String token = args.arg(idx).tojstring().toUpperCase();
                        if ("XX".equals(token)) {
                            xx = true;
                            idx++;
                        } else if ("CH".equals(token)) {
                            ch = true;
                            idx++;
                        } else {
                            break;
                        }
                    }
                    double score = args.arg(idx).todouble();
                    String member = args.arg(idx + 1).tojstring();
                    boolean existed = z.containsKey(member);
                    if (xx && !existed) {
                        return LuaValue.valueOf(0);
                    }
                    Double prev = z.put(member, score);
                    if (!existed) {
                        return LuaValue.valueOf(1);
                    }
                    return LuaValue.valueOf(ch && (prev == null || Double.compare(prev, score) != 0) ? 1 : 0);
                }
                case "ZREM" -> {
                    Map<String, Double> z = zsets.get(args.arg(2).tojstring());
                    if (z == null) {
                        return LuaValue.valueOf(0);
                    }
                    return LuaValue.valueOf(z.remove(args.arg(3).tojstring()) != null ? 1 : 0);
                }
                case "ZCARD" -> {
                    Map<String, Double> z = zsets.get(args.arg(2).tojstring());
                    return LuaValue.valueOf(z == null ? 0 : z.size());
                }
                case "ZREMRANGEBYSCORE" -> {
                    Map<String, Double> z = zsets.get(args.arg(2).tojstring());
                    if (z == null) {
                        return LuaValue.valueOf(0);
                    }
                    double min = "-inf".equalsIgnoreCase(args.arg(3).tojstring())
                            ? Double.NEGATIVE_INFINITY : args.arg(3).todouble();
                    double max = "+inf".equalsIgnoreCase(args.arg(4).tojstring())
                            ? Double.POSITIVE_INFINITY : args.arg(4).todouble();
                    int removed = 0;
                    Iterator<Map.Entry<String, Double>> it = z.entrySet().iterator();
                    while (it.hasNext()) {
                        double sc = it.next().getValue();
                        if (sc >= min && sc <= max) {
                            it.remove();
                            removed++;
                        }
                    }
                    return LuaValue.valueOf(removed);
                }
                default -> throw new UnsupportedOperationException("Unsupported fake redis command: " + cmd);
            }
        }

        private static String loadLua(String name) {
            try (InputStream in = FakeRedisLuaHarness.class.getClassLoader().getResourceAsStream("lua/" + name)) {
                if (in == null) {
                    throw new IllegalStateException("Missing lua/" + name);
                }
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }
}
