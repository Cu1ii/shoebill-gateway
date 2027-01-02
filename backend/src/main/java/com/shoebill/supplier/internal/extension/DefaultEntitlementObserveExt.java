package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.Extension;
import com.shoebill.supplier.api.UpstreamEntitlementSyncAdapter.EntitlementObservation;
import com.shoebill.supplier.internal.extension.ExtensionModels.EntitlementObserveContext;
import java.util.List;

/**
 * 默认权益观测扩展（无特殊响应头时返回空列表）。
 */
@Extension(bizId = "ENTITLEMENT")
public class DefaultEntitlementObserveExt implements EntitlementObserveExtPt {

    @Override
    public List<EntitlementObservation> observeFromHeaders(EntitlementObserveContext context) {
        return List.of();
    }
}
