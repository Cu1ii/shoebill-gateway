package com.shoebill.supplier.internal.extension;

import com.shoebill.supplier.internal.service.SupplierReadRepository.AccountRecord;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;

/**
 * 调用前凭证有效期检查钩子：任务 3 提供默认放行实现，任务 8 接入延时自动刷新触发。
 */
public interface CredentialExpiryGuard {

    /**
     * @return {@code true} 表示当前凭证仍可继续发起本次上游请求；{@code false} 表示有效期不足、已触发刷新，需返回账号不可用。
     */
    boolean checkBeforeInvoke(AccountRecord account, CredentialMaterial credential);
}
