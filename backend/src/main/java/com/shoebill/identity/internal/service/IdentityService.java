package com.shoebill.identity.internal.service;

import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.BizException;
import com.shoebill.consumption.PricingCalculator;
import com.shoebill.consumption.UserQuotaAdminApi;
import com.shoebill.consumption.UserQuotaSummary;
import com.shoebill.identity.AuthenticatedPrincipal;
import com.shoebill.identity.IdentityApi;
import com.shoebill.identity.UserIdentityView;
import com.shoebill.identity.internal.admin.IdentityDtos.ApiKeyItemDto;
import com.shoebill.identity.internal.admin.IdentityDtos.CreateKeyReq;
import com.shoebill.identity.internal.admin.IdentityDtos.CreateKeyResp;
import com.shoebill.identity.internal.admin.IdentityDtos.StatusUpdateReq;
import com.shoebill.identity.internal.admin.IdentityDtos.UserCreateReq;
import com.shoebill.identity.internal.admin.IdentityDtos.UserItemDto;
import com.shoebill.identity.internal.admin.IdentityDtos.UserUpdateReq;
import com.shoebill.identity.internal.entity.ApiKeyRow;
import com.shoebill.identity.internal.entity.UserRow;
import com.shoebill.identity.internal.mapper.ApiKeyMapper;
import com.shoebill.identity.internal.mapper.UserMapper;
import com.shoebill.resourcegroup.ResourceGroupApi;
import com.shoebill.resourcegroup.UserGroupView;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
public class IdentityService implements IdentityApi {

    private final UserMapper userMapper;
    private final ApiKeyMapper apiKeyMapper;
    private final IdentitySnapshotStore snapshotStore;
    private final ResourceGroupApi resourceGroupApi;
    private final UserQuotaAdminApi userQuotaAdminApi;

    public IdentityService(
            UserMapper userMapper,
            ApiKeyMapper apiKeyMapper,
            IdentitySnapshotStore snapshotStore,
            ResourceGroupApi resourceGroupApi,
            UserQuotaAdminApi userQuotaAdminApi
    ) {
        this.userMapper = userMapper;
        this.apiKeyMapper = apiKeyMapper;
        this.snapshotStore = snapshotStore;
        this.resourceGroupApi = resourceGroupApi;
        this.userQuotaAdminApi = userQuotaAdminApi;
    }

    @Override
    public Optional<AuthenticatedPrincipal> authenticateGatewayKey(String plainKey) {
        if (plainKey == null || plainKey.isBlank()) {
            return Optional.empty();
        }
        String hash = CodeGenerator.sha256Hex(plainKey.trim());
        AuthenticatedPrincipal principal = snapshotStore.get().byKeyHash().get(hash);
        if (principal == null || !"active".equals(principal.keyStatus()) || !"active".equals(principal.userStatus())) {
            return Optional.empty();
        }
        return Optional.of(principal);
    }

    @Override
    public Optional<UserIdentityView> findUserById(long userId) {
        return Optional.ofNullable(snapshotStore.get().usersById().get(userId));
    }

    @Override
    public void touchKeyLastUsed(long apiKeyId) {
        if (apiKeyId > 0L) {
            apiKeyMapper.touchLastUsedTime(apiKeyId, TimeFormats.now());
        }
    }

    @Override
    public void reloadNow() {
        snapshotStore.reloadNow();
    }

    public List<UserItemDto> listUsers() {
        Map<Long, UserQuotaSummary> quotas = userQuotaAdminApi.listAllQuotas();
        Map<Long, List<ApiKeyItemDto>> keysByUser = apiKeyMapper.selectAllNonDeleted().stream()
                .map(IdentityService::toKeyDto)
                .collect(Collectors.groupingBy(ApiKeyItemDto::userId));
        return userMapper.selectAll().stream()
                .map(u -> {
                    UserGroupView grp = resourceGroupApi.getUserGroup(u.getId());
                    UserQuotaSummary q = quotas.getOrDefault(u.getId(), userQuotaAdminApi.getOrDefaultQuota(u.getId()));
                    return toUserDto(u, grp, q, keysByUser.getOrDefault(u.getId(), List.of()));
                })
                .toList();
    }

    public UserItemDto createUser(UserCreateReq req) {
        if (req == null || req.username() == null || req.username().isBlank() || req.username().trim().length() > 64) {
            throw invalid("用户名长度须在 1~64 之间");
        }
        if (req.groupId() == null || req.groupId() <= 0L) {
            throw invalid("groupId 必须为正整数");
        }
        UserGroupView grp = resourceGroupApi.getGroupById(req.groupId())
                .orElseThrow(() -> new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "所属用户组不存在"));
        String username = req.username().trim();
        if (userMapper.selectByName(username) != null) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "用户名已存在: " + username);
        }

        String userCode = CodeGenerator.newCode("usr");
        UserRow row = new UserRow();
        row.setUserCode(userCode);
        row.setName(username);
        row.setStatus("active");
        userMapper.insert(row);

        resourceGroupApi.assignUserToGroup(row.getId(), userCode, grp.id());
        UserQuotaSummary quota = userQuotaAdminApi.upsertUserQuota(
                row.getId(), userCode, req.quotaPeriod(), req.quotaLimit(), true);
        snapshotStore.publishReload("users", row.getId());
        return toUserDto(userMapper.selectById(row.getId()), grp, quota, List.of());
    }

    public UserItemDto updateUser(long id, UserUpdateReq req) {
        if (req == null || req.groupId() == null || req.groupId() <= 0L) {
            throw invalid("用户参数或 groupId 无效");
        }
        if (!"active".equals(req.status()) && !"disabled".equals(req.status())) {
            throw invalid("status 仅支持 active 或 disabled");
        }
        UserRow existing = userMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户不存在");
        }
        UserGroupView grp = resourceGroupApi.getGroupById(req.groupId())
                .orElseThrow(() -> new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "所属用户组不存在"));

        userMapper.updateStatus(id, req.status());
        String userCode = existing.getUserCode() == null ? "usr_" + id : existing.getUserCode();
        resourceGroupApi.assignUserToGroup(id, userCode, grp.id());
        UserQuotaSummary quota = userQuotaAdminApi.upsertUserQuota(
                id, userCode, req.quotaPeriod(), req.quotaLimit(), Boolean.TRUE.equals(req.resetWindow()));
        snapshotStore.publishReload("users", id);

        List<ApiKeyItemDto> keys = apiKeyMapper.selectByUserId(id).stream()
                .filter(k -> !"deleted".equals(k.getStatus()))
                .map(IdentityService::toKeyDto)
                .toList();
        return toUserDto(userMapper.selectById(id), grp, quota, keys);
    }

    public CreateKeyResp createApiKey(CreateKeyReq req) {
        if (req == null || req.userId() == null || req.userId() <= 0L) {
            throw invalid("userId 必须为正整数");
        }
        if (req.name() == null || req.name().isBlank() || req.name().trim().length() > 64) {
            throw invalid("Key 名称长度须在 1~64 之间");
        }
        if (userMapper.selectById(req.userId()) == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户不存在");
        }
        String plain = CodeGenerator.newGatewayPlainKey();
        String prefix = plain.substring(0, 12);
        String hash = CodeGenerator.sha256Hex(plain);

        ApiKeyRow row = new ApiKeyRow();
        row.setApiKeyCode(CodeGenerator.newCode("key"));
        row.setUserId(req.userId());
        row.setName(req.name().trim());
        row.setKeyPrefix(prefix);
        row.setKeyHash(hash);
        row.setStatus("active");
        apiKeyMapper.insert(row);
        snapshotStore.publishReload("api_keys", row.getId());
        ApiKeyRow saved = apiKeyMapper.selectById(row.getId());
        return new CreateKeyResp(toKeyDto(saved == null ? row : saved), plain);
    }

    public ApiKeyItemDto updateApiKeyStatus(long keyId, StatusUpdateReq req) {
        if (req == null || (!"active".equals(req.status()) && !"disabled".equals(req.status()))) {
            throw invalid("status 仅支持 active 或 disabled");
        }
        ApiKeyRow existing = apiKeyMapper.selectById(keyId);
        if (existing == null || "deleted".equals(existing.getStatus())) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "网关 Key 不存在");
        }
        apiKeyMapper.updateStatus(keyId, req.status());
        snapshotStore.publishReload("api_keys", keyId);
        return toKeyDto(apiKeyMapper.selectById(keyId));
    }

    public void deleteApiKey(long keyId) {
        ApiKeyRow existing = apiKeyMapper.selectById(keyId);
        if (existing == null || "deleted".equals(existing.getStatus())) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "网关 Key 不存在");
        }
        apiKeyMapper.updateStatus(keyId, "deleted");
        snapshotStore.publishReload("api_keys", keyId);
    }

    private static ApiKeyItemDto toKeyDto(ApiKeyRow k) {
        return new ApiKeyItemDto(
                k.getId(),
                k.getUserId(),
                k.getApiKeyCode(),
                k.getName(),
                k.getKeyPrefix(),
                k.getStatus(),
                TimeFormats.format(k.getCreateTime()),
                TimeFormats.format(k.getLastUsedTime())
        );
    }

    private static UserItemDto toUserDto(
            UserRow u,
            UserGroupView grp,
            UserQuotaSummary q,
            List<ApiKeyItemDto> keys
    ) {
        return new UserItemDto(
                u.getId(),
                u.getUserCode(),
                u.getName(),
                grp.id(),
                grp.name(),
                u.getStatus(),
                q == null ? null : q.quotaPeriod(),
                q == null ? null : q.quotaLimit(),
                q == null ? PricingCalculator.ZERO_USD : q.quotaUsed(),
                q == null ? null : q.quotaWindowStartTime(),
                q == null ? null : q.nextResetTime(),
                keys
        );
    }

    private static BizException invalid(String msg) {
        return new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, msg);
    }
}
