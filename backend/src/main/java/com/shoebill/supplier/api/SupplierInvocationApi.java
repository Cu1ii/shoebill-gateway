package com.shoebill.supplier.api;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import com.shoebill.supplier.dto.SupplierRequest;
import com.shoebill.supplier.dto.SupplierResponse;

/**
 * 单次上游调用入口契约（模块依赖方向：inference -> supplier）。
 */
public interface SupplierInvocationApi {

    SupplierInvocation invoke(SupplierRequest request, Consumer<SupplierResponse> sink);

    interface SupplierInvocation {
        void cancel();

        CompletableFuture<SupplierResponse.Terminal> done();
    }
}
