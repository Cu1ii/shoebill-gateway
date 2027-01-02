package com.shoebill.supplier.internal.refresh;

import com.alibaba.cola.extension.BizScenario;
import com.alibaba.cola.extension.ExtensionExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.BizException;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.CredentialStatus;
import com.shoebill.supplier.internal.crypto.CredentialCipher;
import com.shoebill.supplier.internal.extension.CredentialAuthExtPt;
import com.shoebill.supplier.internal.extension.CredentialExpiryGuard;
import com.shoebill.supplier.internal.extension.ExtensionModels.OAuthTokenResult;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.entity.ProviderKeyRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import com.shoebill.supplier.internal.service.SupplierReadRepository;
import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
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
import org.redisson.api.RBucket;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Service;

/**
 * OAuth 凭证按需刷新服务：单个 RocketMQ DELAY Topic、Redis 去重、Redisson 锁与 MySQL 乐观锁。
 * 推理请求永不等待刷新；刷新成功仅更新凭证维度，绝不解除人工停用、冷却或权益耗尽。
 */
@Service
public class CredentialRefreshService implements CredentialExpiryGuard, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(CredentialRefreshService.class);
    private static final String DEDUP_PREFIX = "shoebill:cred:refresh:dedup:";
    private static final String LOCK_PREFIX = "shoebill:lock:credential:";

    private final ShoebillProperties properties;
    private final RedissonClient redissonClient;
    private final UpstreamCredentialMapper credentialMapper;
    private final ProviderKeyMapper providerKeyMapper;
    private final SupplierReadRepository readRepository;
    private final CredentialCipher credentialCipher;
    private final ExtensionExecutor extensionExecutor;
    private final CredentialRefreshMetrics metrics;
    private final ObjectMapper objectMapper;

    private volatile Producer producer;
    private volatile PushConsumer consumer;
    private volatile boolean running;

    public CredentialRefreshService(
            ShoebillProperties properties,
            RedissonClient redissonClient,
            UpstreamCredentialMapper credentialMapper,
            ProviderKeyMapper providerKeyMapper,
            SupplierReadRepository readRepository,
            CredentialCipher credentialCipher,
            ExtensionExecutor extensionExecutor,
            CredentialRefreshMetrics metrics,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.redissonClient = redissonClient;
        this.credentialMapper = credentialMapper;
        this.providerKeyMapper = providerKeyMapper;
        this.readRepository = readRepository;
        this.credentialCipher = credentialCipher;
        this.extensionExecutor = extensionExecutor;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    @Override
    public void start() {
        if (running) {
            return;
        }
        ShoebillProperties.Rocketmq mq = properties.rocketmq();
        ShoebillProperties.Oauth oauth = properties.oauth();
        if (mq == null || mq.endpoints() == null || mq.endpoints().isBlank() || oauth == null) {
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
            this.producer = clientProvider.newProducerBuilder()
                    .setClientConfiguration(cfg)
                    .setTopics(oauth.refreshTopic())
                    .build();
            this.consumer = clientProvider.newPushConsumerBuilder()
                    .setClientConfiguration(cfg)
                    .setConsumerGroup(oauth.refreshConsumerGroup())
                    .setSubscriptionExpressions(Map.of(
                            oauth.refreshTopic(),
                            new FilterExpression(oauth.refreshTag(), FilterExpressionType.TAG)
                    ))
                    .setConsumptionThreadCount(4)
                    .setEnableFifoConsumeAccelerator(false)
                    .setMessageListener(this::onMessage)
                    .build();
            log.info("Started credential refresh RocketMQ producer/consumer on topic={}, group={}",
                    oauth.refreshTopic(), oauth.refreshConsumerGroup());
        } catch (Exception ex) {
            log.warn("Credential refresh RocketMQ deferred until broker available: {}", ex.getMessage());
        }
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        try {
            if (consumer != null) consumer.close();
        } catch (Exception ignored) {
        }
        try {
            if (producer != null) producer.close();
        } catch (Exception ignored) {
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean checkBeforeInvoke(AccountRecord account, CredentialMaterial credential) {
        if (account != null) {
            metrics.recordAccountLastUsed(account.accountCode(), System.currentTimeMillis() / 1000L);
        }
        if (credential == null || credential.authType() != AuthType.OAUTH || credential.expiresTime() == null) {
            return true;
        }
        long remainingSec = Duration.between(TimeFormats.now(), credential.expiresTime()).getSeconds();
        ShoebillProperties.Oauth oauth = oauthConfig();
        if (remainingSec > oauth.refreshLeadSeconds()) {
            return true;
        }
        if (remainingSec < oauth.minUsableSeconds()) {
            tryScheduleDeduped(credential.credentialCode(), credential.version(),
                    CredentialRefreshRequested.TRIGGER_AUTO, 0L, null);
            return false;
        }
        long delaySec = computeDelaySeconds(remainingSec, oauth.refreshSafetySeconds(), parseDelayLevels(oauth.delayLevelsSeconds()));
        tryScheduleDeduped(credential.credentialCode(), credential.version(),
                CredentialRefreshRequested.TRIGGER_AUTO, delaySec, null);
        return true;
    }

    public ManualRefreshResp triggerManualRefresh(String accountCode, String operator) {
        if (accountCode == null || accountCode.isBlank()) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "accountCode 不能为空");
        }
        UpstreamCredentialRow cred = credentialMapper.selectActiveByAccountCode(accountCode.trim());
        if (cred == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "账号无有效凭证");
        }
        if (AuthType.fromRaw(cred.getAuthType()) != AuthType.OAUTH) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "仅 OAuth 凭证支持刷新");
        }
        CredentialRefreshRequested task = new CredentialRefreshRequested(
                CodeGenerator.newCode("crf"),
                cred.getCredentialCode(),
                cred.getVersion() == null ? 1L : cred.getVersion(),
                CredentialRefreshRequested.TRIGGER_MANUAL,
                0,
                System.currentTimeMillis(),
                operator == null ? "admin" : operator
        );
        sendDelayMessage(task, 0L);
        metrics.recordOutcome(CredentialRefreshRequested.TRIGGER_MANUAL, "SUBMITTED");
        return new ManualRefreshResp(task.taskId(), task.credentialCode(), task.expectedVersion(), true);
    }

    public int runCompensationScan() {
        ShoebillProperties.Oauth oauth = oauthConfig();
        LocalDateTime threshold = TimeFormats.now().plusSeconds(oauth.refreshLeadSeconds());
        List<UpstreamCredentialRow> expiring = credentialMapper.selectActiveOAuthExpiringBefore(threshold);
        if (expiring == null || expiring.isEmpty()) {
            metrics.setExpiredUnrecovered(0);
            return 0;
        }
        int submitted = 0;
        int unrecovered = 0;
        for (UpstreamCredentialRow cred : expiring) {
            ProviderKeyRow acc = providerKeyMapper.selectByAccountCode(cred.getAccountCode());
            if (acc == null || !"active".equals(acc.getStatus())) {
                continue;
            }
            boolean noRefresh = cred.getRefreshTokenCiphertext() == null || cred.getRefreshTokenCiphertext().isBlank();
            boolean reauth = CredentialStatus.REAUTH_REQUIRED.name().equalsIgnoreCase(cred.getCredentialStatus());
            if (noRefresh || reauth) {
                unrecovered++;
                log.warn("OAuth credential {} (account={}) requires manual re-authorization",
                        cred.getCredentialCode(), cred.getAccountCode());
                continue;
            }
            if (cred.getExpiresTime() != null && !cred.getExpiresTime().isAfter(TimeFormats.now())) {
                unrecovered++;
            }
            long version = cred.getVersion() == null ? 1L : cred.getVersion();
            if (tryScheduleDeduped(cred.getCredentialCode(), version,
                    CredentialRefreshRequested.TRIGGER_COMPENSATE, 0L, "system-compensate")) {
                metrics.recordCompensate();
                submitted++;
            }
        }
        metrics.setExpiredUnrecovered(unrecovered);
        return submitted;
    }

    public boolean tryScheduleDeduped(
            String credentialCode,
            long version,
            String triggerType,
            long delaySeconds,
            String operator
    ) {
        ShoebillProperties.Oauth oauth = oauthConfig();
        String dedupKey = DEDUP_PREFIX + credentialCode + ":" + version;
        Duration ttl = Duration.ofSeconds(Math.max(1L, delaySeconds) + oauth.dedupExtraTtlSeconds());
        RBucket<String> dedup = redissonClient.getBucket(dedupKey, StringCodec.INSTANCE);
        boolean acquired;
        try {
            acquired = dedup.setIfAbsent("1", ttl);
        } catch (Exception ex) {
            log.debug("Dedup check skipped for credential={}: {}", credentialCode, ex.getMessage());
            return false;
        }
        if (!acquired) {
            metrics.recordDedupHit();
            return false;
        }
        CredentialRefreshRequested task = new CredentialRefreshRequested(
                CodeGenerator.newCode("crf"),
                credentialCode,
                version,
                triggerType,
                0,
                System.currentTimeMillis(),
                operator
        );
        try {
            sendDelayMessage(task, delaySeconds);
            metrics.recordOutcome(triggerType, "SUBMITTED");
            return true;
        } catch (Exception ex) {
            // 投递失败立即删除去重标记，确保后续请求或补偿可重新提交
            try {
                dedup.delete();
            } catch (Exception ignored) {
            }
            metrics.recordOutcome(triggerType, "SUBMIT_FAILED");
            log.warn("Failed submitting refresh task for credential={}: {}", credentialCode, ex.getMessage());
            return false;
        }
    }

    public RefreshProcessOutcome processRefreshTask(CredentialRefreshRequested task) {
        if (task == null || task.credentialCode() == null || task.credentialCode().isBlank()) {
            return RefreshProcessOutcome.SKIPPED_INVALID;
        }
        if (task.createdAtEpochMs() > 0L) {
            metrics.recordWaitMs(System.currentTimeMillis() - task.createdAtEpochMs());
        }
        RLock lock = redissonClient.getLock(LOCK_PREFIX + task.credentialCode());
        boolean locked = false;
        try {
            locked = lock.tryLock(0L, 30L, TimeUnit.SECONDS);
            if (!locked) {
                metrics.recordOutcome(task.triggerType(), "LOCK_BUSY_SKIP");
                return RefreshProcessOutcome.SKIPPED_LOCK_BUSY;
            }
            UpstreamCredentialRow latest = credentialMapper.selectByCredentialCode(task.credentialCode());
            if (latest == null || (latest.getDeleted() != null && latest.getDeleted() == 1)) {
                metrics.recordOutcome(task.triggerType(), "DELETED_SKIP");
                return RefreshProcessOutcome.SKIPPED_STALE;
            }
            long currentVersion = latest.getVersion() == null ? 1L : latest.getVersion();
            if (currentVersion != task.expectedVersion()) {
                metrics.recordOutcome(task.triggerType(), "VERSION_STALE_SKIP");
                return RefreshProcessOutcome.SKIPPED_STALE;
            }
            if (CredentialStatus.REAUTH_REQUIRED.name().equalsIgnoreCase(latest.getCredentialStatus())) {
                metrics.recordOutcome(task.triggerType(), "REAUTH_SKIP");
                return RefreshProcessOutcome.SKIPPED_STALE;
            }

            AccountRecord account = readRepository.findAccountByCode(latest.getAccountCode()).orElse(null);
            ProviderRecord provider = account == null ? null : readRepository.findProvider(account.providerId()).orElse(null);
            if (account == null || provider == null) {
                metrics.recordOutcome(task.triggerType(), "OWNER_MISSING_SKIP");
                return RefreshProcessOutcome.SKIPPED_STALE;
            }

            CredentialMaterial material = new CredentialMaterial(
                    latest.getCredentialCode(),
                    latest.getAccountCode(),
                    AuthType.fromRaw(latest.getAuthType()),
                    credentialCipher.decrypt(latest.getSecretCiphertext()),
                    credentialCipher.decrypt(latest.getRefreshTokenCiphertext()),
                    credentialCipher.decrypt(latest.getIdTokenCiphertext()),
                    latest.getExpiresTime(),
                    currentVersion,
                    CredentialStatus.fromRaw(latest.getCredentialStatus())
            );
            BizScenario authScenario = BizScenario.valueOf(provider.authType().name(), provider.upstreamProtocol().name());
            OAuthTokenResult res = extensionExecutor.execute(
                    CredentialAuthExtPt.class, authScenario, ext -> ext.refresh(provider, material));

            if (res != null && res.success()) {
                int updated = credentialMapper.updateByVersion(
                        latest.getCredentialCode(),
                        currentVersion,
                        credentialCipher.encrypt(res.accessToken()),
                        credentialCipher.encrypt(res.refreshToken()),
                        res.idToken() == null ? latest.getIdTokenCiphertext() : credentialCipher.encrypt(res.idToken()),
                        res.expiresTime(),
                        CredentialStatus.VALID.name(),
                        TimeFormats.now(),
                        ""
                );
                if (updated == 0) {
                    // 乐观锁冲突：确认并结束，严禁重试或覆盖新值
                    metrics.recordOutcome(task.triggerType(), "VERSION_CONFLICT_ACK");
                    return RefreshProcessOutcome.VERSION_CONFLICT;
                }
                metrics.recordOutcome(task.triggerType(), "SUCCESS");
                return RefreshProcessOutcome.UPDATED;
            }

            String errSummary = res == null ? "refresh_null_response"
                    : safeErrSummary(res.errorCode(), res.errorMessage());
            if (res != null && res.permanentFailure()) {
                credentialMapper.updateStatusByVersion(
                        latest.getCredentialCode(), currentVersion,
                        CredentialStatus.REAUTH_REQUIRED.name(), errSummary);
                metrics.recordOutcome(task.triggerType(), "PERMANENT_FAILURE");
                return RefreshProcessOutcome.PERMANENT_FAILURE;
            }

            ShoebillProperties.Oauth oauth = oauthConfig();
            int nextRetry = task.retryCount() + 1;
            if (nextRetry <= oauth.maxRetryCount()) {
                long backoff = computeDelaySeconds(
                        oauth.retryBackoffSeconds() * nextRetry, 0L, parseDelayLevels(oauth.delayLevelsSeconds()));
                CredentialRefreshRequested retryTask = new CredentialRefreshRequested(
                        CodeGenerator.newCode("crf"),
                        latest.getCredentialCode(),
                        currentVersion,
                        task.triggerType(),
                        nextRetry,
                        System.currentTimeMillis(),
                        task.operator()
                );
                sendDelayMessage(retryTask, backoff);
                metrics.recordOutcome(task.triggerType(), "RETRY_SCHEDULED");
                return RefreshProcessOutcome.RETRY_SCHEDULED;
            }
            credentialMapper.updateStatusByVersion(
                    latest.getCredentialCode(), currentVersion,
                    CredentialStatus.REFRESHING_FAILED.name(), errSummary);
            metrics.recordOutcome(task.triggerType(), "TRANSIENT_EXHAUSTED");
            return RefreshProcessOutcome.TRANSIENT_EXHAUSTED;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return RefreshProcessOutcome.SKIPPED_LOCK_BUSY;
        } catch (Exception ex) {
            log.warn("Credential refresh task failed credential={}: {}", task.credentialCode(), ex.getMessage());
            metrics.recordOutcome(task.triggerType(), "ERROR");
            return RefreshProcessOutcome.TRANSIENT_EXHAUSTED;
        } finally {
            if (locked && lock.isHeldByCurrentThread()) {
                try {
                    lock.unlock();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private ConsumeResult onMessage(MessageView messageView) {
        try {
            byte[] bytes = new byte[messageView.getBody().remaining()];
            messageView.getBody().get(bytes);
            CredentialRefreshRequested task = objectMapper.readValue(
                    new String(bytes, StandardCharsets.UTF_8), CredentialRefreshRequested.class);
            processRefreshTask(task);
        } catch (Exception ex) {
            log.warn("Failed decoding credential refresh message: {}", ex.getMessage());
        }
        return ConsumeResult.SUCCESS;
    }

    protected void sendDelayMessage(CredentialRefreshRequested task, long delaySeconds) {
        Producer p = this.producer;
        if (p == null) {
            throw new IllegalStateException("Credential refresh RocketMQ producer is not initialized");
        }
        ShoebillProperties.Oauth oauth = oauthConfig();
        try {
            byte[] body = objectMapper.writeValueAsString(task).getBytes(StandardCharsets.UTF_8);
            ClientServiceProvider clientProvider = ClientServiceProvider.loadService();
            var builder = clientProvider.newMessageBuilder()
                    .setTopic(oauth.refreshTopic())
                    .setTag(oauth.refreshTag())
                    .setKeys(task.taskId())
                    .setBody(body);
            if (delaySeconds > 0L) {
                builder.setDeliveryTimestamp(System.currentTimeMillis() + delaySeconds * 1000L);
            }
            Message msg = builder.build();
            p.send(msg);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed sending credential refresh delay message", ex);
        }
    }

    public static long computeDelaySeconds(long remainingSeconds, long safetySeconds, long[] sortedLevels) {
        long raw = Math.max(0L, remainingSeconds - Math.max(0L, safetySeconds));
        if (sortedLevels == null || sortedLevels.length == 0) {
            return raw;
        }
        long chosen = sortedLevels[0];
        for (long level : sortedLevels) {
            if (level <= raw) {
                chosen = level;
            } else {
                break;
            }
        }
        return Math.max(0L, chosen);
    }

    private static long[] parseDelayLevels(String csv) {
        if (csv == null || csv.isBlank()) {
            return new long[]{0L, 10L, 30L, 60L, 120L, 300L, 600L, 1200L, 1800L};
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .mapToLong(Long::parseLong)
                .sorted()
                .toArray();
    }

    private ShoebillProperties.Oauth oauthConfig() {
        if (properties.oauth() != null) {
            return properties.oauth();
        }
        return new ShoebillProperties.Oauth(
                new ShoebillProperties.Oauth.Chatgpt(
                        "https://auth.openai.com/oauth/authorize",
                        "https://auth.openai.com/oauth/token",
                        "app_EMoamEEZ73f0CkXaXp7hrann",
                        "http://localhost:1455/auth/callback",
                        "openid profile email offline_access"
                ),
                1800L, 600L, 120L, "0,10,30,60,120,300,600,1200,1800", 300L, 3, 30L,
                "topic_credential_refresh", "tag_refresh",
                "pg_credential_refresh", "cg_supplier_credential_refresh_refresh"
        );
    }

    private static String safeErrSummary(String code, String msg) {
        String s = (code == null ? "" : code) + (msg == null ? "" : (": " + msg));
        return s.length() > 240 ? s.substring(0, 240) : s;
    }

    public record ManualRefreshResp(
            String taskId,
            String credentialCode,
            long expectedVersion,
            boolean submitted
    ) {}

    public enum RefreshProcessOutcome {
        UPDATED,
        VERSION_CONFLICT,
        PERMANENT_FAILURE,
        RETRY_SCHEDULED,
        TRANSIENT_EXHAUSTED,
        SKIPPED_LOCK_BUSY,
        SKIPPED_STALE,
        SKIPPED_INVALID
    }
}
