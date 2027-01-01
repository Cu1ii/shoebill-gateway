package com.shoebill.identity.internal.admin;

import java.math.BigDecimal;
import java.util.List;

public final class IdentityDtos {
    private IdentityDtos() {}

    public record ApiKeyItemDto(
            long id,
            long userId,
            String apiKeyCode,
            String name,
            String keyPrefix,
            String status,
            String createTime,
            String lastUsedTime
    ) {}

    public record CreateKeyReq(
            Long userId,
            String name
    ) {}

    public record CreateKeyResp(
            ApiKeyItemDto key,
            String plainKey
    ) {}

    public record StatusUpdateReq(
            String status
    ) {}

    public record UserItemDto(
            long id,
            String userCode,
            String username,
            long groupId,
            String groupName,
            String status,
            String quotaPeriod,
            BigDecimal quotaLimit,
            BigDecimal quotaUsed,
            String quotaWindowStartTime,
            String nextResetTime,
            List<ApiKeyItemDto> keys
    ) {}

    public record UserCreateReq(
            String username,
            Long groupId,
            String quotaPeriod,
            BigDecimal quotaLimit
    ) {}

    public record UserUpdateReq(
            Long groupId,
            String status,
            String quotaPeriod,
            BigDecimal quotaLimit,
            Boolean resetWindow
    ) {}
}
