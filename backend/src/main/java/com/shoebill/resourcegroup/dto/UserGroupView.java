package com.shoebill.resourcegroup.dto;

/**
 * 用户组视图；isDefault 标识内置默认组（受删除保护，也是无归属用户的兜底组）。
 */
public record UserGroupView(
        long id,
        String groupCode,
        String name,
        boolean isDefault,
        long defaultUserQueueLimit
) {}
