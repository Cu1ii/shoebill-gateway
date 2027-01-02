package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.ExtensionPointI;
import com.shoebill.supplier.internal.extension.ExtensionModels.CredentialAuthContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.OAuthTokenResult;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;

/**
 * 凭证鉴权 COLA 扩展点。
 * <p>BizScenario 路由维度：bizId = {@code AuthType} 名称（如 API_KEY、OAUTH），
 * useCase = {@code UpstreamProtocol} 名称（如 CODEX_RESPONSES，API_KEY 场景仅按 bizId 路由）。
 * 负责向上游请求注入鉴权信息，并按需支持 OAuth 令牌刷新、在线授权链接构建与授权码兑换。</p>
 */
public interface CredentialAuthExtPt extends ExtensionPointI {

    /**
     * 将凭证鉴权信息应用到上游调用上下文中。
     */
    void applyAuth(CredentialAuthContext context);

    /**
     * 刷新 OAuth 凭证；默认返回不支持刷新。
     */
    default OAuthTokenResult refresh(ProviderRecord provider, CredentialMaterial credential) {
        return OAuthTokenResult.failed(true, 400, "refresh_unsupported", "该鉴权扩展不支持凭证刷新");
    }

    /**
     * 构建 OAuth 在线授权跳转地址；默认抛出 {@link UnsupportedOperationException}。
     */
    default String buildAuthorizeUrl(ProviderRecord provider, String state, String codeChallenge) {
        throw new UnsupportedOperationException("该鉴权扩展不支持在线授权");
    }

    /**
     * 使用授权码与 PKCE verifier 兑换令牌；默认返回不支持兑换。
     */
    default OAuthTokenResult exchangeCode(ProviderRecord provider, String code, String codeVerifier) {
        return OAuthTokenResult.failed(true, 400, "exchange_unsupported", "该鉴权扩展不支持授权码兑换");
    }
}
