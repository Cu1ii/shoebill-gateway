package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.ExtensionPointI;
import com.shoebill.supplier.internal.extension.ExtensionModels.CredentialAuthContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.OAuthTokenResult;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;

public interface CredentialAuthExtPt extends ExtensionPointI {

    void applyAuth(CredentialAuthContext context);

    default OAuthTokenResult refresh(ProviderRecord provider, CredentialMaterial credential) {
        return OAuthTokenResult.failed(true, 400, "refresh_unsupported", "该鉴权扩展不支持凭证刷新");
    }

    default String buildAuthorizeUrl(ProviderRecord provider, String state, String codeChallenge) {
        throw new UnsupportedOperationException("该鉴权扩展不支持在线授权");
    }

    default OAuthTokenResult exchangeCode(ProviderRecord provider, String code, String codeVerifier) {
        return OAuthTokenResult.failed(true, 400, "exchange_unsupported", "该鉴权扩展不支持授权码兑换");
    }
}
