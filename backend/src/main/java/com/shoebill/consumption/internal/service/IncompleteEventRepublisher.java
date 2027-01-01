package com.shoebill.consumption.internal.service;

import com.shoebill.common.config.ShoebillProperties;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时重投未完成 Spring Modulith JDBC 事件（进程重启自动恢复外加运行期兜底重投）。
 */
@Component
public class IncompleteEventRepublisher {

    private static final Logger log = LoggerFactory.getLogger(IncompleteEventRepublisher.class);

    private final ObjectProvider<IncompleteEventPublications> incompletePublications;
    private final ShoebillProperties properties;

    public IncompleteEventRepublisher(
            ObjectProvider<IncompleteEventPublications> incompletePublications,
            ShoebillProperties properties
    ) {
        this.incompletePublications = incompletePublications;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${shoebill.events.republish-interval-seconds:30}000")
    public void republishOlderIncompleteEvents() {
        IncompleteEventPublications pubs = incompletePublications.getIfAvailable();
        if (pubs == null) {
            return;
        }
        try {
            long olderSec = properties.events() == null ? 30L : Math.max(5L, properties.events().republishOlderThanSeconds());
            pubs.resubmitIncompletePublicationsOlderThan(Duration.ofSeconds(olderSec));
        } catch (Exception ex) {
            log.warn("Resubmitting incomplete Modulith events failed: {}", ex.getMessage());
        }
    }
}
