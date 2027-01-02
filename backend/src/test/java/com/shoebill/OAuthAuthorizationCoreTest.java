package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alibaba.cola.extension.BizScenario;
import com.alibaba.cola.extension.ExtensionExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.web.BizException;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.dto.UpstreamProtocol;
import com.shoebill.supplier.internal.admin.SupplierOAuthService;
import com.shoebill.supplier.internal.admin.SupplierOAuthService.OAuthAuthorizeResp;
import com.shoebill.supplier.internal.admin.SupplierOAuthService.OAuthExchangeReq;
import com.shoebill.supplier.internal.admin.SupplierOAuthService.OAuthExchangeResp;
import com.shoebill.supplier.internal.crypto.CredentialCipher;
import com.shoebill.supplier.internal.extension.CredentialAuthExtPt;
import com.shoebill.supplier.internal.extension.ExtensionModels.OAuthTokenResult;
import com.shoebill.supplier.internal.extension.OAuthCodexCredentialAuthExt;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.entity.ProviderKeyRow;
import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import com.shoebill.supplier.internal.service.SupplierReadRepository;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;

class OAuthAuthorizationCoreTest {

    private static final String KEY_32 = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes());
    private final ObjectMapper mapper = new ObjectMapper();

    private static String makeJwt(String accountId, String email) {
        String h = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String p = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"email\":\"" + email + "\",\"https://api.openai.com/auth\":{\"chatgpt_account_id\":\"" + accountId + "\"}}").getBytes(StandardCharsets.UTF_8));
        return h + "." + p + ".sig";
    }

    @Test
    @SuppressWarnings("unchecked")
    void authorizeAndReauthorizeRejectsIdentityMismatchAndPreservesAccountCode() {
        SupplierReadRepository readRepo = mock(SupplierReadRepository.class);
        ProviderKeyMapper keyMapper = mock(ProviderKeyMapper.class);
        UpstreamCredentialMapper credMapper = mock(UpstreamCredentialMapper.class);
        CredentialCipher cipher = new CredentialCipher(KEY_32);
        ExtensionExecutor extExec = mock(ExtensionExecutor.class);
        RedissonClient redisson = mock(RedissonClient.class);

        ProviderRecord prov = new ProviderRecord(1L, "sup_codex", "ChatGPT", BillingMode.SUBSCRIPTION,
                AuthType.OAUTH, UpstreamProtocol.CODEX_RESPONSES, "https://chatgpt.com", true,
                BigDecimal.ONE, "sup_codex", null, BigDecimal.ZERO, 0L, false, "active");
        when(readRepo.findProviderByCode("sup_codex")).thenReturn(Optional.of(prov));

        ProviderKeyRow existing = new ProviderKeyRow();
        existing.setId(10L);
        existing.setAccountCode("acc_orig");
        existing.setProviderId(1L);
        existing.setExternalIdentity("acct_real_111");
        existing.setStatus("active");
        when(keyMapper.selectByAccountCode("acc_orig")).thenReturn(existing);

        UpstreamCredentialRow prevCred = new UpstreamCredentialRow();
        prevCred.setCredentialCode("cred_v1");
        prevCred.setAccountCode("acc_orig");
        prevCred.setVersion(2L);
        when(credMapper.selectActiveByAccountCode("acc_orig")).thenReturn(prevCred);

        RBucket<String> bucket = mock(RBucket.class);
        AtomicReference<String> storedState = new AtomicReference<>();
        when(redisson.<String>getBucket(anyString(), any())).thenReturn(bucket);
        org.mockito.Mockito.doAnswer(inv -> {
            storedState.set(inv.getArgument(0));
            return null;
        }).when(bucket).set(anyString(), any());
        when(bucket.getAndDelete()).thenAnswer(inv -> {
            String val = storedState.get();
            storedState.set(null);
            return val;
        });

        OAuthCodexCredentialAuthExt realAuthExt = new OAuthCodexCredentialAuthExt(TestFixtures.defaultProperties(), mapper);
        when(extExec.execute(any(), any(BizScenario.class), any())).thenAnswer(inv -> {
            java.util.function.Function<CredentialAuthExtPt, Object> fn = inv.getArgument(2);
            return fn.apply(mock(CredentialAuthExtPt.class));
        });

        SupplierOAuthService svc = new SupplierOAuthService(
                readRepo, keyMapper, credMapper, cipher, extExec, redisson, mapper);

        // 1. Invalid / missing state returns 400 400008
        BizException badState = assertThrows(BizException.class, () ->
                svc.exchangeAuthorization("sup_codex", new OAuthExchangeReq("missing-state", "code-x")));
        assertEquals(400, badState.getHttpStatus());
        assertEquals(GatewayErrorCodes.OAUTH_STATE_INVALID, badState.getCode());

        // 2. PKCE URL generation
        String pkceUrl = realAuthExt.buildAuthorizeUrl(prov, "st_1", "ch_1");
        assertTrue(pkceUrl.contains("code_challenge=ch_1"));
        assertTrue(pkceUrl.contains("code_challenge_method=S256"));

        // 3. Re-authorize with DIFFERENT externalIdentity -> rejected 409 400009, NO credential modified
        CredentialAuthExtPt mismatchExt = new CredentialAuthExtPt() {
            @Override public void applyAuth(com.shoebill.supplier.internal.extension.ExtensionModels.CredentialAuthContext ctx) {}
            @Override public String buildAuthorizeUrl(ProviderRecord p, String s, String c) { return realAuthExt.buildAuthorizeUrl(p, s, c); }
            @Override public OAuthTokenResult exchangeCode(ProviderRecord p, String code, String v) {
                return new OAuthTokenResult(true, "at-new", "rt-new", makeJwt("acct_OTHER_999", "other@x.com"),
                        LocalDateTime.now().plusHours(1), false, 200, null, null);
            }
        };
        when(extExec.execute(any(), any(BizScenario.class), any())).thenAnswer(inv -> {
            java.util.function.Function<CredentialAuthExtPt, Object> fn = inv.getArgument(2);
            return fn.apply(mismatchExt);
        });
        OAuthAuthorizeResp authResp = svc.startAuthorize("sup_codex", "acc_orig", "admin");
        BizException mismatchEx = assertThrows(BizException.class, () ->
                svc.exchangeAuthorization("sup_codex", new OAuthExchangeReq(authResp.state(), "code-mismatch")));
        assertEquals(409, mismatchEx.getHttpStatus());
        assertEquals(GatewayErrorCodes.OAUTH_IDENTITY_MISMATCH, mismatchEx.getCode());
        verify(credMapper, never()).softDeleteByAccountCode(anyString());
        verify(credMapper, never()).insert(any());

        // 4. Re-authorize with MATCHING externalIdentity via full callback URL -> keeps accountCode, bumps version to 3, soft-deletes old cred
        CredentialAuthExtPt matchExt = new CredentialAuthExtPt() {
            @Override public void applyAuth(com.shoebill.supplier.internal.extension.ExtensionModels.CredentialAuthContext ctx) {}
            @Override public String buildAuthorizeUrl(ProviderRecord p, String s, String c) { return realAuthExt.buildAuthorizeUrl(p, s, c); }
            @Override public OAuthTokenResult exchangeCode(ProviderRecord p, String code, String v) {
                assertEquals("code-ok", code);
                return new OAuthTokenResult(true, "at-ok", "rt-ok", makeJwt("acct_real_111", "pro@x.com"),
                        LocalDateTime.now().plusHours(1), false, 200, null, null);
            }
        };
        when(extExec.execute(any(), any(BizScenario.class), any())).thenAnswer(inv -> {
            java.util.function.Function<CredentialAuthExtPt, Object> fn = inv.getArgument(2);
            return fn.apply(matchExt);
        });
        OAuthAuthorizeResp authResp2 = svc.startAuthorize("sup_codex", "acc_orig", "admin");
        String callbackUrl = "http://localhost:1455/auth/callback?code=code-ok&state=" + authResp2.state();
        OAuthExchangeResp exchResp = svc.exchangeAuthorization("sup_codex", new OAuthExchangeReq("", callbackUrl));
        assertEquals("acc_orig", exchResp.accountCode());
        assertEquals("acct_real_111", exchResp.externalIdentity());
        assertEquals(3L, exchResp.credentialVersion());
        assertTrue(exchResp.reauthorized());
        assertFalse(exchResp.credentialCode().isBlank());
        verify(credMapper, times(1)).softDeleteByAccountCode("acc_orig");
        verify(credMapper, times(1)).insert(any());
    }
}
