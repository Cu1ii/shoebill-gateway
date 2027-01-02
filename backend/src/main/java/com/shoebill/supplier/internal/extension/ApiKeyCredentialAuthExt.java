package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.Extension;
import com.shoebill.supplier.internal.extension.ExtensionModels.CredentialAuthContext;

/**
 * API Key 通用鉴权扩展：通过 COLA 默认回退兜底所有 {@code API_KEY_*} 协议场景。
 */
@Extension(bizId = "API_KEY")
public class ApiKeyCredentialAuthExt implements CredentialAuthExtPt {

    @Override
    public void applyAuth(CredentialAuthContext context) {
        context.requestBuilder().header("Authorization", "Bearer " + context.credential().secret());
    }
}
