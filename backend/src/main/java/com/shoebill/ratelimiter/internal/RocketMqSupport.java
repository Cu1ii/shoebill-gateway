package com.shoebill.ratelimiter.internal;

import com.shoebill.ratelimiter.dto.RateLimiterRuntimeConfig;
import java.nio.charset.StandardCharsets;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientConfigurationBuilder;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.StaticSessionCredentialsProvider;
import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.apache.rocketmq.client.apis.producer.SendReceipt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * RocketMQ 客户端支撑组件。
 * 统一初始化 ClientServiceProvider、ClientConfiguration（端点、SSL、可选 AK/SK 静态凭证）及绑定等待主 Topic 的 Producer，
 * 封装携带 LiteTopic 与 Tag 的 Lite 消息发送，供排队入队与 LitePushConsumer 构建复用。
 */
final class RocketMqSupport {

    private static final Logger log = LoggerFactory.getLogger(RocketMqSupport.class);

    private final ClientServiceProvider provider;
    private final ClientConfiguration clientConfig;
    private final Producer producer;

    RocketMqSupport(RateLimiterRuntimeConfig cfg) throws ClientException {
        this.provider = ClientServiceProvider.loadService();
        ClientConfigurationBuilder builder = ClientConfiguration.newBuilder()
                .setEndpoints(cfg.rocketmqEndpoints())
                .enableSsl(cfg.rocketmqEnableSsl());
        if (cfg.rocketmqAccessKey() != null && !cfg.rocketmqAccessKey().isBlank()) {
            builder.setCredentialProvider(new StaticSessionCredentialsProvider(
                    cfg.rocketmqAccessKey(),
                    cfg.rocketmqSecretKey() == null ? "" : cfg.rocketmqSecretKey()
            ));
        }
        this.clientConfig = builder.build();
        this.producer = provider.newProducerBuilder()
                .setClientConfiguration(clientConfig)
                .setTopics(cfg.waitTopic())
                .build();
        log.info("Initialized RocketMQ producer for topic {} at {}",
                cfg.waitTopic(), cfg.rocketmqEndpoints());
    }

    ClientServiceProvider provider() {
        return provider;
    }

    ClientConfiguration clientConfig() {
        return clientConfig;
    }

    /** 向父 Topic 下的指定 LiteTopic 同步发送一条带标签的 JSON 等待消息。 */
    SendReceipt sendLite(String parentTopic, String liteTopic, String tag, String jsonBody) throws ClientException {
        Message message = provider.newMessageBuilder()
                .setTopic(parentTopic)
                .setLiteTopic(liteTopic)
                .setTag(tag)
                .setBody(jsonBody.getBytes(StandardCharsets.UTF_8))
                .build();
        return producer.send(message);
    }

    void close() {
        try {
            producer.close();
        } catch (Exception ex) {
            log.warn("Failed closing RocketMQ producer cleanly", ex);
        }
    }
}
