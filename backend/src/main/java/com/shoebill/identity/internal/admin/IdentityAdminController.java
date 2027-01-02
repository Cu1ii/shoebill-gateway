package com.shoebill.identity.internal.admin;

import com.shoebill.identity.internal.admin.IdentityDtos.ApiKeyItemDto;
import com.shoebill.identity.internal.admin.IdentityDtos.CreateKeyReq;
import com.shoebill.identity.internal.admin.IdentityDtos.CreateKeyResp;
import com.shoebill.identity.internal.admin.IdentityDtos.StatusUpdateReq;
import com.shoebill.identity.internal.admin.IdentityDtos.UserCreateReq;
import com.shoebill.identity.internal.admin.IdentityDtos.UserItemDto;
import com.shoebill.identity.internal.admin.IdentityDtos.UserUpdateReq;
import com.shoebill.identity.internal.service.IdentityService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 身份与用户/API Key 管理后台接口（{@code /admin/api}）。
 * <p>提供全量用户目录查询（含用户组、配额与各用户非删除 Key 列表）、用户创建/状态与配额更新，
 * 以及 API Key 创建、启停和软删除；明文密钥仅在创建接口的响应中返回一次，后续查询只暴露脱敏前缀。</p>
 */
@RestController
@RequestMapping("/admin/api")
public class IdentityAdminController {

    private final IdentityService identityService;

    public IdentityAdminController(IdentityService identityService) {
        this.identityService = identityService;
    }

    /** 查询全量用户目录，聚合用户组、配额摘要及名下未删除的 API Key 列表。 */
    @GetMapping("/users")
    public List<UserItemDto> getUsers() {
        return identityService.listUsers();
    }

    @PostMapping("/users")
    public UserItemDto createUser(@RequestBody UserCreateReq req) {
        return identityService.createUser(req);
    }

    @PutMapping("/users/{id}")
    public UserItemDto updateUser(@PathVariable("id") long id, @RequestBody UserUpdateReq req) {
        return identityService.updateUser(id, req);
    }

    /** 为用户创建网关 API Key；明文密钥仅在本响应中返回一次，库中只保存哈希与前缀。 */
    @PostMapping("/keys")
    public CreateKeyResp createKey(@RequestBody CreateKeyReq req) {
        return identityService.createApiKey(req);
    }

    @PutMapping("/keys/{keyId}")
    public ApiKeyItemDto updateKeyStatus(@PathVariable("keyId") long keyId, @RequestBody StatusUpdateReq req) {
        return identityService.updateApiKeyStatus(keyId, req);
    }

    @DeleteMapping("/keys/{keyId}")
    public ResponseEntity<Void> deleteKey(@PathVariable("keyId") long keyId) {
        identityService.deleteApiKey(keyId);
        return ResponseEntity.noContent().build();
    }
}
