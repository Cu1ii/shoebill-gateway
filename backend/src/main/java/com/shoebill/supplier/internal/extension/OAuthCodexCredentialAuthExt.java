package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.Extension;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.supplier.internal.extension.ExtensionModels.CredentialAuthContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.OAuthTokenResult;
import com.shoebill.supplier.internal.service.SupplierReadRepository.CredentialMaterial;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Locale;

/**
 * ChatGPT / Codex OAuth 鉴权与刷新扩展（PKCE 授权、授权码兑换、refresh_token 刷新与 id_token 身份解析）。
 */
@Extension(bizId = "OAUTH", useCase = "CODEX_RESPONSES")
public class OAuthCodexCredentialAuthExt implements CredentialAuthExtPt {

    private final ShoebillProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OAuthCodexCredentialAuthExt(ShoebillProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public void applyAuth(CredentialAuthContext context) {
        context.requestBuilder().header("Authorization", "Bearer " + context.credential().secret());
    }

    @Override
    public String buildAuthorizeUrl(ProviderRecord provider, String state, String codeChallenge) {
        ShoebillProperties.Oauth.Chatgpt cfg = chatgptConfig();
        return cfg.authorizeUrl()
                + "?response_type=code"
                + "&client_id=" + encode(cfg.clientId())
                + "&redirect_uri=" + encode(cfg.redirectUri())
                + "&scope=" + encode(cfg.scope())
                + "&state=" + encode(state)
                + "&code_challenge=" + encode(codeChallenge)
                + "&code_challenge_method=S256"
                + "&id_token_add_organizations=true"
                + "&codex_cli_simplified_flow=true";
    }

    @Override
    public OAuthTokenResult exchangeCode(ProviderRecord provider, String code, String codeVerifier) {
        ShoebillProperties.Oauth.Chatgpt cfg = chatgptConfig();
        String form = "grant_type=authorization_code"
                + "&client_id=" + encode(cfg.clientId())
                + "&code=" + encode(code)
                + "&redirect_uri=" + encode(cfg.redirectUri())
                + "&code_verifier=" + encode(codeVerifier);
        return postTokenForm(cfg.tokenUrl(), form, null);
    }

    @Override
    public OAuthTokenResult refresh(ProviderRecord provider, CredentialMaterial credential) {
        if (credential == null || credential.refreshToken() == null || credential.refreshToken().isBlank()) {
            return OAuthTokenResult.failed(true, 400, "missing_refresh_token", "凭证缺少 refresh_token，请重新授权");
        }
        ShoebillProperties.Oauth.Chatgpt cfg = chatgptConfig();
        String form = "grant_type=refresh_token"
                + "&client_id=" + encode(cfg.clientId())
                + "&refresh_token=" + encode(credential.refreshToken());
        return postTokenForm(cfg.tokenUrl(), form, credential.refreshToken());
    }

    private OAuthTokenResult postTokenForm(String tokenUrl, String formBody, String fallbackRefreshToken) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(tokenUrl))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(formBody))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            int code = resp.statusCode();
            String body = resp.body() == null ? "" : resp.body();
            if (code >= 400) {
                String lower = body.toLowerCase(Locale.ROOT);
                boolean permanent = code == 401 || lower.contains("invalid_grant") || lower.contains("revoked");
                String errCode = extractErrorCode(body, code);
                return OAuthTokenResult.failed(permanent, code, errCode, "OAuth token endpoint returned HTTP " + code);
            }
            JsonNode root = objectMapper.readTree(body);
            String accessToken = root.path("access_token").asText("");
            if (accessToken.isBlank()) {
                return OAuthTokenResult.failed(false, code, "missing_access_token", "OAuth response missing access_token");
            }
            String refreshToken = root.path("refresh_token").asText("");
            if (refreshToken.isBlank()) {
                refreshToken = fallbackRefreshToken;
            }
            String idToken = root.hasNonNull("id_token") ? root.get("id_token").asText("") : null;
            if (idToken != null && idToken.isBlank()) {
                idToken = null;
            }
            long expiresIn = root.path("expires_in").asLong(0L);
            LocalDateTime expiresTime = expiresIn > 0L ? TimeFormats.now().plusSeconds(expiresIn) : null;
            return new OAuthTokenResult(true, accessToken, refreshToken, idToken, expiresTime, false, code, null, null);
        } catch (Exception ex) {
            return OAuthTokenResult.failed(false, 0, "oauth_network_error", "OAuth token endpoint unreachable");
        }
    }

    private String extractErrorCode(String body, int httpStatus) {
        try {
            JsonNode node = objectMapper.readTree(body);
            if (node.has("error") && node.get("error").isTextual()) {
                return node.get("error").asText();
            }
            if (node.has("error") && node.get("error").isObject()) {
                return node.get("error").path("code").asText("http_" + httpStatus);
            }
        } catch (Exception ignored) {
        }
        return "http_" + httpStatus;
    }

    private ShoebillProperties.Oauth.Chatgpt chatgptConfig() {
        if (properties.oauth() != null && properties.oauth().chatgpt() != null) {
            return properties.oauth().chatgpt();
        }
        return new ShoebillProperties.Oauth.Chatgpt(
                "https://auth.openai.com/oauth/authorize",
                "https://auth.openai.com/oauth/token",
                "app_EMoamEEZ73f0CkXaXp7hrann",
                "http://localhost:1455/auth/callback",
                "openid profile email offline_access"
        );
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    /**
     * 解码 JWT Payload（不验签，仅提取身份标识 claim），用于核对 ChatGPT 账号归属。
     */
    public static IdentityClaims parseIdentityFromJwt(ObjectMapper mapper, String jwt) {
        if (jwt == null || jwt.isBlank()) {
            return null;
        }
        String[] parts = jwt.split("\\.");
        if (parts.length < 2) {
            return null;
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(padBase64(parts[1]));
            JsonNode payload = mapper.readTree(decoded);
            JsonNode authClaim = payload.get("https://api.openai.com/auth");
            String accountId = authClaim != null && authClaim.isObject()
                    ? authClaim.path("chatgpt_account_id").asText("")
                    : "";
            if (accountId.isBlank()) {
                accountId = payload.path("chatgpt_account_id").asText("");
            }
            if (accountId.isBlank()) {
                accountId = payload.path("sub").asText("");
            }
            String email = payload.path("email").asText("");
            if (accountId.isBlank()) {
                return null;
            }
            return new IdentityClaims(accountId.trim(), email.isBlank() ? null : email.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String padBase64(String raw) {
        int mod = raw.length() % 4;
        if (mod == 0) {
            return raw;
        }
        return raw + "=".repeat(4 - mod);
    }

    public record IdentityClaims(String externalIdentity, String email) {}
}
