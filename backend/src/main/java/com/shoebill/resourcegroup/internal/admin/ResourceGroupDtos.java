package com.shoebill.resourcegroup.internal.admin;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public final class ResourceGroupDtos {
    private ResourceGroupDtos() {}

    public record UserGroupDto(
            long id,
            String groupCode,
            String name,
            @JsonProperty("isDefault") boolean isDefault,
            long defaultUserQueueLimit,
            long memberCount,
            String createTime,
            String updateTime
    ) {}

    public record GroupUpsertReq(
            String name,
            Long defaultUserQueueLimit
    ) {}

    public record GroupModelAllocationDto(
            long id,
            long groupId,
            String groupName,
            long modelId,
            String modelCode,
            Integer capacityPercent,
            Long userConcurrencyLimit,
            Long userQueueLimit
    ) {}

    public record UpsertGroupModelItemReq(
            Long groupId,
            Integer capacityPercent,
            Long userConcurrencyLimit,
            Long userQueueLimit
    ) {}

    public record UpsertGroupModelsReq(
            Long modelId,
            List<UpsertGroupModelItemReq> items
    ) {}
}
