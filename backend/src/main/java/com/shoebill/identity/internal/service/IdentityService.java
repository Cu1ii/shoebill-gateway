package com.shoebill.identity.internal.service;

import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.util.CodeGenerator;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.BizException;
import com.shoebill.consumption.api.PricingCalculator;
import com.shoebill.consumption.api.UserQuotaAdminApi;
import com.shoebill.consumption.dto.UserQuotaSummary;
import com.shoebill.identity.dto.AuthenticatedPrincipal;
import com.shoebill.identity.api.IdentityApi;
import com.shoebill.identity.dto.UserIdentityView;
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
import com.shoebill.resourcegroup.api.ResourceGroupApi;
import com.shoebill.resourcegroup.dto.UserGroupView;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 身份与用户/API Key 核心服务，实现 {@link IdentityApi} 并支撑管理后台的用户与密钥管理。
 * <p>核心职责与不变量：</p>
 * <ul>
 *   <li><b>网关 Key 鉴权</b>：对明文 Key 计算 SHA-256 哈希后查询内存快照索引，仅当 Key 状态与所属用户状态均为 {@code active} 时放行；</li>
 *   <li><b>明文密钥单次生成与脱敏存储</b>：创建 Key 时随机生成明文，仅落库前 12 位前缀（{@code keyPrefix}）与 SHA-256 哈希（{@code keyHash}），
 *       明文仅在创建响应中返回一次，后续 DTO 绝不携带明文或完整哈希；删除采用 {@code deleted} 状态软删除；</li>
 *   <li><b>快照热加载协同</b>：用户或 Key 发生写操作后调用 {@link IdentitySnapshotStore#publishReload} 立即刷新本地快照并广播变更，保证集群视图最终一致。</li>
 * </ul>
 */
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

    /** 查询全量用户目录，聚合各用户所属用户组、配额摘要及未删除的 API Key 列表（不含明文与哈希）。 */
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

    /** 创建网关 API Key：生成一次性明文，仅持久化前 12 位前缀与 SHA-256 哈希，并触发热加载后返回明文。 */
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
