package com.shoebill.supplier.internal.admin;

import com.shoebill.supplier.internal.admin.SupplierDtos.BalanceAdjustReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.BalanceLedgerDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.BalanceViewDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.EntitlementUpsertReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.EntitlementWindowDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.ModelConfigDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.ModelUpsertReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.ProviderCreateReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.ProviderDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.ProviderKeyCreateReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.ProviderKeyDto;
import com.shoebill.supplier.internal.admin.SupplierDtos.ProviderUpdateReq;
import com.shoebill.supplier.internal.admin.SupplierDtos.StatusUpdateReq;
import com.shoebill.supplier.internal.admin.SupplierOAuthService.OAuthAuthorizeReq;
import com.shoebill.supplier.internal.admin.SupplierOAuthService.OAuthAuthorizeResp;
import com.shoebill.supplier.internal.admin.SupplierOAuthService.OAuthExchangeReq;
import com.shoebill.supplier.internal.admin.SupplierOAuthService.OAuthExchangeResp;
import com.shoebill.supplier.internal.refresh.CredentialRefreshService;
import com.shoebill.supplier.internal.refresh.CredentialRefreshService.ManualRefreshResp;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 供应商管理后台 REST 入口，统一挂载在 {@code /admin/api} 下。
 * 提供供应商、上游账号（密钥）、模型、余额与流水、订阅权益窗口的管理接口，并转发 OAuth 授权/换码与凭证手动刷新请求。
 * 本层仅做参数透传与响应包装，校验、持久化及健康状态联动由对应 Service 完成；删除操作成功返回 {@code 204 No Content}。
 */
@RestController
@RequestMapping("/admin/api")
public class SupplierAdminController {

    private final SupplierAdminService supplierAdminService;
    private final SupplierOAuthService supplierOAuthService;
    private final CredentialRefreshService credentialRefreshService;

    public SupplierAdminController(
            SupplierAdminService supplierAdminService,
            SupplierOAuthService supplierOAuthService,
            CredentialRefreshService credentialRefreshService
    ) {
        this.supplierAdminService = supplierAdminService;
        this.supplierOAuthService = supplierOAuthService;
        this.credentialRefreshService = credentialRefreshService;
    }

    @GetMapping("/providers")
    public List<ProviderDto> getProviders() {
        return supplierAdminService.listProviders();
    }

    @PostMapping("/providers")
    public ProviderDto createProvider(@RequestBody ProviderCreateReq req) {
        return supplierAdminService.createProvider(req);
    }

    @PutMapping("/providers/{id}")
    public ProviderDto updateProvider(@PathVariable("id") long id, @RequestBody ProviderUpdateReq req) {
        return supplierAdminService.updateProvider(id, req);
    }

    @DeleteMapping("/providers/{id}")
    public ResponseEntity<Void> deleteProvider(@PathVariable("id") long id) {
        supplierAdminService.deleteProvider(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/providers/{providerId}/keys")
    public ProviderKeyDto addProviderKey(
            @PathVariable("providerId") long providerId,
            @RequestBody ProviderKeyCreateReq req
    ) {
        return supplierAdminService.addProviderKey(providerId, req);
    }

    @PutMapping("/provider-keys/{keyId}")
    public ProviderKeyDto updateProviderKeyStatus(
            @PathVariable("keyId") long keyId,
            @RequestBody StatusUpdateReq req
    ) {
        return supplierAdminService.updateProviderKeyStatus(keyId, req);
    }

    @DeleteMapping("/provider-keys/{keyId}")
    public ResponseEntity<Void> deleteProviderKey(@PathVariable("keyId") long keyId) {
        supplierAdminService.deleteProviderKey(keyId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/models")
    public List<ModelConfigDto> getModels() {
        return supplierAdminService.listModels();
    }

    @PostMapping("/models")
    public ModelConfigDto createModel(@RequestBody ModelUpsertReq req) {
        return supplierAdminService.createModel(req);
    }

    @PutMapping("/models/{id}")
    public ModelConfigDto updateModel(@PathVariable("id") long id, @RequestBody ModelUpsertReq req) {
        return supplierAdminService.updateModel(id, req);
    }

    @GetMapping("/suppliers/{id}/balance")
    public BalanceViewDto getBalance(@PathVariable("id") long id) {
        return supplierAdminService.getBalance(id);
    }

    @PostMapping("/suppliers/{id}/balance")
    public BalanceViewDto adjustBalance(@PathVariable("id") long id, @RequestBody BalanceAdjustReq req) {
        return supplierAdminService.adjustBalance(id, req);
    }

    @GetMapping("/suppliers/{id}/ledger")
    public List<BalanceLedgerDto> listLedger(
            @PathVariable("id") long id,
            @RequestParam(value = "limit", defaultValue = "50") int limit
    ) {
        return supplierAdminService.listLedger(id, limit);
    }

    @PutMapping("/accounts/{id}/status")
    public ProviderKeyDto updateAccountStatus(@PathVariable("id") long id, @RequestBody StatusUpdateReq req) {
        return supplierAdminService.updateProviderKeyStatus(id, req);
    }

    @GetMapping("/accounts/{id}/entitlements")
    public List<EntitlementWindowDto> listEntitlements(@PathVariable("id") long id) {
        return supplierAdminService.listEntitlements(id);
    }

    @PutMapping("/accounts/{id}/entitlements")
    public List<EntitlementWindowDto> upsertEntitlement(
            @PathVariable("id") long id,
            @RequestBody EntitlementUpsertReq req
    ) {
        return supplierAdminService.upsertEntitlement(id, req);
    }

    @PostMapping("/suppliers/{supplierCode}/oauth/authorize")
    public OAuthAuthorizeResp startOAuthAuthorize(
            @PathVariable("supplierCode") String supplierCode,
            @RequestBody(required = false) OAuthAuthorizeReq req
    ) {
        String accountCode = req == null ? null : req.accountCode();
        return supplierOAuthService.startAuthorize(supplierCode, accountCode, "admin");
    }

    @PostMapping("/suppliers/{supplierCode}/oauth/exchange")
    public OAuthExchangeResp exchangeOAuth(
            @PathVariable("supplierCode") String supplierCode,
            @RequestBody OAuthExchangeReq req
    ) {
        return supplierOAuthService.exchangeAuthorization(supplierCode, req);
    }

    @PostMapping("/accounts/{accountCode}/credential/refresh")
    public ManualRefreshResp triggerManualCredentialRefresh(
            @PathVariable("accountCode") String accountCode
    ) {
        return credentialRefreshService.triggerManualRefresh(accountCode, "admin");
    }
}
