package com.shoebill.supplier.internal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.supplier.dto.SupplierSettlementCommand;
import com.shoebill.supplier.dto.SupplierSettlementResult;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.ProviderMapper;
import com.shoebill.supplier.internal.mapper.SupplierBalanceLedgerMapper;
import com.shoebill.supplier.internal.mapper.entity.ProviderRow;
import com.shoebill.supplier.internal.mapper.entity.SupplierBalanceLedgerRow;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import org.redisson.api.RMap;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 供应商实时余额预留与结算服务：
 * - Redis 原子脚本 `supplier_balance_ops.lua` 负责预留、释放、结算、超额保护与 changelog 原子写入；
 * - 后台按 `balanceScopeCode` 有序发送 RocketMQ (`topic_supplier_ledger/tag_settle`)；
 * - 消费者按 `settlementKey` 幂等落库 `supplier_balance_ledger` 并单调更新 `providers.balance_usd`。
 */
@Component
public class SupplierBalanceService implements SmartInitializingSingleton, SmartLifecycle, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SupplierBalanceService.class);
    private static final BigDecimal MILLION = new BigDecimal("1000000");
    private static final String CHANGELOG_HASH_KEY = "shoebill:supplier:changelog";

    private final RedissonClient redissonClient;
    private final ProviderMapper providerMapper;
    private final ProviderKeyMapper providerKeyMapper;
    private final SupplierBalanceLedgerMapper ledgerMapper;
    private final ShoebillProperties properties;
    private final ObjectMapper objectMapper;
    private final String luaBody;

    private volatile String luaSha;
    private volatile Producer ledgerProducer;
    private volatile PushConsumer ledgerConsumer;
    private volatile boolean running;

    public SupplierBalanceService(
            RedissonClient redissonClient,
            ProviderMapper providerMapper,
            ProviderKeyMapper providerKeyMapper,
            SupplierBalanceLedgerMapper ledgerMapper,
            ShoebillProperties properties,
            ObjectMapper objectMapper
    ) {
        this.redissonClient = redissonClient;
        this.providerMapper = providerMapper;
        this.providerKeyMapper = providerKeyMapper;
        this.ledgerMapper = ledgerMapper;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.luaBody = loadLua("lua/supplier_balance_ops.lua");
    }

    @Override
    public void afterSingletonsInstantiated() {
        try {
            this.luaSha = redissonClient.getScript(StringCodec.INSTANCE).scriptLoad(luaBody);
        } catch (Exception ex) {
            log.warn("Preloading supplier_balance_ops.lua deferred: {}", ex.getMessage());
        }
    }

    @Override
    public void start() {
        if (running) {
            return;
        }
        ShoebillProperties.Rocketmq mq = properties.rocketmq();
        ShoebillProperties.Supplier sp = properties.supplier();
        if (mq == null || mq.endpoints() == null || mq.endpoints().isBlank() || sp == null) {
            running = true;
            return;
        }
        try {
            ClientServiceProvider clientProvider = ClientServiceProvider.loadService();
            ClientConfigurationBuilder cfgBuilder = ClientConfiguration.newBuilder()
                    .setEndpoints(mq.endpoints())
                    .enableSsl(mq.enableSsl());
            if (mq.accessKey() != null && !mq.accessKey().isBlank()) {
                cfgBuilder.setCredentialProvider(new StaticSessionCredentialsProvider(
                        mq.accessKey(), mq.secretKey() == null ? "" : mq.secretKey()));
            }
            ClientConfiguration cfg = cfgBuilder.build();
            this.ledgerProducer = clientProvider.newProducerBuilder()
                    .setClientConfiguration(cfg)
                    .setTopics(sp.ledgerTopic())
                    .build();
            this.ledgerConsumer = clientProvider.newPushConsumerBuilder()
                    .setClientConfiguration(cfg)
                    .setConsumerGroup(sp.ledgerConsumerGroup())
                    .setSubscriptionExpressions(Map.of(
                            sp.ledgerTopic(),
                            new FilterExpression(sp.ledgerTag(), FilterExpressionType.TAG)
                    ))
                    .setConsumptionThreadCount(4)
                    .setEnableFifoConsumeAccelerator(false)
                    .setMessageListener(this::onLedgerMessage)
                    .build();
            this.running = true;
            log.info("Started supplier ledger RocketMQ producer/consumer on topic={}, group={}",
                    sp.ledgerTopic(), sp.ledgerConsumerGroup());
        } catch (Exception ex) {
            log.warn("Supplier ledger RocketMQ startup skipped/unavailable (changelog will retry): {}", ex.getMessage());
        }
    }

    public BalanceOpResult reserve(
            ProviderRecord provider,
            String balanceScopeCode,
            String reservationId,
            BigDecimal estimatedApiCostUsd
    ) {
        long initMicro = toInitMicro(provider);
        long amountMicro = usdToMicro(estimatedApiCostUsd);
        long ttlSec = retentionSeconds();
        List<Object> res = evalLua(
                List.of(balKey(balanceScopeCode), resKey(reservationId), "", CHANGELOG_HASH_KEY),
                "reserve",
                String.valueOf(initMicro),
                String.valueOf(amountMicro),
                "",
                "",
                String.valueOf(ttlSec)
        );
        return parseResult(res, "");
    }

    public BalanceOpResult check(ProviderRecord provider, String balanceScopeCode, BigDecimal estimatedApiCostUsd) {
        long initMicro = toInitMicro(provider);
        long amountMicro = usdToMicro(estimatedApiCostUsd);
        long ttlSec = retentionSeconds();
        List<Object> res = evalLua(
                List.of(balKey(balanceScopeCode), "", "", CHANGELOG_HASH_KEY),
                "check",
                String.valueOf(initMicro),
                String.valueOf(amountMicro),
                "",
                "",
                String.valueOf(ttlSec)
        );
        return parseResult(res, "");
    }

    public void releaseReservation(String balanceScopeCode, String reservationId) {
        if (reservationId == null || reservationId.isBlank() || balanceScopeCode == null || balanceScopeCode.isBlank()) {
            return;
        }
        evalLua(
                List.of(balKey(balanceScopeCode), resKey(reservationId), "", CHANGELOG_HASH_KEY),
                "release",
                "-1",
                "0",
                "",
                "",
                String.valueOf(retentionSeconds())
        );
    }

    public SupplierSettlementResult settleApiBalance(ProviderRecord provider, SupplierSettlementCommand cmd) {
        long initMicro = toInitMicro(provider);
        long actualMicro = usdToMicro(cmd.apiCostUsd());
        long ttlSec = retentionSeconds();
        String metaPrefix = buildChangelogMetaPrefix(
                cmd.settlementKey(),
                cmd.requestId(),
                cmd.attemptId(),
                cmd.supplierId(),
                cmd.accountId(),
                cmd.balanceScopeCode(),
                "API_SETTLE",
                cmd.apiCostUsd(),
                cmd.userCostUsd(),
                "API_KEY settlement"
        );
        String rKey = (cmd.reservationId() == null || cmd.reservationId().isBlank()) ? "" : resKey(cmd.reservationId());
        List<Object> res = evalLua(
                List.of(balKey(cmd.balanceScopeCode()), rKey, settleKey(cmd.settlementKey()), CHANGELOG_HASH_KEY),
                "settle",
                String.valueOf(initMicro),
                String.valueOf(actualMicro),
                cmd.settlementKey(),
                metaPrefix,
                String.valueOf(ttlSec)
        );
        BalanceOpResult op = parseResult(res, cmd.settlementKey());
        if (!op.ok() && op.statusCode() == 9) {
            throw new IllegalStateException("Conflicting supplier settlement amount for key=" + cmd.settlementKey());
        }
        flushChangelogQuietly();
        String status = op.overageMicro() > 0L ? "OVERAGE_RECORDED" : "SETTLED";
        return new SupplierSettlementResult(
                status,
                cmd.settlementKey(),
                microToUsd(actualMicro).negate(),
                op.balanceMicro() < 0L ? null : microToUsd(op.balanceMicro()),
                microToUsd(op.overageMicro()),
                op.paused(),
                op.seq(),
                op.statusCode() == 2
        );
    }

    public SupplierSettlementResult recordSubscriptionUsage(SupplierSettlementCommand cmd) {
        long ttlSec = retentionSeconds();
        String metaPrefix = buildChangelogMetaPrefix(
                cmd.settlementKey(),
                cmd.requestId(),
                cmd.attemptId(),
                cmd.supplierId(),
                cmd.accountId(),
                cmd.balanceScopeCode(),
                "SUBSCRIPTION_USAGE",
                cmd.apiCostUsd(),
                cmd.userCostUsd(),
                "Subscription OAuth account local usage"
        );
        long userCostMicro = usdToMicro(cmd.userCostUsd());
        List<Object> res = evalLua(
                List.of(balKey(cmd.balanceScopeCode()), "", settleKey(cmd.settlementKey()), CHANGELOG_HASH_KEY),
                "sub_usage",
                "-1",
                String.valueOf(userCostMicro),
                cmd.settlementKey(),
                metaPrefix,
                String.valueOf(ttlSec)
        );
        BalanceOpResult op = parseResult(res, cmd.settlementKey());
        if (!op.ok() && op.statusCode() == 9) {
            throw new IllegalStateException("Conflicting subscription settlement amount for key=" + cmd.settlementKey());
        }
        flushChangelogQuietly();
        return new SupplierSettlementResult(
                "SUBSCRIPTION_RECORDED",
                cmd.settlementKey(),
                BigDecimal.ZERO.setScale(6),
                null,
                BigDecimal.ZERO.setScale(6),
                false,
                op.seq(),
                op.statusCode() == 2
        );
    }

    public BalanceOpResult topup(long providerId, String balanceScopeCode, BigDecimal amountUsd, String remark) {
        String settlementKey = "topup_" + CodeGenerator.newUuid();
        long amountMicro = usdToMicro(amountUsd);
        String metaPrefix = buildChangelogMetaPrefix(
                settlementKey, null, null, providerId, null, balanceScopeCode,
                "TOPUP", BigDecimal.ZERO.setScale(6), BigDecimal.ZERO.setScale(6),
                remark == null ? "Admin balance topup" : remark
        );
        List<Object> res = evalLua(
                List.of(balKey(balanceScopeCode), "", settleKey(settlementKey), CHANGELOG_HASH_KEY),
                "topup",
                "0",
                String.valueOf(amountMicro),
                settlementKey,
                metaPrefix,
                String.valueOf(retentionSeconds())
        );
        flushChangelogQuietly();
        return parseResult(res, settlementKey);
    }

    public BalanceOpResult setBalance(long providerId, String balanceScopeCode, BigDecimal balanceUsdOrNull) {
        long targetMicro = balanceUsdOrNull == null ? -1L : usdToMicro(balanceUsdOrNull);
        String settlementKey = "setbal_" + CodeGenerator.newUuid();
        String metaPrefix = buildChangelogMetaPrefix(
                settlementKey, null, null, providerId, null, balanceScopeCode,
                "RESET", BigDecimal.ZERO.setScale(6), BigDecimal.ZERO.setScale(6),
                "Admin set balance"
        );
        List<Object> res = evalLua(
                List.of(balKey(balanceScopeCode), "", "", CHANGELOG_HASH_KEY),
                "set_balance",
                String.valueOf(targetMicro),
                "0",
                settlementKey,
                metaPrefix,
                String.valueOf(retentionSeconds())
        );
        flushChangelogQuietly();
        return parseResult(res, settlementKey);
    }

    public void flushChangelogQuietly() {
        Producer producer = this.ledgerProducer;
        if (producer == null) {
            return;
        }
        try {
            RMap<String, String> changelog = redissonClient.getMap(CHANGELOG_HASH_KEY, StringCodec.INSTANCE);
            Map<String, String> entries = changelog.readAllMap();
            if (entries == null || entries.isEmpty()) {
                return;
            }
            ClientServiceProvider csp = ClientServiceProvider.loadService();
            ShoebillProperties.Supplier sp = properties.supplier();
            long retentionMs = retentionSeconds() * 1000L;
            long nowMs = System.currentTimeMillis();
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                String key = entry.getKey();
                String json = entry.getValue();
                try {
                    JsonNode node = objectMapper.readTree(json);
                    long tsMs = node.path("tsMs").asLong(nowMs);
                    String scopeCode = node.path("balanceScopeCode").asText("default");
                    Message msg = csp.newMessageBuilder()
                            .setTopic(sp.ledgerTopic())
                            .setTag(sp.ledgerTag())
                            .setMessageGroup(scopeCode)
                            .setKeys(key)
                            .setBody(json.getBytes(StandardCharsets.UTF_8))
                            .build();
                    producer.send(msg);
                    changelog.remove(key);
                    if (nowMs - tsMs > retentionMs) {
                        log.warn("Flushed aged supplier changelog key={} ageMs={}", key, (nowMs - tsMs));
                    }
                } catch (Exception sendEx) {
                    log.warn("Deferred supplier changelog key={}: {}", key, sendEx.getMessage());
                }
            }
        } catch (Exception ex) {
            log.warn("Supplier changelog flush iteration failed: {}", ex.getMessage());
        }
    }

    /**
     * 定时校对 Redis 与持久账本：若库中记录了有限余额但 Redis 键丢失且无法确认完整性，暂停该主体新预留避免超卖。
     */
    public void reconcileBalances(List<ProviderRow> providers) {
        if (providers == null) {
            return;
        }
        for (ProviderRow p : providers) {
            if (!BillingMode.PAY_AS_YOU_GO.equals(BillingMode.fromRaw(p.getBillingMode())) || p.getBalanceUsd() == null) {
                continue;
            }
            String scopeCode = p.getBalanceScopeCode();
            try {
                RMap<String, String> balMap = redissonClient.getMap(balKey(scopeCode), StringCodec.INSTANCE);
                if (!balMap.isExists()) {
                    if (p.getBalanceSeq() != null && p.getBalanceSeq() > 0L) {
                        log.error("Redis balance state missing for scope={} (dbSeq={}); pausing new reservations until verified",
                                scopeCode, p.getBalanceSeq());
                        evalLua(
                                List.of(balKey(scopeCode), "", "", CHANGELOG_HASH_KEY),
                                "init",
                                String.valueOf(usdToMicro(p.getBalanceUsd())),
                                "0", "", "", String.valueOf(retentionSeconds())
                        );
                        redissonClient.getMap(balKey(scopeCode), StringCodec.INSTANCE).put("paused", "1");
                    } else {
                        evalLua(
                                List.of(balKey(scopeCode), "", "", CHANGELOG_HASH_KEY),
                                "init",
                                String.valueOf(usdToMicro(p.getBalanceUsd())),
                                "0", "", "", String.valueOf(retentionSeconds())
                        );
                    }
                }
            } catch (Exception ex) {
                log.warn("Failed reconciling balance state for provider={} scope={}", p.getId(), scopeCode, ex);
            }
        }
    }

    public BalanceSnapshot readRedisBalanceSnapshot(ProviderRecord provider) {
        if (provider == null) {
            return new BalanceSnapshot(null, BigDecimal.ZERO.setScale(6), BigDecimal.ZERO.setScale(6), false, 0L);
        }
        try {
            RMap<String, String> map = redissonClient.getMap(balKey(provider.balanceScopeCode()), StringCodec.INSTANCE);
            if (!map.isExists()) {
                return new BalanceSnapshot(provider.balanceUsd(), BigDecimal.ZERO.setScale(6),
                        provider.overageUsd(), provider.balancePaused(), provider.balanceSeq());
            }
            Map<String, String> f = map.getAll(Set.of("balance_micro", "reserved_micro", "overage_micro", "paused", "seq"));
            long balMicro = parseLong(f.get("balance_micro"), -1L);
            long resMicro = parseLong(f.get("reserved_micro"), 0L);
            long overMicro = parseLong(f.get("overage_micro"), 0L);
            boolean paused = parseLong(f.get("paused"), 0L) == 1L;
            long seq = parseLong(f.get("seq"), provider.balanceSeq());
            return new BalanceSnapshot(
                    balMicro < 0L ? null : microToUsd(balMicro),
                    microToUsd(resMicro),
                    microToUsd(overMicro),
                    paused,
                    seq
            );
        } catch (Exception ex) {
            return new BalanceSnapshot(provider.balanceUsd(), BigDecimal.ZERO.setScale(6),
                    provider.overageUsd(), provider.balancePaused(), provider.balanceSeq());
        }
    }

    ConsumeResult onLedgerMessage(MessageView view) {
        try {
            byte[] bytes = new byte[view.getBody().remaining()];
            view.getBody().duplicate().get(bytes);
            processLedgerJson(new String(bytes, StandardCharsets.UTF_8));
            return ConsumeResult.SUCCESS;
        } catch (Exception ex) {
            log.error("Failed processing supplier ledger message {}", view.getMessageId(), ex);
            return ConsumeResult.FAILURE;
        }
    }

    /**
     * 幂等落库供应商账本与单调余额快照（供 MQ 消费者及核心单测直接调用）。
     */
    public void processLedgerJson(String json) throws Exception {
        JsonNode root = objectMapper.readTree(json);
        String settlementKey = root.path("settlementKey").asText("");
        if (settlementKey.isBlank()) {
            return;
        }
        long providerId = root.path("providerId").asLong(0L);
        long accountId = root.path("accountId").asLong(0L);
        String scopeCode = root.path("balanceScopeCode").asText("");
        String ledgerType = root.path("ledgerType").asText("API_SETTLE");
        long deltaMicro = root.path("deltaMicro").asLong(0L);
        long balAfterMicro = root.path("balanceAfterMicro").asLong(-1L);
        long overageMicro = root.path("overageMicro").asLong(0L);
        long seq = root.path("ledgerSeq").asLong(0L);
        BigDecimal apiCostUsd = new BigDecimal(root.path("apiCostUsd").asText("0.000000"));
        BigDecimal userCostUsd = new BigDecimal(root.path("userCostUsd").asText("0.000000"));

        SupplierBalanceLedgerRow row = new SupplierBalanceLedgerRow();
        row.setSettlementKey(settlementKey);
        row.setRequestId(textOrNull(root, "requestId"));
        row.setAttemptId(textOrNull(root, "attemptId"));
        row.setProviderId(providerId);
        row.setAccountId(accountId > 0L ? accountId : null);
        row.setBalanceScopeCode(scopeCode);
        row.setLedgerType(ledgerType);
        row.setDeltaUsd(microToUsdSigned(deltaMicro));
        row.setApiCostUsd(apiCostUsd);
        row.setUserCostUsd(userCostUsd);
        row.setBalanceAfterUsd(balAfterMicro < 0L ? null : microToUsd(balAfterMicro));
        row.setOverageUsd(microToUsd(overageMicro));
        row.setLedgerSeq(seq);
        row.setRemark(root.path("remark").asText(""));

        int inserted = ledgerMapper.insertIgnore(row);
        if ("SUBSCRIPTION_USAGE".equals(ledgerType)) {
            if (inserted > 0 && accountId > 0L && userCostUsd.compareTo(BigDecimal.ZERO) > 0) {
                providerKeyMapper.addLocalSpentUsd(accountId, userCostUsd);
            }
            return;
        }
        if (providerId > 0L && seq > 0L) {
            BigDecimal balAfter = balAfterMicro < 0L ? null : microToUsd(balAfterMicro);
            providerMapper.updateBalanceSnapshot(
                    providerId,
                    balAfter,
                    microToUsd(overageMicro),
                    seq,
                    overageMicro > 0L ? 1 : 0
            );
        }
    }

    private List<Object> evalLua(List<Object> keys, Object... args) {
        RScript scriptApi = redissonClient.getScript(StringCodec.INSTANCE);
        String sha = this.luaSha;
        if (sha == null || sha.isBlank()) {
            sha = scriptApi.scriptLoad(luaBody);
            this.luaSha = sha;
        }
        try {
            return scriptApi.evalSha(RScript.Mode.READ_WRITE, sha, RScript.ReturnType.MULTI, keys, args);
        } catch (RuntimeException ex) {
            if (!isNoscript(ex)) {
                throw ex;
            }
            List<Object> res = scriptApi.eval(RScript.Mode.READ_WRITE, luaBody, RScript.ReturnType.MULTI, keys, args);
            try {
                this.luaSha = scriptApi.scriptLoad(luaBody);
            } catch (Exception ignored) {
                this.luaSha = null;
            }
            return res;
        }
    }

    private String buildChangelogMetaPrefix(
            String settlementKey,
            String requestId,
            String attemptId,
            long providerId,
            Long accountId,
            String scopeCode,
            String ledgerType,
            BigDecimal apiCostUsd,
            BigDecimal userCostUsd,
            String remark
    ) {
        try {
            Map<String, Object> meta = new java.util.LinkedHashMap<>();
            meta.put("settlementKey", settlementKey);
            if (requestId != null) meta.put("requestId", requestId);
            if (attemptId != null) meta.put("attemptId", attemptId);
            meta.put("providerId", providerId);
            if (accountId != null) meta.put("accountId", accountId);
            meta.put("balanceScopeCode", scopeCode);
            meta.put("ledgerType", ledgerType);
            meta.put("apiCostUsd", apiCostUsd.setScale(6, RoundingMode.CEILING).toPlainString());
            meta.put("userCostUsd", userCostUsd.setScale(6, RoundingMode.CEILING).toPlainString());
            meta.put("remark", remark);
            String full = objectMapper.writeValueAsString(meta);
            return full.substring(0, full.length() - 1);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed building supplier changelog metadata", ex);
        }
    }

    private static long toInitMicro(ProviderRecord provider) {
        if (provider == null || provider.billingMode() == BillingMode.SUBSCRIPTION || provider.balanceUsd() == null) {
            return -1L;
        }
        return usdToMicro(provider.balanceUsd());
    }

    private long retentionSeconds() {
        int days = properties.supplier() == null ? 7 : Math.max(1, properties.supplier().balanceChangelogRetentionDays());
        return days * 86_400L;
    }

    static long usdToMicro(BigDecimal usd) {
        if (usd == null || usd.compareTo(BigDecimal.ZERO) <= 0) {
            return 0L;
        }
        return usd.multiply(MILLION).setScale(0, RoundingMode.CEILING).longValue();
    }

    static BigDecimal microToUsd(long micro) {
        if (micro <= 0L) {
            return BigDecimal.ZERO.setScale(6);
        }
        return BigDecimal.valueOf(micro).divide(MILLION, 6, RoundingMode.HALF_UP);
    }

    private static BigDecimal microToUsdSigned(long micro) {
        return BigDecimal.valueOf(micro).divide(MILLION, 6, RoundingMode.HALF_UP);
    }

    private static BalanceOpResult parseResult(List<Object> res, String key) {
        boolean ok = toLong(res, 0, 0L) == 1L;
        long balMicro = toLong(res, 1, -1L);
        long resMicro = toLong(res, 2, 0L);
        long availMicro = toLong(res, 3, -1L);
        long overMicro = toLong(res, 4, 0L);
        boolean paused = toLong(res, 5, 0L) == 1L;
        long seq = toLong(res, 6, 0L);
        int code = (int) toLong(res, 7, 1L);
        return new BalanceOpResult(ok, balMicro, resMicro, availMicro, overMicro, paused, seq, code, key);
    }

    private static long toLong(List<Object> list, int idx, long fallback) {
        if (list == null || idx >= list.size() || list.get(idx) == null) {
            return fallback;
        }
        return Long.parseLong(String.valueOf(list.get(idx)));
    }

    private static long parseLong(String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static String textOrNull(JsonNode root, String field) {
        JsonNode n = root.get(field);
        return (n == null || n.isNull() || n.asText().isBlank()) ? null : n.asText();
    }

    private static boolean isNoscript(Throwable ex) {
        Throwable cur = ex;
        int depth = 0;
        while (cur != null && depth < 12) {
            if (cur.getMessage() != null && cur.getMessage().contains("NOSCRIPT")) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    private static String balKey(String scopeCode) {
        return "shoebill:supplier:bal:" + scopeCode;
    }

    private static String resKey(String reservationId) {
        return "shoebill:supplier:res:" + reservationId;
    }

    private static String settleKey(String settlementKey) {
        return "shoebill:supplier:settle:" + settlementKey;
    }

    private static String loadLua(String path) {
        try (InputStream in = SupplierBalanceService.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Missing Lua script: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed loading Lua script: " + path, ex);
        }
    }

    @Override
    public void stop() {
        running = false;
        if (ledgerConsumer != null) {
            try { ledgerConsumer.close(); } catch (Exception ignored) {}
        }
        if (ledgerProducer != null) {
            try { ledgerProducer.close(); } catch (Exception ignored) {}
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE + 600;
    }

    @Override
    public void destroy() {
        stop();
    }

    public record BalanceOpResult(
            boolean ok,
            long balanceMicro,
            long reservedMicro,
            long availableMicro,
            long overageMicro,
            boolean paused,
            long seq,
            int statusCode,
            String settlementKey
    ) {}

    public record BalanceSnapshot(
            BigDecimal balanceUsd,
            BigDecimal reservedUsd,
            BigDecimal overageUsd,
            boolean paused,
            long seq
    ) {}
}
