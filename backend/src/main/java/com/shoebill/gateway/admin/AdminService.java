package com.shoebill.gateway.admin;

import com.shoebill.gateway.admin.AdminDtos.ApiKeyItemDto;
import com.shoebill.gateway.admin.AdminDtos.CreateKeyReq;
import com.shoebill.gateway.admin.AdminDtos.CreateKeyResp;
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
import com.shoebill.gateway.admin.AdminDtos.UsageRecordDto;
import com.shoebill.gateway.admin.AdminDtos.UsageRecordsPageDto;
import com.shoebill.gateway.admin.AdminDtos.UserCreateReq;
import com.shoebill.gateway.admin.AdminDtos.UserGroupDto;
import com.shoebill.gateway.admin.AdminDtos.UserItemDto;
import com.shoebill.gateway.admin.AdminDtos.UserUpdateReq;
import com.shoebill.gateway.config.GatewayErrorCodes;
import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.mapper.ApiKeyMapper;
import com.shoebill.gateway.mapper.GatewaySettingMapper;
import com.shoebill.gateway.mapper.GroupModelMapper;
import com.shoebill.gateway.mapper.ModelMapper;
import com.shoebill.gateway.mapper.ProviderKeyMapper;
import com.shoebill.gateway.mapper.ProviderMapper;
import com.shoebill.gateway.mapper.UsageRecordMapper;
import com.shoebill.gateway.mapper.UserGroupMapper;
import com.shoebill.gateway.mapper.UserMapper;
import com.shoebill.gateway.mapper.entity.ApiKeyRow;
import com.shoebill.gateway.mapper.entity.GroupModelRow;
import com.shoebill.gateway.mapper.entity.ModelRow;
import com.shoebill.gateway.mapper.entity.ProviderKeyRow;
import com.shoebill.gateway.mapper.entity.ProviderRow;
import com.shoebill.gateway.mapper.entity.UsageRecordQuery;
import com.shoebill.gateway.mapper.entity.UsageRecordRow;
import com.shoebill.gateway.mapper.entity.UserGroupRow;
import com.shoebill.gateway.mapper.entity.UserRow;
import com.shoebill.gateway.proxy.ChatAdmissionService;
import com.shoebill.gateway.proxy.ChatStreamSession;
import com.shoebill.gateway.proxy.TokenSettlementMath;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.GroupPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.UserIdentity;
import com.shoebill.gateway.web.BizException;
import com.shoebill.ratelimiter.QuotaCommand;
import com.shoebill.ratelimiter.RateLimiterFacade;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Service;

@Service
public class AdminService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final UserGroupMapper userGroupMapper;
    private final UserMapper userMapper;
    private final ApiKeyMapper apiKeyMapper;
    private final ProviderMapper providerMapper;
    private final ProviderKeyMapper providerKeyMapper;
    private final ModelMapper modelMapper;
    private final GroupModelMapper groupModelMapper;
    private final GatewaySettingMapper gatewaySettingMapper;
    private final UsageRecordMapper usageRecordMapper;
    private final AdminRequestValidator validator;
    private final ConfigSnapshotStore snapshotStore;
    private final RateLimiterFacade rateLimiterFacade;
    private final RedissonClient redissonClient;
    private final ShoebillProperties properties;

    public AdminService(
            UserGroupMapper userGroupMapper,
            UserMapper userMapper,
            ApiKeyMapper apiKeyMapper,
            ProviderMapper providerMapper,
            ProviderKeyMapper providerKeyMapper,
            ModelMapper modelMapper,
            GroupModelMapper groupModelMapper,
            GatewaySettingMapper gatewaySettingMapper,
            UsageRecordMapper usageRecordMapper,
            AdminRequestValidator validator,
            ConfigSnapshotStore snapshotStore,
            RateLimiterFacade rateLimiterFacade,
            RedissonClient redissonClient,
            ShoebillProperties properties
    ) {
        this.userGroupMapper = userGroupMapper;
        this.userMapper = userMapper;
        this.apiKeyMapper = apiKeyMapper;
        this.providerMapper = providerMapper;
        this.providerKeyMapper = providerKeyMapper;
        this.modelMapper = modelMapper;
        this.groupModelMapper = groupModelMapper;
        this.gatewaySettingMapper = gatewaySettingMapper;
        this.usageRecordMapper = usageRecordMapper;
        this.validator = validator;
        this.snapshotStore = snapshotStore;
        this.rateLimiterFacade = rateLimiterFacade;
        this.redissonClient = redissonClient;
        this.properties = properties;
    }

    // ===== Groups =====

    public List<UserGroupDto> listGroups() {
        List<UserGroupRow> groups = userGroupMapper.selectAll();
        Map<Long, Long> memberCounts = new HashMap<>();
        for (UserRow u : userMapper.selectAll()) {
            memberCounts.merge(u.getGroupId(), 1L, Long::sum);
        }
        return groups.stream()
                .map(g -> toGroupDto(g, memberCounts.getOrDefault(g.getId(), 0L)))
                .toList();
    }

    public UserGroupDto createGroup(GroupUpsertReq req) {
        if (req == null || req.defaultUserQueueLimit() == null) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "用户组参数不能为空");
        }
        validator.validateGroupUpsert(req.name(), req.defaultUserQueueLimit());
        String trimmed = req.name().trim();
        if (userGroupMapper.selectByName(trimmed) != null) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "用户组名称已存在: " + trimmed);
        }
        UserGroupRow row = new UserGroupRow();
        row.setName(trimmed);
        row.setIsDefault(0);
        row.setDefaultUserQueueLimit(req.defaultUserQueueLimit());
        userGroupMapper.insert(row);
        reloadAndBroadcast("user_groups", row.getId());
        UserGroupRow saved = userGroupMapper.selectById(row.getId());
        return toGroupDto(saved == null ? row : saved, 0L);
    }

    public UserGroupDto updateGroup(long id, GroupUpsertReq req) {
        if (req == null || req.defaultUserQueueLimit() == null) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "用户组参数不能为空");
        }
        validator.validateGroupUpsert(req.name(), req.defaultUserQueueLimit());
        UserGroupRow existing = userGroupMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户组不存在");
        }
        String trimmed = req.name().trim();
        UserGroupRow dup = userGroupMapper.selectByName(trimmed);
        if (dup != null && !dup.getId().equals(id)) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "用户组名称已存在: " + trimmed);
        }
        existing.setName(trimmed);
        existing.setDefaultUserQueueLimit(req.defaultUserQueueLimit());
        userGroupMapper.updateById(existing);
        reloadAndBroadcast("user_groups", id);
        long count = userMapper.countByGroupId(id);
        return toGroupDto(userGroupMapper.selectById(id), count);
    }

    public void deleteGroup(long id) {
        UserGroupRow existing = userGroupMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户组不存在");
        }
        if (existing.getIsDefault() != null && existing.getIsDefault() == 1) {
            throw new BizException(400, GatewayErrorCodes.DELETE_PROTECTED, "内置默认组禁止删除");
        }
        if (userMapper.countByGroupId(id) > 0L) {
            throw new BizException(400, GatewayErrorCodes.DELETE_PROTECTED, "该组下仍有成员，无法删除");
        }
        groupModelMapper.deleteByGroupId(id);
        userGroupMapper.deleteById(id);
        reloadAndBroadcast("user_groups", id);
    }

    // ===== Group Models =====

    public List<GroupModelAllocationDto> listGroupModels(Long modelId) {
        List<GroupModelRow> rows = modelId != null
                ? groupModelMapper.selectByModelId(modelId)
                : groupModelMapper.selectAll();
        Map<Long, String> groupNames = userGroupMapper.selectAll().stream()
                .collect(Collectors.toMap(UserGroupRow::getId, UserGroupRow::getName, (a, b) -> a));
        Map<Long, String> modelCodes = modelMapper.selectAll().stream()
                .collect(Collectors.toMap(ModelRow::getId, ModelRow::getModelCode, (a, b) -> a));
        return rows.stream()
                .map(r -> new GroupModelAllocationDto(
                        r.getId(),
                        r.getGroupId(),
                        groupNames.getOrDefault(r.getGroupId(), "未知组"),
                        r.getModelId(),
                        modelCodes.getOrDefault(r.getModelId(), "unknown"),
                        r.getCapacityPercent(),
                        r.getUserConcurrencyLimit(),
                        r.getUserQueueLimit()
                ))
                .toList();
    }

    // ===== Providers & Keys =====

    public List<ProviderDto> listProviders() {
        List<ProviderRow> providers = providerMapper.selectAll();
        Map<Long, List<ProviderKeyDto>> keysByProvider = providerKeyMapper.selectAll().stream()
                .map(AdminService::toProviderKeyDto)
                .collect(Collectors.groupingBy(ProviderKeyDto::providerId));
        return providers.stream()
                .map(p -> toProviderDto(p, keysByProvider.getOrDefault(p.getId(), List.of())))
                .toList();
    }

    public ProviderDto createProvider(ProviderCreateReq req) {
        validator.validateProviderCreate(req);
        String trimmed = req.name().trim();
        if (providerMapper.selectByName(trimmed) != null) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "供应商名称已存在: " + trimmed);
        }
        ProviderRow row = new ProviderRow();
        row.setName(trimmed);
        row.setProtocol("openai_compatible");
        row.setBaseUrl(req.baseUrl().trim());
        row.setSupportsCancel(Boolean.TRUE.equals(req.supportsCancel()) ? 1 : 0);
        row.setStatus("active");
        providerMapper.insert(row);
        reloadAndBroadcast("providers", row.getId());
        ProviderRow saved = providerMapper.selectById(row.getId());
        return toProviderDto(saved == null ? row : saved, List.of());
    }

    public ProviderDto updateProvider(long id, ProviderUpdateReq req) {
        validator.validateProviderUpdate(req);
        ProviderRow existing = providerMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "供应商不存在");
        }
        String trimmed = req.name().trim();
        ProviderRow dup = providerMapper.selectByName(trimmed);
        if (dup != null && !dup.getId().equals(id)) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "供应商名称已存在: " + trimmed);
        }
        existing.setName(trimmed);
        existing.setBaseUrl(req.baseUrl().trim());
        existing.setSupportsCancel(Boolean.TRUE.equals(req.supportsCancel()) ? 1 : 0);
        existing.setStatus(req.status());
        providerMapper.updateById(existing);
        reloadAndBroadcast("providers", id);
        List<ProviderKeyDto> keys = providerKeyMapper.selectByProviderId(id).stream()
                .map(AdminService::toProviderKeyDto)
                .toList();
        return toProviderDto(providerMapper.selectById(id), keys);
    }

    public void deleteProvider(long id) {
        ProviderRow existing = providerMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "供应商不存在");
        }
        if (modelMapper.countActiveByProviderId(id) > 0L) {
            throw new BizException(400, GatewayErrorCodes.DELETE_PROTECTED, "仍有启用模型引用该供应商，请先停用相关模型");
        }
        providerKeyMapper.deleteByProviderId(id);
        providerMapper.deleteById(id);
        reloadAndBroadcast("providers", id);
    }

    public ProviderKeyDto addProviderKey(long providerId, ProviderKeyCreateReq req) {
        validator.validateProviderKeyCreate(req);
        if (providerMapper.selectById(providerId) == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "供应商不存在");
        }
        ProviderKeyRow row = new ProviderKeyRow();
        row.setProviderId(providerId);
        String keyName = (req.name() != null && !req.name().isBlank())
                ? req.name().trim()
                : "key-" + System.currentTimeMillis();
        row.setName(keyName);
        row.setApiKey(req.apiKey().trim());
        row.setStatus("active");
        providerKeyMapper.insert(row);
        reloadAndBroadcast("provider_keys", row.getId());
        ProviderKeyRow saved = providerKeyMapper.selectById(row.getId());
        return toProviderKeyDto(saved == null ? row : saved);
    }

    public ProviderKeyDto updateProviderKeyStatus(long keyId, StatusUpdateReq req) {
        validator.validateStatusOnly(req);
        ProviderKeyRow existing = providerKeyMapper.selectById(keyId);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "上游 Key 不存在");
        }
        providerKeyMapper.updateStatusById(keyId, req.status());
        reloadAndBroadcast("provider_keys", keyId);
        return toProviderKeyDto(providerKeyMapper.selectById(keyId));
    }

    public void deleteProviderKey(long keyId) {
        ProviderKeyRow existing = providerKeyMapper.selectById(keyId);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "上游 Key 不存在");
        }
        providerKeyMapper.deleteById(keyId);
        reloadAndBroadcast("provider_keys", keyId);
    }

    // ===== Models =====

    public List<ModelConfigDto> listModels() {
        Map<Long, ProviderRow> providers = providerMapper.selectAll().stream()
                .collect(Collectors.toMap(ProviderRow::getId, p -> p, (a, b) -> a));
        return modelMapper.selectAll().stream()
                .map(m -> toModelDto(m, providers.get(m.getProviderId())))
                .toList();
    }

    public ModelConfigDto createModel(ModelUpsertReq req) {
        validator.validateModelUpsert(req);
        ProviderRow provider = providerMapper.selectById(req.providerId());
        if (provider == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "所属供应商不存在");
        }
        String code = req.modelCode().trim();
        if (modelMapper.selectByModelCode(code) != null) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "模型编码已存在: " + code);
        }
        ModelRow row = new ModelRow();
        row.setModelCode(code);
        row.setProviderId(req.providerId());
        row.setUpstreamModel(req.upstreamModel().trim());
        row.setTotalConcurrency(req.totalConcurrency());
        row.setTotalRpm(req.totalRpm());
        row.setTotalTpm(req.totalTpm());
        row.setMaxOutputTokens(req.maxOutputTokens());
        row.setMaxExecSeconds(req.maxExecSeconds());
        row.setDefaultUserConcurrency(req.defaultUserConcurrency());
        row.setMaxWaitSeconds(req.maxWaitSeconds());
        BigDecimal inPrice = normalizePriceForStore(req.inputPricePerMillion(), TokenSettlementMath.ZERO_USD);
        BigDecimal cachedPrice = normalizePriceForStore(req.cachedInputPricePerMillion(), inPrice);
        BigDecimal outPrice = normalizePriceForStore(req.outputPricePerMillion(), TokenSettlementMath.ZERO_USD);
        row.setInputPricePerMillion(inPrice);
        row.setCachedInputPricePerMillion(cachedPrice);
        row.setOutputPricePerMillion(outPrice);
        row.setStatus(req.status());
        modelMapper.insert(row);
        reloadAndBroadcast("models", row.getId());
        return toModelDto(modelMapper.selectById(row.getId()), provider);
    }

    public ModelConfigDto updateModel(long id, ModelUpsertReq req) {
        validator.validateModelUpsert(req);
        ModelRow existing = modelMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "模型不存在");
        }
        ProviderRow provider = providerMapper.selectById(req.providerId());
        if (provider == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "所属供应商不存在");
        }
        String code = req.modelCode().trim();
        ModelRow dup = modelMapper.selectByModelCode(code);
        if (dup != null && !dup.getId().equals(id)) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "模型编码已存在: " + code);
        }
        existing.setModelCode(code);
        existing.setProviderId(req.providerId());
        existing.setUpstreamModel(req.upstreamModel().trim());
        existing.setTotalConcurrency(req.totalConcurrency());
        existing.setTotalRpm(req.totalRpm());
        existing.setTotalTpm(req.totalTpm());
        existing.setMaxOutputTokens(req.maxOutputTokens());
        existing.setMaxExecSeconds(req.maxExecSeconds());
        existing.setDefaultUserConcurrency(req.defaultUserConcurrency());
        existing.setMaxWaitSeconds(req.maxWaitSeconds());
        BigDecimal inPrice = normalizePriceForStore(req.inputPricePerMillion(), TokenSettlementMath.ZERO_USD);
        BigDecimal cachedPrice = normalizePriceForStore(req.cachedInputPricePerMillion(), inPrice);
        BigDecimal outPrice = normalizePriceForStore(req.outputPricePerMillion(), TokenSettlementMath.ZERO_USD);
        existing.setInputPricePerMillion(inPrice);
        existing.setCachedInputPricePerMillion(cachedPrice);
        existing.setOutputPricePerMillion(outPrice);
        existing.setStatus(req.status());
        modelMapper.updateById(existing);
        reloadAndBroadcast("models", id);
        return toModelDto(modelMapper.selectById(id), provider);
    }

    // ===== Users & API Keys =====

    public List<UserItemDto> listUsers() {
        Map<Long, String> groupNames = userGroupMapper.selectAll().stream()
                .collect(Collectors.toMap(UserGroupRow::getId, UserGroupRow::getName, (a, b) -> a));
        Map<Long, List<ApiKeyItemDto>> keysByUser = apiKeyMapper.selectAllNonDeleted().stream()
                .map(AdminService::toApiKeyDto)
                .collect(Collectors.groupingBy(ApiKeyItemDto::userId));
        return userMapper.selectAll().stream()
                .map(u -> toUserDto(u, groupNames.getOrDefault(u.getGroupId(), "默认组"),
                        keysByUser.getOrDefault(u.getId(), List.of())))
                .toList();
    }

    public UserItemDto createUser(UserCreateReq req) {
        validator.validateUserCreate(req);
        UserGroupRow group = userGroupMapper.selectById(req.groupId());
        if (group == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户组不存在");
        }
        String username = req.username().trim();
        if (userMapper.selectByName(username) != null) {
            throw new BizException(409, GatewayErrorCodes.DUPLICATE_RESOURCE, "用户名已存在: " + username);
        }
        LocalDateTime now = LocalDateTime.now(SHANGHAI).withNano(0);
        BigDecimal normalizedLimit = normalizeQuotaLimitForStore(req.quotaLimit());
        UserRow row = new UserRow();
        row.setName(username);
        row.setGroupId(req.groupId());
        row.setStatus("active");
        row.setQuotaLimit(normalizedLimit);
        row.setQuotaPeriod(req.quotaPeriod());
        row.setQuotaWindowStartTime(now);
        row.setQuotaUsed(TokenSettlementMath.ZERO_USD);
        userMapper.insert(row);

        long periodMs = ChatStreamSession.resolvePeriodMs(req.quotaPeriod());
        long startMs = now.atZone(SHANGHAI).toInstant().toEpochMilli();
        rateLimiterFacade.quota(new QuotaCommand(
                "reset",
                row.getId(),
                normalizedLimit == null ? -1L : TokenSettlementMath.usdToMicro(normalizedLimit),
                periodMs,
                startMs,
                0L,
                0L
        ));
        reloadAndBroadcast("users", row.getId());
        return toUserDto(userMapper.selectById(row.getId()), group.getName(), List.of());
    }

    public UserItemDto updateUser(long id, UserUpdateReq req) {
        validator.validateUserUpdate(req);
        UserRow existing = userMapper.selectById(id);
        if (existing == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户不存在");
        }
        UserGroupRow group = userGroupMapper.selectById(req.groupId());
        if (group == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户组不存在");
        }
        boolean reset = Boolean.TRUE.equals(req.resetWindow());
        BigDecimal normalizedLimit = normalizeQuotaLimitForStore(req.quotaLimit());
        LocalDateTime now = LocalDateTime.now(SHANGHAI).withNano(0);
        existing.setGroupId(req.groupId());
        existing.setStatus(req.status());
        existing.setQuotaPeriod(req.quotaPeriod());
        existing.setQuotaLimit(normalizedLimit);
        if (reset) {
            existing.setQuotaWindowStartTime(now);
            existing.setQuotaUsed(TokenSettlementMath.ZERO_USD);
        }
        userMapper.updateById(existing);

        long periodMs = ChatStreamSession.resolvePeriodMs(req.quotaPeriod());
        long limitMicroForRedis = normalizedLimit == null ? -1L : TokenSettlementMath.usdToMicro(normalizedLimit);
        if (reset) {
            long startMs = now.atZone(SHANGHAI).toInstant().toEpochMilli();
            rateLimiterFacade.quota(new QuotaCommand("reset", id, limitMicroForRedis, periodMs, startMs, 0L, 0L));
        } else {
            RMap<String, String> map = redissonClient.getMap("shoebill:user_quota:" + id, StringCodec.INSTANCE);
            if (map.isExists()) {
                map.put("quota_limit_micro", String.valueOf(limitMicroForRedis));
                map.put("period_ms", String.valueOf(periodMs));
            }
        }
        reloadAndBroadcast("users", id);
        List<ApiKeyItemDto> keys = apiKeyMapper.selectAllNonDeleted().stream()
                .filter(k -> k.getUserId().equals(id))
                .map(AdminService::toApiKeyDto)
                .toList();
        return toUserDto(userMapper.selectById(id), group.getName(), keys);
    }

    public CreateKeyResp createApiKey(CreateKeyReq req) {
        validator.validateKeyCreate(req);
        if (userMapper.selectById(req.userId()) == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "用户不存在");
        }
        byte[] entropy = new byte[24];
        SECURE_RANDOM.nextBytes(entropy);
        String hex = HexFormat.of().formatHex(entropy);
        String plainKey = "sb-sk-" + hex;
        String keyPrefix = "sb-sk-" + hex.substring(0, 4) + "..." + hex.substring(hex.length() - 4);
        String keyHash = ChatAdmissionService.sha256Hex(plainKey);

        ApiKeyRow row = new ApiKeyRow();
        row.setUserId(req.userId());
        row.setName(req.name().trim());
        row.setKeyPrefix(keyPrefix);
        row.setKeyHash(keyHash);
        row.setStatus("active");
        apiKeyMapper.insert(row);
        reloadAndBroadcast("api_keys", row.getId());
        return new CreateKeyResp(toApiKeyDto(apiKeyMapper.selectById(row.getId())), plainKey);
    }

    public ApiKeyItemDto updateApiKeyStatus(long keyId, StatusUpdateReq req) {
        validator.validateStatusOnly(req);
        ApiKeyRow existing = apiKeyMapper.selectById(keyId);
        if (existing == null || "deleted".equals(existing.getStatus())) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "API Key 不存在或已删除");
        }
        apiKeyMapper.updateStatusById(keyId, req.status());
        reloadAndBroadcast("api_keys", keyId);
        return toApiKeyDto(apiKeyMapper.selectById(keyId));
    }

    public void deleteApiKey(long keyId) {
        ApiKeyRow existing = apiKeyMapper.selectById(keyId);
        if (existing == null || "deleted".equals(existing.getStatus())) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "API Key 不存在或已删除");
        }
        apiKeyMapper.updateStatusById(keyId, "deleted");
        reloadAndBroadcast("api_keys", keyId);
    }

    // ===== Settings =====

    public GatewaySettingsDto getSettings() {
        GatewayConfigSnapshot snap = snapshotStore.get();
        return toSettingsDto(snap);
    }

    public GatewaySettingsDto updateSettings(SettingsUpdateReq req) {
        validator.validateSettingUpdate(req);
        Map<String, Object> patch = req.toMap();
        for (Map.Entry<String, Object> entry : patch.entrySet()) {
            String key = entry.getKey();
            String val = entry.getValue() instanceof String s ? s.trim() : String.valueOf(entry.getValue());
            gatewaySettingMapper.updateValueByKey(key, val);
        }
        reloadAndBroadcast("gateway_settings", 0L);
        return toSettingsDto(snapshotStore.get());
    }

    // ===== Usage Records =====

    public UsageRecordsPageDto queryRecords(
            int page,
            int pageSize,
            String startTimeStr,
            String endTimeStr,
            Long userId,
            Long apiKeyId,
            Long groupId,
            Long modelId,
            String disposition,
            String rejectReason,
            String triggerCondition,
            String search
    ) {
        return queryRecords(
                page, pageSize, startTimeStr, endTimeStr, userId, apiKeyId, groupId, modelId,
                disposition, rejectReason, triggerCondition, null, search
        );
    }

    public UsageRecordsPageDto queryRecords(
            int page,
            int pageSize,
            String startTimeStr,
            String endTimeStr,
            Long userId,
            Long apiKeyId,
            Long groupId,
            Long modelId,
            String disposition,
            String rejectReason,
            String triggerCondition,
            String reasoningEffort,
            String search
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(200, Math.max(1, pageSize));
        int offset = (safePage - 1) * safeSize;

        GatewayConfigSnapshot snap = snapshotStore.get();
        Map<Long, ApiKeyRow> allKeys = apiKeyMapper.selectAll().stream()
                .collect(Collectors.toMap(ApiKeyRow::getId, k -> k, (a, b) -> a));

        String normalizedSearch = blankToNull(search);
        UsageRecordQuery q = new UsageRecordQuery();
        q.setStartTime(parseDateTimeOrNull(startTimeStr));
        q.setEndTime(parseDateTimeOrNull(endTimeStr));
        q.setUserId(userId);
        q.setApiKeyId(apiKeyId);
        q.setGroupId(groupId);
        q.setModelId(modelId);
        q.setDisposition(blankToNull(disposition));
        q.setRejectReason(blankToNull(rejectReason));
        q.setTriggerCondition(blankToNull(triggerCondition));
        q.setReasoningEffort(blankToNull(reasoningEffort));
        q.setSearch(normalizedSearch);
        if (normalizedSearch != null) {
            String lowerSearch = normalizedSearch.toLowerCase(java.util.Locale.ROOT);
            List<Long> matchedUserIds = snap.byUserId().values().stream()
                    .filter(u -> u.username() != null
                            && u.username().toLowerCase(java.util.Locale.ROOT).contains(lowerSearch))
                    .map(UserIdentity::userId)
                    .toList();
            List<Long> matchedApiKeyIds = allKeys.values().stream()
                    .filter(k -> (k.getKeyPrefix() != null
                                    && k.getKeyPrefix().toLowerCase(java.util.Locale.ROOT).contains(lowerSearch))
                            || (k.getName() != null
                                    && k.getName().toLowerCase(java.util.Locale.ROOT).contains(lowerSearch)))
                    .map(ApiKeyRow::getId)
                    .toList();
            q.setMatchedUserIds(matchedUserIds);
            q.setMatchedApiKeyIds(matchedApiKeyIds);
        }
        q.setOffset(offset);
        q.setPageSize(safeSize);

        long total = usageRecordMapper.countPage(q);
        List<UsageRecordRow> rows = total > 0L ? usageRecordMapper.selectPage(q) : List.of();

        List<UsageRecordDto> items = new ArrayList<>(rows.size());
        for (UsageRecordRow r : rows) {
            UserIdentity user = r.getUserId() == null ? null : snap.byUserId().get(r.getUserId());
            GroupPolicy group = r.getGroupId() == null ? null : snap.byGroupId().get(r.getGroupId());
            ModelPolicy model = r.getModelId() == null ? null : snap.byModelId().get(r.getModelId());
            ApiKeyRow key = r.getApiKeyId() == null ? null : allKeys.get(r.getApiKeyId());

            String username = user != null ? user.username() : (r.getUserId() == null ? "—" : "用户#" + r.getUserId());
            String keyPrefix = key != null ? key.getKeyPrefix() : (r.getApiKeyId() == null ? "—" : "Key#" + r.getApiKeyId());
            String groupName = group != null ? group.name() : (r.getGroupId() == null ? "—" : "组#" + r.getGroupId());
            String providerName = model != null ? model.providerName() : "—";
            Boolean supportsCancel = model != null ? model.supportsCancel() : null;
            int httpStatus = mapHttpStatus(r.getDisposition(), r.getRejectReason());
            String errorCode = mapErrorCode(r.getDisposition(), r.getRejectReason());

            items.add(new UsageRecordDto(
                    r.getId(),
                    r.getRequestId(),
                    formatDt(r.getCreateTime()),
                    r.getFinishTime() == null ? formatDt(r.getCreateTime()) : formatDt(r.getFinishTime()),
                    r.getUserId(),
                    username,
                    r.getApiKeyId(),
                    keyPrefix,
                    r.getGroupId(),
                    groupName,
                    r.getModelId(),
                    r.getModelCode(),
                    providerName,
                    r.getReasoningEffort(),
                    r.getDisposition(),
                    r.getRejectReason(),
                    r.getTriggerCondition(),
                    httpStatus,
                    errorCode,
                    r.getQueueWaitMs() == null ? 0L : r.getQueueWaitMs(),
                    r.getExecDurationMs() == null ? 0L : r.getExecDurationMs(),
                    r.getInputTokens() == null ? 0L : r.getInputTokens(),
                    r.getCachedInputTokens() == null ? 0L : r.getCachedInputTokens(),
                    r.getOutputTokens() == null ? 0L : r.getOutputTokens(),
                    TokenSettlementMath.normalizeDisplayDecimal(r.getCostUsd()),
                    r.getUpstreamStopped() == null ? null : r.getUpstreamStopped() == 1,
                    supportsCancel
            ));
        }
        return new UsageRecordsPageDto(items, total, safePage, safeSize);
    }

    // ===== Helpers =====

    private void reloadAndBroadcast(String table, long targetId) {
        snapshotStore.reloadNow();
        snapshotStore.publishConfigReload(table, targetId);
    }

    private ModelConfigDto toModelDto(ModelRow m, ProviderRow p) {
        BigDecimal factor = BigDecimal.ONE;
        try {
            factor = rateLimiterFacade.readCurrentDownscaleFactor(m.getId());
        } catch (Exception ignored) {
        }
        return new ModelConfigDto(
                m.getId(),
                m.getModelCode(),
                m.getUpstreamModel(),
                m.getProviderId(),
                p == null ? "unknown" : p.getName(),
                p != null && p.getSupportsCancel() != null && p.getSupportsCancel() == 1,
                m.getTotalConcurrency(),
                m.getTotalRpm(),
                m.getTotalTpm(),
                m.getDefaultUserConcurrency(),
                m.getMaxOutputTokens(),
                m.getMaxExecSeconds(),
                m.getMaxWaitSeconds(),
                TokenSettlementMath.normalizeDisplayDecimal(m.getInputPricePerMillion()),
                TokenSettlementMath.normalizeDisplayDecimal(
                        m.getCachedInputPricePerMillion() == null ? m.getInputPricePerMillion() : m.getCachedInputPricePerMillion()),
                TokenSettlementMath.normalizeDisplayDecimal(m.getOutputPricePerMillion()),
                factor.setScale(2, RoundingMode.HALF_UP).toPlainString(),
                m.getStatus()
        );
    }

    private static BigDecimal normalizePriceForStore(BigDecimal price, BigDecimal fallback) {
        BigDecimal base = price == null ? fallback : price;
        return base.setScale(6, RoundingMode.HALF_UP);
    }

    private static BigDecimal normalizeQuotaLimitForStore(BigDecimal limit) {
        return limit == null ? null : limit.setScale(6, RoundingMode.HALF_UP);
    }

    private GatewaySettingsDto toSettingsDto(GatewayConfigSnapshot snap) {
        return new GatewaySettingsDto(
                snap.serviceQpsLimit().longValue(),
                snap.grafanaEmbedUrl(),
                snap.grafanaQuotaEmbedUrl(),
                snap.defaultMaxExecSeconds(),
                snap.defaultMaxWaitSeconds(),
                snap.defaultUserQueueLimit(),
                snap.nonCancellableHardCapSeconds(),
                snap.starvationProtectSeconds(),
                properties.instance().id(),
                properties.security().adminToken() != null && !properties.security().adminToken().isBlank()
        );
    }

    private static UserGroupDto toGroupDto(UserGroupRow row, long memberCount) {
        return new UserGroupDto(
                row.getId(),
                row.getName(),
                row.getIsDefault() != null && row.getIsDefault() == 1,
                row.getDefaultUserQueueLimit() == null ? 100L : row.getDefaultUserQueueLimit(),
                memberCount,
                formatDt(row.getCreateTime()),
                formatDt(row.getUpdateTime())
        );
    }

    private static ProviderDto toProviderDto(ProviderRow row, List<ProviderKeyDto> keys) {
        return new ProviderDto(
                row.getId(),
                row.getName(),
                row.getBaseUrl(),
                row.getSupportsCancel() != null && row.getSupportsCancel() == 1,
                row.getStatus(),
                keys,
                formatDt(row.getCreateTime())
        );
    }

    private static ProviderKeyDto toProviderKeyDto(ProviderKeyRow row) {
        String raw = row.getApiKey() == null ? "" : row.getApiKey();
        String mask = raw.length() >= 4 ? "****" + raw.substring(raw.length() - 4) : "****";
        String name = (row.getName() == null || row.getName().isBlank()) ? "key-" + row.getId() : row.getName();
        return new ProviderKeyDto(
                row.getId(),
                row.getProviderId(),
                name,
                mask,
                row.getStatus(),
                formatDt(row.getCreateTime())
        );
    }

    private static ApiKeyItemDto toApiKeyDto(ApiKeyRow row) {
        return new ApiKeyItemDto(
                row.getId(),
                row.getUserId(),
                row.getName(),
                row.getKeyPrefix(),
                row.getStatus(),
                formatDt(row.getCreateTime()),
                null
        );
    }

    record EffectiveQuotaWindow(LocalDateTime windowStart, LocalDateTime nextResetTime, boolean rolledOver) {}

    private static UserItemDto toUserDto(UserRow row, String groupName, List<ApiKeyItemDto> keys) {
        String period = row.getQuotaPeriod() == null ? "5h" : row.getQuotaPeriod();
        LocalDateTime now = LocalDateTime.now(SHANGHAI).withNano(0);
        LocalDateTime start = row.getQuotaWindowStartTime() != null
                ? row.getQuotaWindowStartTime()
                : now;
        EffectiveQuotaWindow effective = resolveEffectiveWindow(start, period, now);
        BigDecimal displayUsed = effective.rolledOver()
                ? BigDecimal.ZERO
                : TokenSettlementMath.normalizeDisplayDecimal(row.getQuotaUsed());
        return new UserItemDto(
                row.getId(),
                row.getName(),
                row.getGroupId(),
                groupName,
                row.getStatus(),
                period,
                row.getQuotaLimit() == null ? null : TokenSettlementMath.normalizeDisplayDecimal(row.getQuotaLimit()),
                displayUsed,
                formatDt(effective.windowStart()),
                formatDt(effective.nextResetTime()),
                keys
        );
    }

    static EffectiveQuotaWindow resolveEffectiveWindow(LocalDateTime start, String period, LocalDateTime now) {
        java.time.Duration periodDuration = resolvePeriodDuration(period);
        LocalDateTime effectiveStart = start;
        boolean rolledOver = false;
        long periodSecs = periodDuration.toSeconds();
        if (periodSecs > 0L && !now.isBefore(start.plusSeconds(periodSecs))) {
            long elapsedSecs = java.time.Duration.between(start, now).toSeconds();
            long windowsPassed = elapsedSecs / periodSecs;
            if (windowsPassed > 0L) {
                effectiveStart = start.plusSeconds(windowsPassed * periodSecs);
                rolledOver = true;
            }
        }
        return new EffectiveQuotaWindow(effectiveStart, effectiveStart.plus(periodDuration), rolledOver);
    }

    private static java.time.Duration resolvePeriodDuration(String period) {
        if ("1w".equals(period)) {
            return java.time.Duration.ofDays(7);
        }
        if ("1m".equals(period)) {
            return java.time.Duration.ofDays(30);
        }
        return java.time.Duration.ofHours(5);
    }

    private static String formatDt(LocalDateTime dt) {
        return dt == null ? LocalDateTime.now(SHANGHAI).format(TS_FMT) : dt.format(TS_FMT);
    }

    private static LocalDateTime parseDateTimeOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return LocalDateTime.parse(value.trim(), TS_FMT);
    }

    private static String blankToNull(String val) {
        return (val == null || val.isBlank()) ? null : val.trim();
    }

    private static int mapHttpStatus(String disposition, String rejectReason) {
        if ("exec_timeout".equals(disposition)) {
            return 504;
        }
        if ("direct_allow".equals(disposition) || "queued_allow".equals(disposition)) {
            return 200;
        }
        if ("caller_cancelled".equals(disposition)) {
            return 499;
        }
        if (rejectReason == null) {
            return 200;
        }
        return switch (rejectReason) {
            case "invalid_request" -> 400;
            case "invalid_api_key" -> 401;
            case "model_not_found" -> 404;
            case "model_forbidden", "insufficient_quota" -> 403;
            case "service_rate_limit", "single_request_over_tpm", "queue_full", "queue_timeout", "upstream_429" -> 429;
            case "upstream_error" -> 502;
            case "dependency_unavailable" -> 503;
            case "exec_timeout" -> 504;
            default -> 500;
        };
    }

    private static String mapErrorCode(String disposition, String rejectReason) {
        if ("exec_timeout".equals(disposition)) {
            return GatewayErrorCodes.EXEC_TIMEOUT;
        }
        if (rejectReason == null) {
            return null;
        }
        return switch (rejectReason) {
            case "invalid_request" -> GatewayErrorCodes.INVALID_REQUEST;
            case "invalid_api_key" -> GatewayErrorCodes.INVALID_API_KEY;
            case "model_not_found" -> GatewayErrorCodes.MODEL_NOT_FOUND;
            case "model_forbidden" -> GatewayErrorCodes.MODEL_FORBIDDEN;
            case "insufficient_quota" -> GatewayErrorCodes.INSUFFICIENT_QUOTA;
            case "service_rate_limit" -> GatewayErrorCodes.SERVICE_RATE_LIMIT;
            case "single_request_over_tpm" -> GatewayErrorCodes.SINGLE_REQUEST_OVER_TPM;
            case "queue_full" -> GatewayErrorCodes.QUEUE_FULL;
            case "queue_timeout" -> GatewayErrorCodes.QUEUE_TIMEOUT;
            case "upstream_429" -> GatewayErrorCodes.UPSTREAM_429;
            case "upstream_error" -> GatewayErrorCodes.UPSTREAM_ERROR;
            case "dependency_unavailable" -> GatewayErrorCodes.DEPENDENCY_UNAVAILABLE;
            case "exec_timeout" -> GatewayErrorCodes.EXEC_TIMEOUT;
            default -> GatewayErrorCodes.INTERNAL_ERROR;
        };
    }
}
