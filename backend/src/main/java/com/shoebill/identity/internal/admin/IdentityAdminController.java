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

@RestController
@RequestMapping("/admin/api")
public class IdentityAdminController {

    private final IdentityService identityService;

    public IdentityAdminController(IdentityService identityService) {
        this.identityService = identityService;
    }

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
