package com.shoebill.gateway.quota;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.mapper.UserMapper;
import com.shoebill.gateway.mapper.entity.UserRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientConfigurationBuilder;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.StaticSessionCredentialsProvider;
import org.apache.rocketmq.client.apis.consumer.ConsumeResult;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.FilterExpressionType;
import org.apache.rocketmq.client.apis.consumer.PushConsumer;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

@Component
public class QuotaSyncConsumer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(QuotaSyncConsumer.class);
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ShoebillProperties properties;
    private final UserMapper userMapper;
    private final ObjectMapper objectMapper;
    private volatile PushConsumer consumer;
    private volatile boolean running;

    public QuotaSyncConsumer(
            ShoebillProperties properties,
            UserMapper userMapper,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.userMapper = userMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public void start() {
        if (running) {
            return;
        }
        ShoebillProperties.Rocketmq mq = properties.rocketmq();
        try {
            ClientServiceProvider provider = ClientServiceProvider.loadService();
            ClientConfigurationBuilder cfgBuilder = ClientConfiguration.newBuilder()
                    .setEndpoints(mq.endpoints())
                    .enableSsl(mq.enableSsl());
            if (mq.accessKey() != null && !mq.accessKey().isBlank()) {
                cfgBuilder.setCredentialProvider(new StaticSessionCredentialsProvider(
                        mq.accessKey(), mq.secretKey() == null ? "" : mq.secretKey()));
            }
            ClientConfiguration cfg = cfgBuilder.build();
            this.consumer = provider.newPushConsumerBuilder()
                    .setClientConfiguration(cfg)
                    .setConsumerGroup(mq.quotaConsumerGroup())
                    .setSubscriptionExpressions(Map.of(
                            mq.quotaTopic(),
                            new FilterExpression(mq.quotaTag(), FilterExpressionType.TAG)
                    ))
                    .setConsumptionThreadCount(16)
                    .setEnableFifoConsumeAccelerator(false)
                    .setMessageListener(this::onMessage)
                    .build();
            this.running = true;
            log.info("Started FIFO PushConsumer on topic={}, group={}", mq.quotaTopic(), mq.quotaConsumerGroup());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed starting QuotaSyncConsumer", ex);
        }
    }

    private ConsumeResult onMessage(MessageView view) {
        JsonNode root;
        long userId;
        LocalDateTime msgWindowStart;
        BigDecimal msgQuotaUsed;
        try {
            byte[] bytes = new byte[view.getBody().remaining()];
            view.getBody().duplicate().get(bytes);
            root = objectMapper.readTree(new String(bytes, StandardCharsets.UTF_8));
            userId = root.path("userId").asLong(-1L);
            String windowStr = root.path("windowStartTime").asText("");
            msgQuotaUsed = new BigDecimal(root.path("quotaUsed").asText("-1")).setScale(6, RoundingMode.HALF_UP);
            if (userId <= 0L || windowStr.isBlank() || msgQuotaUsed.compareTo(BigDecimal.ZERO) < 0) {
                log.warn("Dropping invalid quota sync poison message {}", view.getMessageId());
                return ConsumeResult.SUCCESS;
            }
            msgWindowStart = LocalDateTime.parse(windowStr, TS_FMT);
        } catch (Exception ex) {
            log.warn("Dropping malformed quota sync JSON message {}", view.getMessageId(), ex);
            return ConsumeResult.SUCCESS;
        }

        try {
            UserRow user = userMapper.selectQuotaById(userId);
            if (user == null) {
                return ConsumeResult.SUCCESS;
            }
            LocalDateTime dbWindow = user.getQuotaWindowStartTime();
            BigDecimal dbUsed = user.getQuotaUsed() == null ? BigDecimal.ZERO.setScale(6) : user.getQuotaUsed();
            if (dbWindow == null || msgWindowStart.isAfter(dbWindow)
                    || (msgWindowStart.isEqual(dbWindow) && msgQuotaUsed.compareTo(dbUsed) > 0)) {
                userMapper.updateQuotaSnapshot(userId, msgWindowStart, msgQuotaUsed);
            }
            return ConsumeResult.SUCCESS;
        } catch (Exception ex) {
            log.error("Temporary DB error updating user quota snapshot for userId={}", userId, ex);
            return ConsumeResult.FAILURE;
        }
    }

    @Override
    public void stop() {
        running = false;
        PushConsumer c = this.consumer;
        if (c != null) {
            try {
                c.close();
            } catch (Exception ex) {
                log.warn("Failed closing QuotaSyncConsumer cleanly", ex);
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE + 500;
    }
}
