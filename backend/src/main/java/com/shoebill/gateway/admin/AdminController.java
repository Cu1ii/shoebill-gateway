package com.shoebill.gateway.admin;

import com.shoebill.gateway.admin.AdminDtos.AccountQuotaDashboardResponse;
import com.shoebill.gateway.admin.AdminDtos.ApiKeyItemDto;
import com.shoebill.gateway.admin.AdminDtos.CreateKeyReq;
import com.shoebill.gateway.admin.AdminDtos.CreateKeyResp;
import com.shoebill.gateway.admin.AdminDtos.DashboardLiveResponse;
import com.shoebill.gateway.admin.AdminDtos.GatewaySettingsDto;
import com.shoebill.gateway.admin.AdminDtos.GroupModelAllocationDto;
import com.shoebill.gateway.admin.AdminDtos.GroupUpsertReq;
import com.shoebill.gateway.admin.AdminDtos.ModelConfigDto;
import com.shoebill.gateway.admin.AdminDtos.ModelUpsertReq;
import com.shoebill.gateway.admin.AdminDtos.ProviderCreateReq;
import com.shoebill.gateway.admin.AdminDtos.ProviderDto;
import com.shoebill.gateway.admin.AdminDtos.ProviderKeyCreateReq;
import com.shoebill.gateway.admin.AdminDtos.ProviderKeyDto;
import com.shoebill.gateway.admin.AdminDtos.ProviderUpdateReq;
import com.shoebill.gateway.admin.AdminDtos.SettingsUpdateReq;
import com.shoebill.gateway.admin.AdminDtos.StatusUpdateReq;
import com.shoebill.gateway.admin.AdminDtos.UpsertGroupModelsReq;
import com.shoebill.gateway.admin.AdminDtos.UsageRecordsPageDto;
import com.shoebill.gateway.admin.AdminDtos.UserCreateReq;
import com.shoebill.gateway.admin.AdminDtos.UserGroupDto;
import com.shoebill.gateway.admin.AdminDtos.UserItemDto;
import com.shoebill.gateway.admin.AdminDtos.UserUpdateReq;
import com.shoebill.gateway.config.GatewayErrorCodes;
import com.shoebill.gateway.web.BizException;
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

@RestController
@RequestMapping("/admin/api")
public class AdminController {

    private final AdminService adminService;
    private final GroupAdminService groupAdminService;
    private final DashboardService dashboardService;

    public AdminController(
            AdminService adminService,
            GroupAdminService groupAdminService,
            DashboardService dashboardService
    ) {
        this.adminService = adminService;
        this.groupAdminService = groupAdminService;
        this.dashboardService = dashboardService;
    }

    @GetMapping("/dashboard/live")
    public DashboardLiveResponse getDashboardLive(
            @RequestParam(value = "modelId", required = false) Long modelId,
            @RequestParam(value = "groupId", required = false) Long groupId,
            @RequestParam(value = "window", required = false) String window
    ) {
        return dashboardService.getLiveDashboard(modelId, groupId, window);
    }

    @GetMapping("/dashboard/account-quota")
    public AccountQuotaDashboardResponse getAccountQuotaDashboard(
            @RequestParam(value = "providerId", required = false) Long providerId,
            @RequestParam(value = "providerKeyId", required = false) Long providerKeyId,
            @RequestParam(value = "modelId", required = false) Long modelId,
            @RequestParam(value = "window", required = false) String window
    ) {
        return dashboardService.getAccountQuotaDashboard(providerId, providerKeyId, modelId, window);
    }

    @GetMapping("/records")
    public UsageRecordsPageDto getRecords(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize,
            @RequestParam(value = "startTime", required = false) String startTime,
            @RequestParam(value = "endTime", required = false) String endTime,
            @RequestParam(value = "userId", required = false) Long userId,
            @RequestParam(value = "apiKeyId", required = false) Long apiKeyId,
            @RequestParam(value = "groupId", required = false) Long groupId,
            @RequestParam(value = "modelId", required = false) Long modelId,
            @RequestParam(value = "disposition", required = false) String disposition,
            @RequestParam(value = "rejectReason", required = false) String rejectReason,
            @RequestParam(value = "triggerCondition", required = false) String triggerCondition,
            @RequestParam(value = "reasoningEffort", required = false) String reasoningEffort,
            @RequestParam(value = "search", required = false) String search
    ) {
        return adminService.queryRecords(
                page, pageSize, startTime, endTime, userId, apiKeyId, groupId, modelId,
                disposition, rejectReason, triggerCondition, reasoningEffort, search
        );
    }

    // ===== Groups =====

    @GetMapping("/groups")
    public List<UserGroupDto> getGroups() {
        return adminService.listGroups();
    }

    @PostMapping("/groups")
    public UserGroupDto createGroup(@RequestBody GroupUpsertReq req) {
        return adminService.createGroup(req);
    }

    @PutMapping("/groups/{id}")
    public UserGroupDto updateGroup(@PathVariable("id") long id, @RequestBody GroupUpsertReq req) {
        return adminService.updateGroup(id, req);
    }

    @DeleteMapping("/groups/{id}")
    public ResponseEntity<Void> deleteGroup(@PathVariable("id") long id) {
        adminService.deleteGroup(id);
        return ResponseEntity.noContent().build();
    }

    // ===== Group Models =====

    @GetMapping("/group-models")
    public List<GroupModelAllocationDto> getGroupModels(
            @RequestParam(value = "modelId", required = false) Long modelId
    ) {
        return adminService.listGroupModels(modelId);
    }

    @PutMapping("/group-models")
    public List<GroupModelAllocationDto> putGroupModels(@RequestBody UpsertGroupModelsReq req) {
        if (req == null || req.modelId() == null) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "modelId 不能为空");
        }
        return groupAdminService.replaceGroupModels(req.modelId(), req.items());
    }

    // ===== Providers & Keys =====

    @GetMapping("/providers")
    public List<ProviderDto> getProviders() {
        return adminService.listProviders();
    }

    @PostMapping("/providers")
    public ProviderDto createProvider(@RequestBody ProviderCreateReq req) {
        return adminService.createProvider(req);
    }

    @PutMapping("/providers/{id}")
    public ProviderDto updateProvider(@PathVariable("id") long id, @RequestBody ProviderUpdateReq req) {
        return adminService.updateProvider(id, req);
    }

    @DeleteMapping("/providers/{id}")
    public ResponseEntity<Void> deleteProvider(@PathVariable("id") long id) {
        adminService.deleteProvider(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/providers/{providerId}/keys")
    public ProviderKeyDto addProviderKey(
            @PathVariable("providerId") long providerId,
            @RequestBody ProviderKeyCreateReq req
    ) {
        return adminService.addProviderKey(providerId, req);
    }

    @PutMapping("/provider-keys/{keyId}")
    public ProviderKeyDto updateProviderKeyStatus(
            @PathVariable("keyId") long keyId,
            @RequestBody StatusUpdateReq req
    ) {
        return adminService.updateProviderKeyStatus(keyId, req);
    }

    @DeleteMapping("/provider-keys/{keyId}")
    public ResponseEntity<Void> deleteProviderKey(@PathVariable("keyId") long keyId) {
        adminService.deleteProviderKey(keyId);
        return ResponseEntity.noContent().build();
    }

    // ===== Models =====

    @GetMapping("/models")
    public List<ModelConfigDto> getModels() {
        return adminService.listModels();
    }

    @PostMapping("/models")
    public ModelConfigDto createModel(@RequestBody ModelUpsertReq req) {
        return adminService.createModel(req);
    }

    @PutMapping("/models/{id}")
    public ModelConfigDto updateModel(@PathVariable("id") long id, @RequestBody ModelUpsertReq req) {
        return adminService.updateModel(id, req);
    }

    // ===== Users & API Keys =====

    @GetMapping("/users")
    public List<UserItemDto> getUsers() {
        return adminService.listUsers();
    }

    @PostMapping("/users")
    public UserItemDto createUser(@RequestBody UserCreateReq req) {
        return adminService.createUser(req);
    }

    @PutMapping("/users/{id}")
    public UserItemDto updateUser(@PathVariable("id") long id, @RequestBody UserUpdateReq req) {
        return adminService.updateUser(id, req);
    }

    @PostMapping("/keys")
    public CreateKeyResp createKey(@RequestBody CreateKeyReq req) {
        return adminService.createApiKey(req);
    }

    @PutMapping("/keys/{keyId}")
    public ApiKeyItemDto updateKeyStatus(@PathVariable("keyId") long keyId, @RequestBody StatusUpdateReq req) {
        return adminService.updateApiKeyStatus(keyId, req);
    }

    @DeleteMapping("/keys/{keyId}")
    public ResponseEntity<Void> deleteKey(@PathVariable("keyId") long keyId) {
        adminService.deleteApiKey(keyId);
        return ResponseEntity.noContent().build();
    }

    // ===== Settings =====

    @GetMapping("/settings")
    public GatewaySettingsDto getSettings() {
        return adminService.getSettings();
    }

    @PutMapping("/settings")
    public GatewaySettingsDto updateSettings(@RequestBody SettingsUpdateReq req) {
        return adminService.updateSettings(req);
    }
}
