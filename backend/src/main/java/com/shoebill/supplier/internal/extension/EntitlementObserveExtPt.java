package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.ExtensionPointI;
import com.shoebill.supplier.api.UpstreamEntitlementSyncAdapter.EntitlementObservation;
import com.shoebill.supplier.internal.extension.ExtensionModels.EntitlementObserveContext;
import java.util.List;

/**
 * 上游额度/权益观测 COLA 扩展点。
 * <p>BizScenario 路由维度：bizId 固定为 {@code "ENTITLEMENT"}，useCase = {@code UpstreamProtocol} 名称
 * （如 CODEX_RESPONSES；默认实现仅声明 bizId）。用于从上游响应头中解析账号额度、配额或订阅权益快照。</p>
 */
public interface EntitlementObserveExtPt extends ExtensionPointI {

    /**
     * 从上游响应头中观测并提取权益/额度信息。
     */
    List<EntitlementObservation> observeFromHeaders(EntitlementObserveContext context);
}
