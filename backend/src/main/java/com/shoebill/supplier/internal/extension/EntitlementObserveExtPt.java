package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.ExtensionPointI;
import com.shoebill.supplier.UpstreamEntitlementSyncAdapter.EntitlementObservation;
import com.shoebill.supplier.internal.extension.ExtensionModels.EntitlementObserveContext;
import java.util.List;

public interface EntitlementObserveExtPt extends ExtensionPointI {

    List<EntitlementObservation> observeFromHeaders(EntitlementObserveContext context);
}
