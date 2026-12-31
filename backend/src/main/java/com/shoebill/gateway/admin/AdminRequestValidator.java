package com.shoebill.gateway.admin;

import com.shoebill.gateway.config.GatewayErrorCodes;
import com.shoebill.gateway.web.BizException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class AdminRequestValidator {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal MAX_PRICE_PER_MILLION = new BigDecimal("1000000");
    private static final BigDecimal MIN_USER_QUOTA_USD = new BigDecimal("0.000001");
    private static final BigDecimal MAX_USER_QUOTA_USD = new BigDecimal("1000000000");
    private static final Set<String> SETTING_KEYS = Set.of(
            "service_qps_limit",
            "grafana_embed_url",
            "grafana_quota_embed_url",
            "default_max_exec_seconds",
            "default_max_wait_seconds",
            "default_user_queue_limit",
            "non_cancellable_hard_cap_seconds",
            "starvation_protect_seconds"
    );

    public void validateGroupUpsert(String name, long defaultUserQueueLimit) {
        if (name == null || name.isBlank() || name.trim().length() > 64) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "用户组名称长度须在 1~64 之间");
        }
        if (defaultUserQueueLimit < 1L) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "默认单用户排队上限必须 >= 1");
        }
    }

    public void validateGroupModelAllocations(long modelId, List<GroupModelAllocationInput> items) {
        if (modelId <= 0L) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "modelId 必须为正整数");
        }
        if (items == null) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "分配列表不能为空");
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (GroupModelAllocationInput item : items) {
            if (item.groupId() <= 0L) {
                throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "groupId 必须为正整数");
            }
            if (item.capacityPercent() == null
                    || item.capacityPercent().compareTo(BigDecimal.ONE) < 0
                    || item.capacityPercent().compareTo(HUNDRED) > 0) {
                throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "容量百分比必须在 1~100 之间");
            }
            if (item.userConcurrencyLimit() < 1L || item.userQueueLimit() < 1L) {
                throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "单用户并发与排队上限必须 >= 1");
            }
            sum = sum.add(item.capacityPercent());
        }
        if (sum.compareTo(HUNDRED) > 0) {
            throw new BizException(
                    400,
                    GatewayErrorCodes.CAPACITY_PERCENT_EXCEEDED,
                    "模型容量百分比总和为 " + sum.stripTrailingZeros().toPlainString() + "%，不能超过 100%"
            );
        }
    }

    public void validateProviderCreate(AdminDtos.ProviderCreateReq req) {
        if (req == null) {
            throw invalid("供应商参数不能为空");
        }
        validateProviderCreate(req.name(), req.baseUrl(), req.supportsCancel());
    }

    public void validateProviderCreate(String name, String baseUrl, Boolean supportsCancel) {
        if (!isValidText(name, 64)) {
            throw invalid("供应商名称长度须在 1~64 之间");
        }
        if (!isHttpUrl(baseUrl, 255, false)) {
            throw invalid("Base URL 须以 http:// 或 https:// 开头且长度不超过 255");
        }
        if (supportsCancel == null) {
            throw invalid("supportsCancel 不能为空");
        }
    }

    public void validateProviderUpdate(AdminDtos.ProviderUpdateReq req) {
        if (req == null) {
            throw invalid("供应商参数不能为空");
        }
        validateProviderUpdate(req.name(), req.baseUrl(), req.supportsCancel(), req.status());
    }

    public void validateProviderUpdate(String name, String baseUrl, Boolean supportsCancel, String status) {
        validateProviderCreate(name, baseUrl, supportsCancel);
        validateStatusOnly(status);
    }

    public void validateProviderKeyCreate(AdminDtos.ProviderKeyCreateReq req) {
        if (req == null) {
            throw invalid("上游 Key 参数不能为空");
        }
        validateProviderKeyCreate(req.apiKey(), req.name());
    }

    public void validateProviderKeyCreate(String apiKey) {
        validateProviderKeyCreate(apiKey, null);
    }

    public void validateProviderKeyCreate(String apiKey, String name) {
        if (apiKey == null || apiKey.trim().length() < 8 || apiKey.trim().length() > 512) {
            throw invalid("上游 API Key 长度须在 8~512 之间");
        }
        if (name != null && !name.isBlank() && name.trim().length() > 64) {
            throw invalid("上游账号 Key 名称长度须 <= 64");
        }
    }

    public void validateStatusOnly(AdminDtos.StatusUpdateReq req) {
        if (req == null) {
            throw invalid("状态不能为空");
        }
        validateStatusOnly(req.status());
    }

    public void validateStatusOnly(String status) {
        if (!isActiveOrDisabled(status)) {
            throw invalid("status 仅支持 active 或 disabled");
        }
    }

    public void validateModelUpsert(AdminDtos.ModelUpsertReq req) {
        if (req == null) {
            throw invalid("模型参数不能为空");
        }
        validateModelUpsert(
                req.modelCode(),
                req.upstreamModel(),
                req.providerId(),
                req.totalConcurrency(),
                req.totalRpm(),
                req.totalTpm(),
                req.defaultUserConcurrency(),
                req.maxOutputTokens(),
                req.maxExecSeconds(),
                req.maxWaitSeconds(),
                req.inputPricePerMillion(),
                req.cachedInputPricePerMillion(),
                req.outputPricePerMillion(),
                req.status()
        );
    }

    public void validateModelUpsert(
            String modelCode,
            String upstreamModel,
            Long providerId,
            Long totalConcurrency,
            Long totalRpm,
            Long totalTpm,
            Long defaultUserConcurrency,
            Long maxOutputTokens,
            Long maxExecSeconds,
            Long maxWaitSeconds,
            String status
    ) {
        validateModelUpsert(
                modelCode, upstreamModel, providerId, totalConcurrency, totalRpm, totalTpm,
                defaultUserConcurrency, maxOutputTokens, maxExecSeconds, maxWaitSeconds,
                null, null, null, status
        );
    }

    public void validateModelUpsert(
            String modelCode,
            String upstreamModel,
            Long providerId,
            Long totalConcurrency,
            Long totalRpm,
            Long totalTpm,
            Long defaultUserConcurrency,
            Long maxOutputTokens,
            Long maxExecSeconds,
            Long maxWaitSeconds,
            BigDecimal inputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            BigDecimal outputPricePerMillion,
            String status
    ) {
        if (!isValidText(modelCode, 128) || !isValidText(upstreamModel, 128)) {
            throw invalid("模型编码与上游模型名长度须在 1~128 之间");
        }
        if (providerId == null || providerId <= 0L) {
            throw invalid("providerId 必须为正整数");
        }
        if (totalConcurrency == null || totalConcurrency < 1L) {
            throw invalid("totalConcurrency 必须 >= 1");
        }
        if ((totalRpm != null && totalRpm < 1L) || (totalTpm != null && totalTpm < 1L)) {
            throw invalid("totalRpm / totalTpm 若设置上限则必须 >= 1");
        }
        if (defaultUserConcurrency == null || defaultUserConcurrency < 1L) {
            throw invalid("defaultUserConcurrency 必须 >= 1");
        }
        if (maxOutputTokens == null || maxOutputTokens < 1L) {
            throw invalid("maxOutputTokens 必须 >= 1");
        }
        if (maxExecSeconds == null || maxExecSeconds < 1L) {
            throw invalid("maxExecSeconds 必须 >= 1");
        }
        if (maxWaitSeconds == null || maxWaitSeconds < 1L || maxWaitSeconds > 600L) {
            throw invalid("maxWaitSeconds 须在 1~600 之间");
        }
        validatePricePerMillion(inputPricePerMillion, "inputPricePerMillion");
        validatePricePerMillion(cachedInputPricePerMillion, "cachedInputPricePerMillion");
        validatePricePerMillion(outputPricePerMillion, "outputPricePerMillion");
        validateStatusOnly(status);
    }

    private void validatePricePerMillion(BigDecimal value, String fieldName) {
        if (value == null) {
            return;
        }
        if (value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(MAX_PRICE_PER_MILLION) > 0) {
            throw invalid(fieldName + " 须在 0~1000000 之间");
        }
        if (effectiveScale(value) > 6) {
            throw invalid(fieldName + " 最多保留 6 位小数");
        }
    }

    private void validateUserQuotaLimit(BigDecimal quotaLimit) {
        if (quotaLimit == null) {
            return;
        }
        if (quotaLimit.compareTo(MIN_USER_QUOTA_USD) < 0 || quotaLimit.compareTo(MAX_USER_QUOTA_USD) > 0) {
            throw invalid("quotaLimit 须在 0.000001~1000000000 USD 之间或为空（不限）");
        }
        if (effectiveScale(quotaLimit) > 6) {
            throw invalid("quotaLimit 最多保留 6 位小数");
        }
    }

    private static int effectiveScale(BigDecimal value) {
        if (value.compareTo(BigDecimal.ZERO) == 0) {
            return 0;
        }
        return Math.max(0, value.stripTrailingZeros().scale());
    }

    public void validateUserCreate(AdminDtos.UserCreateReq req) {
        if (req == null) {
            throw invalid("用户参数不能为空");
        }
        validateUserCreate(req.username(), req.groupId(), req.quotaPeriod(), req.quotaLimit());
    }

    public void validateUserCreate(String username, Long groupId, String quotaPeriod, BigDecimal quotaLimit) {
        if (!isValidText(username, 64)) {
            throw invalid("用户名长度须在 1~64 之间");
        }
        if (groupId == null || groupId <= 0L) {
            throw invalid("groupId 必须为正整数");
        }
        if (!isValidQuotaPeriod(quotaPeriod)) {
            throw invalid("quotaPeriod 仅支持 5h、1w 或 1m");
        }
        validateUserQuotaLimit(quotaLimit);
    }

    public void validateUserUpdate(AdminDtos.UserUpdateReq req) {
        if (req == null) {
            throw invalid("用户参数不能为空");
        }
        validateUserUpdate(req.groupId(), req.status(), req.quotaPeriod(), req.quotaLimit());
    }

    public void validateUserUpdate(Long groupId, String status, String quotaPeriod, BigDecimal quotaLimit) {
        if (groupId == null || groupId <= 0L) {
            throw invalid("groupId 必须为正整数");
        }
        validateStatusOnly(status);
        if (!isValidQuotaPeriod(quotaPeriod)) {
            throw invalid("quotaPeriod 仅支持 5h、1w 或 1m");
        }
        validateUserQuotaLimit(quotaLimit);
    }

    public void validateKeyCreate(AdminDtos.CreateKeyReq req) {
        if (req == null) {
            throw invalid("API Key 参数不能为空");
        }
        validateKeyCreate(req.userId(), req.name());
    }

    public void validateKeyCreate(Long userId, String name) {
        if (userId == null || userId <= 0L) {
            throw invalid("userId 必须为正整数");
        }
        if (!isValidText(name, 64)) {
            throw invalid("Key 名称长度须在 1~64 之间");
        }
    }

    public void validateSettingUpdate(AdminDtos.SettingsUpdateReq req) {
        if (req == null) {
            throw invalid("设置参数不能为空");
        }
        validateSettingUpdate(req.toMap());
    }

    public void validateSettingUpdate(Map<String, Object> patch) {
        if (patch == null) {
            throw invalid("设置参数不能为空");
        }
        for (Map.Entry<String, Object> entry : patch.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (key == null || !SETTING_KEYS.contains(key)) {
                throw invalid("不支持的设置项: " + key);
            }
            if (value == null) {
                throw invalid("设置值不能为空: " + key);
            }
            if ("grafana_embed_url".equals(key) || "grafana_quota_embed_url".equals(key)) {
                if (!(value instanceof String url) || !isHttpUrl(url, Integer.MAX_VALUE, true)) {
                    throw invalid(key + " 须为空串或以 http://、https:// 开头");
                }
            } else {
                if (!(value instanceof Number number)) {
                    throw invalid("设置项须为数字: " + key);
                }
                long longValue = number.longValue();
                if (longValue < 1L) {
                    throw invalid("设置项须 >= 1: " + key);
                }
                if ("default_max_wait_seconds".equals(key) && longValue > 600L) {
                    throw invalid("default_max_wait_seconds 须在 1~600 之间");
                }
            }
        }
    }

    private static BizException invalid(String message) {
        return new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, message);
    }

    private static boolean isValidText(String value, int maxLength) {
        return value != null && !value.isBlank() && value.trim().length() <= maxLength;
    }

    private static boolean isHttpUrl(String value, int maxLength, boolean allowEmpty) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return allowEmpty;
        }
        return trimmed.length() <= maxLength
                && (trimmed.startsWith("http://") || trimmed.startsWith("https://"));
    }

    private static boolean isActiveOrDisabled(String status) {
        return "active".equals(status) || "disabled".equals(status);
    }

    private static boolean isValidQuotaPeriod(String quotaPeriod) {
        return "5h".equals(quotaPeriod) || "1w".equals(quotaPeriod) || "1m".equals(quotaPeriod);
    }

    public record GroupModelAllocationInput(
            long groupId,
            BigDecimal capacityPercent,
            long userConcurrencyLimit,
            long userQueueLimit
    ) {}
}
