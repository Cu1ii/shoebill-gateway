package com.shoebill.supplier.internal.admin;

import com.alibaba.cola.extension.BizScenario;
import com.alibaba.cola.extension.ExtensionExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.BizException;
import com.shoebill.supplier.dto.AccountHealthStatus;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.CredentialStatus;
import com.shoebill.supplier.internal.crypto.CredentialCipher;
import com.shoebill.supplier.internal.extension.CredentialAuthExtPt;
import com.shoebill.supplier.internal.extension.ExtensionModels.OAuthTokenResult;
import com.shoebill.supplier.internal.extension.OAuthCodexCredentialAuthExt;
import com.shoebill.supplier.internal.extension.OAuthCodexCredentialAuthExt.IdentityClaims;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.entity.ProviderKeyRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import com.shoebill.supplier.internal.service.SupplierReadRepository;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Service;

/**
 * OAuth 在线授权与重新授权编排服务。
 * 规则：完成授权并核对厂商身份后才保存正式账号与凭证；取消或 state 失效不产生账号；
 * 重新授权校验身份一致，不改变 {@code accountCode}、用量、权益或亲和关系，旧凭证逻辑删除留痕。
 */
@Service
public class SupplierOAuthService {

    private static final Duration STATE_TTL = Duration.ofMinutes(10);
    private static final String STATE_KEY_PREFIX = "shoebill:oauth:state:";
    private static final BigDecimal ZERO_USD = BigDecimal.ZERO.setScale(6);

    private final SupplierReadRepository readRepository;
    private final ProviderKeyMapper providerKeyMapper;
    private final UpstreamCredentialMapper credentialMapper;
    private final CredentialCipher credentialCipher;
    private final ExtensionExecutor extensionExecutor;
    private final RedissonClient redissonClient;
    private final ObjectMapper objectMapper;
    private final SecureRandom secureRandom = new SecureRandom();

    public SupplierOAuthService(
            SupplierReadRepository readRepository,
            ProviderKeyMapper providerKeyMapper,
            UpstreamCredentialMapper credentialMapper,
            CredentialCipher credentialCipher,
            ExtensionExecutor extensionExecutor,
            RedissonClient redissonClient,
            ObjectMapper objectMapper
    ) {
        this.readRepository = readRepository;
        this.providerKeyMapper = providerKeyMapper;
        this.credentialMapper = credentialMapper;
        this.credentialCipher = credentialCipher;
        this.extensionExecutor = extensionExecutor;
        this.redissonClient = redissonClient;
        this.objectMapper = objectMapper;
    }

    public OAuthAuthorizeResp startAuthorize(String supplierCode, String accountCode, String operator) {
        ProviderRecord provider = requireOAuthProvider(supplierCode);
        String targetAccountCode = (accountCode == null || accountCode.isBlank()) ? null : accountCode.trim();
        if (targetAccountCode != null) {
            ProviderKeyRow existing = providerKeyMapper.selectByAccountCode(targetAccountCode);
            if (existing == null || existing.getProviderId() != provider.id()) {
                throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "待重新授权的账号不存在");
            }
        }

        String state = randomUrlSafe(24);
        String codeVerifier = randomUrlSafe(48);
        String codeChallenge = sha256Base64Url(codeVerifier);

        OAuthStatePayload payload = new OAuthStatePayload(
                provider.providerCode(), codeVerifier, targetAccountCode, operator == null ? "" : operator);
        try {
            RBucket<String> bucket = redissonClient.getBucket(STATE_KEY_PREFIX + state, StringCodec.INSTANCE);
            bucket.set(objectMapper.writeValueAsString(payload), STATE_TTL);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed storing OAuth authorization state", ex);
        }

        BizScenario authScenario = BizScenario.valueOf(provider.authType().name(), provider.upstreamProtocol().name());
        String authUrl = extensionExecutor.execute(
                CredentialAuthExtPt.class,
                authScenario,
                ext -> ext.buildAuthorizeUrl(provider, state, codeChallenge)
        );
        return new OAuthAuthorizeResp(state, authUrl, (int) STATE_TTL.toSeconds());
    }

    public OAuthExchangeResp exchangeAuthorization(String supplierCode, OAuthExchangeReq req) {
        if (req == null || isBlank(req.code())) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "授权码不能为空");
        }
        ProviderRecord provider = requireOAuthProvider(supplierCode);

        ParsedCallback cb = parseCallbackInput(req.code(), req.state());
        if (isBlank(cb.state()) || isBlank(cb.code())) {
            throw new BizException(400, GatewayErrorCodes.OAUTH_STATE_INVALID, "缺少有效的 OAuth state 或授权码");
        }

        RBucket<String> bucket = redissonClient.getBucket(STATE_KEY_PREFIX + cb.state(), StringCodec.INSTANCE);
        String rawStateJson = bucket.getAndDelete();
        if (isBlank(rawStateJson)) {
            throw new BizException(400, GatewayErrorCodes.OAUTH_STATE_INVALID, "OAuth state 无效或已过期");
        }
        OAuthStatePayload statePayload;
        try {
            statePayload = objectMapper.readValue(rawStateJson, OAuthStatePayload.class);
        } catch (Exception ex) {
            throw new BizException(400, GatewayErrorCodes.OAUTH_STATE_INVALID, "OAuth state 解析失败");
        }
        if (!provider.providerCode().equals(statePayload.supplierCode())) {
            throw new BizException(400, GatewayErrorCodes.OAUTH_STATE_INVALID, "OAuth state 与供应商不匹配");
        }

        BizScenario authScenario = BizScenario.valueOf(provider.authType().name(), provider.upstreamProtocol().name());
        OAuthTokenResult tokenRes = extensionExecutor.execute(
                CredentialAuthExtPt.class,
                authScenario,
                ext -> ext.exchangeCode(provider, cb.code(), statePayload.codeVerifier())
        );
        if (tokenRes == null || !tokenRes.success()) {
            throw new BizException(502, GatewayErrorCodes.OAUTH_EXCHANGE_FAILED,
                    "OAuth 授权码兑换失败");
        }

        IdentityClaims claims = OAuthCodexCredentialAuthExt.parseIdentityFromJwt(objectMapper, tokenRes.idToken());
        if (claims == null) {
            claims = OAuthCodexCredentialAuthExt.parseIdentityFromJwt(objectMapper, tokenRes.accessToken());
        }
        if (claims == null || isBlank(claims.externalIdentity())) {
            throw new BizException(502, GatewayErrorCodes.OAUTH_EXCHANGE_FAILED,
                    "无法从 OAuth 令牌中解析账号身份标识");
        }

        ProviderKeyRow targetAccount;
        boolean reauthorized = false;
        if (!isBlank(statePayload.accountCode())) {
            targetAccount = providerKeyMapper.selectByAccountCode(statePayload.accountCode());
            if (targetAccount == null || targetAccount.getProviderId() != provider.id()) {
                throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "待重新授权的账号不存在");
            }
            if (targetAccount.getExternalIdentity() != null
                    && !targetAccount.getExternalIdentity().isBlank()
                    && !targetAccount.getExternalIdentity().equals(claims.externalIdentity())) {
                throw new BizException(409, GatewayErrorCodes.OAUTH_IDENTITY_MISMATCH,
                        "授权返回的账号身份与原账号不一致，已拒绝覆盖");
            }
            reauthorized = true;
        } else {
            ProviderKeyRow byIdentity = providerKeyMapper.selectByProviderAndIdentity(
                    provider.id(), claims.externalIdentity());
            if (byIdentity != null) {
                targetAccount = byIdentity;
                reauthorized = true;
                if (byIdentity.getDeleted() != null && byIdentity.getDeleted() == 1) {
                    byIdentity.setDeleted(0);
                    byIdentity.setStatus("active");
                    byIdentity.setHealthStatus(AccountHealthStatus.AVAILABLE.name());
                    providerKeyMapper.updateById(byIdentity);
                }
            } else {
                targetAccount = new ProviderKeyRow();
                targetAccount.setAccountCode(CodeGenerator.newCode("acc"));
                targetAccount.setProviderId(provider.id());
                targetAccount.setName(claims.email() != null ? claims.email() : "oauth-" + claims.externalIdentity());
                targetAccount.setExternalIdentity(claims.externalIdentity());
                targetAccount.setBalanceScopeCode(provider.balanceScopeCode());
                targetAccount.setPriority(100);
                targetAccount.setWeight(100);
                targetAccount.setHealthStatus(AccountHealthStatus.AVAILABLE.name());
                targetAccount.setConsecutiveFailures(0);
                targetAccount.setLocalSpentUsd(ZERO_USD);
                targetAccount.setStatus("active");
                targetAccount.setDeleted(0);
                providerKeyMapper.insert(targetAccount);
            }
        }

        // 旧凭证逻辑删除留痕，再插入新凭证（仅更新凭证维度，不改变账号人工启停/冷却/权益）
        UpstreamCredentialRow prevCred = credentialMapper.selectActiveByAccountCode(targetAccount.getAccountCode());
        long nextVersion = prevCred == null || prevCred.getVersion() == null ? 1L : prevCred.getVersion() + 1L;
        credentialMapper.softDeleteByAccountCode(targetAccount.getAccountCode());

        UpstreamCredentialRow newCred = new UpstreamCredentialRow();
        newCred.setCredentialCode(CodeGenerator.newCode("cred"));
        newCred.setAccountCode(targetAccount.getAccountCode());
        newCred.setAuthType(AuthType.OAUTH.name());
        newCred.setSecretCiphertext(credentialCipher.encrypt(tokenRes.accessToken()));
        newCred.setRefreshTokenCiphertext(credentialCipher.encrypt(tokenRes.refreshToken()));
        newCred.setIdTokenCiphertext(credentialCipher.encrypt(tokenRes.idToken()));
        newCred.setExpiresTime(tokenRes.expiresTime());
        newCred.setVersion(nextVersion);
        newCred.setCredentialStatus(CredentialStatus.VALID.name());
        newCred.setLastRefreshTime(TimeFormats.now());
        newCred.setLastRefreshError("");
        newCred.setDeleted(0);
        credentialMapper.insert(newCred);

        return new OAuthExchangeResp(
                targetAccount.getAccountCode(),
                targetAccount.getExternalIdentity(),
                newCred.getCredentialCode(),
                nextVersion,
                CredentialStatus.VALID.name(),
                TimeFormats.format(tokenRes.expiresTime()),
                reauthorized
        );
    }

    private ProviderRecord requireOAuthProvider(String supplierCode) {
        ProviderRecord provider = readRepository.findProviderByCode(supplierCode)
                .orElseThrow(() -> new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "供应商不存在"));
        if (provider.authType() != AuthType.OAUTH) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "仅 OAuth 供应商支持在线授权");
        }
        return provider;
    }

    private ParsedCallback parseCallbackInput(String rawCode, String explicitState) {
        String trimmed = rawCode.trim();
        String code = trimmed;
        String state = explicitState == null ? "" : explicitState.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.contains("?code=")) {
            try {
                URI uri = URI.create(trimmed);
                Map<String, String> params = parseQuery(uri.getRawQuery());
                if (params.containsKey("code")) {
                    code = params.get("code");
                }
                if (state.isBlank() && params.containsKey("state")) {
                    state = params.get("state");
                }
            } catch (Exception ignored) {
            }
        }
        return new ParsedCallback(code, state);
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }

    private String randomUrlSafe(int bytes) {
        byte[] buf = new byte[bytes];
        secureRandom.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private static String sha256Base64Url(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(value.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed computing PKCE challenge", ex);
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    public record OAuthAuthorizeReq(String accountCode) {}

    public record OAuthAuthorizeResp(String state, String authUrl, int expiresInSeconds) {}

    public record OAuthExchangeReq(String state, String code) {}

    public record OAuthExchangeResp(
            String accountCode,
            String externalIdentity,
            String credentialCode,
            long credentialVersion,
            String credentialStatus,
            String expiresTime,
            boolean reauthorized
    ) {}

    private record OAuthStatePayload(
            String supplierCode,
            String codeVerifier,
            String accountCode,
            String operator
    ) {}

    private record ParsedCallback(String code, String state) {}
}
