package com.shoebill.resourcegroup;

public record UserGroupView(
        long id,
        String groupCode,
        String name,
        boolean isDefault,
        long defaultUserQueueLimit
) {}
