package com.shoebill.reporter;

public record ActiveSlotSnapshot(
        String requestId,
        long userId,
        String username,
        long groupId,
        String groupName,
        long modelId,
        String modelCode,
        boolean queued
) {}
