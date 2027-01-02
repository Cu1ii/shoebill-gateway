package com.shoebill.supplier.internal.service;

import com.shoebill.common.util.TimeFormats;
import com.shoebill.supplier.dto.SupplierResourceFeedbackEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 供应商资源反馈事件监听器，通过 Spring Modulith {@link ApplicationModuleListener} 异步接收上游调用反馈。
 * 将错误分类、重试等待时间与发生时间委托给 {@link SupplierHealthStore#applyFeedback}，驱动账号健康、冷却或额度状态的迁移。
 * 空事件或非法账号 ID 直接忽略；处理异常时记录日志后原样重抛，由模块事件机制处理失败与重试语义。
 */
@Component
public class SupplierFeedbackListener {

    private static final Logger log = LoggerFactory.getLogger(SupplierFeedbackListener.class);

    private final SupplierHealthStore healthStore;

    public SupplierFeedbackListener(SupplierHealthStore healthStore) {
        this.healthStore = healthStore;
    }

    @ApplicationModuleListener
    public void onResourceFeedback(SupplierResourceFeedbackEvent event) {
        if (event == null || event.accountId() <= 0L) {
            return;
        }
        try {
            long tsMs = event.occurredTime() == null
                    ? System.currentTimeMillis()
                    : TimeFormats.toEpochMs(event.occurredTime());
            healthStore.applyFeedback(
                    event.accountId(),
                    event.accountCode(),
                    event.balanceScopeCode(),
                    event.errorCategory(),
                    event.retryAfterSeconds(),
                    tsMs
            );
        } catch (Exception ex) {
            log.error("Failed applying supplier resource feedback eventId={} account={}",
                    event.eventId(), event.accountCode(), ex);
            throw ex;
        }
    }
}
